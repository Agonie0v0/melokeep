package files

import (
	"context"
	"encoding/json"
	"fmt"
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

// TrashFolder moves a whole folder tree into the operation history area instead of
// permanently deleting it, retaining the backup for the default 7 days.
func (c *Coordinator) TrashFolder(ctx context.Context, root Root, srcAbs, srcRel string) (string, error) {
	return c.DeleteFolder(ctx, root, srcAbs, srcRel, 7)
}

// DeleteFolder removes a folder tree under a recorded delete operation. When
// backupDays > 0, the tree is moved into the operation history area (rename on
// the same volume, copy-verify-delete across volumes) and kept until expiry.
// When backupDays <= 0, no history backup is retained and the directory tree is
// removed directly without copying to historyDir.
func (c *Coordinator) DeleteFolder(ctx context.Context, root Root, srcAbs, srcRel string, backupDays int) (string, error) {
	if _, err := os.Lstat(srcAbs); err != nil {
		return "", model.WrapError(model.ErrNotFound, http.StatusNotFound, "要删除的文件夹不存在", err)
	}

	opID := model.NewUUID()
	retain := backupDays > 0
	var trashDir string
	backupRef := "{}"
	var expPtr *int64
	if retain {
		baseName := filepath.Base(srcAbs)
		if historyDir := c.HistoryDir(); historyDir != "" {
			trashDir = filepath.Join(historyDir, opID, baseName)
			b, _ := json.Marshal(FileRef{
				RelPath:     filepath.ToSlash(filepath.Join(opID, baseName)),
				HistoryRoot: true,
			})
			backupRef = string(b)
		} else {
			trashDir = filepath.Join(root.CanonicalPath, ".melokeep-history", opID, baseName)
			backupRef = marshalRelRef(root.ID, root.CanonicalPath, trashDir)
		}
		exp := time.Now().UTC().Add(time.Duration(backupDays) * 24 * time.Hour).UnixMilli()
		expPtr = &exp
	}

	// Note: kind stays "delete" (the file_operations CHECK constraint has no
	// folder-specific kind); the "folder" file role distinguishes this record.
	if _, err := c.store.CreateFileOperation(ctx, store.CreateFileOperationParams{
		Operation: model.FileOperation{ID: opID, Kind: "delete", State: "planned"},
		ExpiresAt: expPtr,
		Files: []store.OperationFileSpec{
			{
				Ordinal:       0,
				Role:          "folder",
				SourceRefJSON: marshalRef(root.ID, filepath.ToSlash(srcRel)),
				BackupRefJSON: backupRef,
				Phase:         "planned",
			},
		},
	}); err != nil {
		return "", err
	}
	fail := func(err error) (string, error) {
		_ = c.store.SetFileOperationState(ctx, opID, "rolled_back", errJSON(err.Error()))
		return "", err
	}

	if !retain {
		if err := VerifySubtreeNoSymlinks(srcAbs); err != nil {
			return fail(err)
		}
		if rmErr := os.RemoveAll(srcAbs); rmErr != nil {
			return fail(model.WrapError(model.ErrConflict, http.StatusConflict, "删除文件夹失败（可能存在正在占用的文件）", rmErr))
		}
	} else {
		if err := os.MkdirAll(filepath.Dir(trashDir), 0o755); err != nil {
			return fail(model.WrapError(model.ErrUnavailable, http.StatusServiceUnavailable, "创建历史备份目录失败", err))
		}

		sameVol, svErr := SameVolume(srcAbs, trashDir)
		moved := false
		if svErr == nil && sameVol {
			// Rename within one filesystem is atomic; if it is refused (busy handle,
			// unexpected EXDEV, ...) fall through to the copy-verify-delete path.
			if rErr := os.Rename(srcAbs, trashDir); rErr == nil {
				moved = true
			}
		}
		if !moved {
			// Cross-filesystem (or rename refused): copy every file with hash
			// verification, and only then remove the source tree.
			if cErr := copyTreeVerified(srcAbs, trashDir); cErr != nil {
				_ = os.RemoveAll(trashDir)
				_ = os.Remove(filepath.Dir(trashDir))
				return fail(cErr)
			}
			if rmErr := os.RemoveAll(srcAbs); rmErr != nil {
				return fail(model.WrapError(model.ErrConflict, http.StatusConflict, "删除文件夹失败（可能存在正在占用的文件）", rmErr))
			}
		}
	}

	if err := c.store.CommitFileOperation(ctx, store.CommitFileOperationParams{OperationID: opID}); err != nil {
		return "", err
	}
	_ = c.store.SetFileOperationState(ctx, opID, "cleaned", "{}")
	return opID, nil
}

// copyTreeVerified copies a symlink-free directory tree, verifying the SHA-256 of
// every copied file against its source before returning.
func copyTreeVerified(srcDir, dstDir string) error {
	return filepath.WalkDir(srcDir, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, rErr := filepath.Rel(srcDir, path)
		if rErr != nil {
			return rErr
		}
		dst := filepath.Join(dstDir, rel)
		if d.IsDir() {
			return os.MkdirAll(dst, 0o755)
		}
		if !d.Type().IsRegular() {
			return model.NewError(model.ErrInvalidInput, http.StatusBadRequest, fmt.Sprintf("文件夹中包含不支持的文件类型: %s", rel))
		}
		srcHash, _, hErr := HashFileSHA256(path)
		if hErr != nil {
			return hErr
		}
		copiedHash, _, cErr := CopyFileDurable(path, dst)
		if cErr != nil {
			return cErr
		}
		if copiedHash != srcHash {
			return model.NewError(model.ErrInternal, http.StatusInternalServerError, "文件夹备份校验失败，已保留原文件夹")
		}
		return nil
	})
}
