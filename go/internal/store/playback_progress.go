package store

import (
	"context"
	"database/sql"
	"errors"
	"math"
	"net/http"
	"strings"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
)

const (
	defaultPlaybackProgressListLimit = 50
	maxPlaybackProgressListLimit     = 200
	// MaxPlaybackProgressClockSkewMS is the maximum forward clock skew allowed
	// for client_updated_at relative to the server clock before clamping.
	MaxPlaybackProgressClockSkewMS = int64(60_000)
)

// ClampPlaybackProgressClientUpdatedAt bounds a client-reported timestamp against
// the server clock so a fast-clock device cannot permanently block other devices.
// Negative values are normalized to 0; values more than MaxPlaybackProgressClockSkewMS
// ahead of serverNowMS are clamped to serverNowMS.
func ClampPlaybackProgressClientUpdatedAt(clientUpdatedAt, serverNowMS int64) int64 {
	if clientUpdatedAt <= 0 {
		return 0
	}
	if serverNowMS > 0 && clientUpdatedAt > serverNowMS && clientUpdatedAt-serverNowMS > MaxPlaybackProgressClockSkewMS {
		return serverNowMS
	}
	return clientUpdatedAt
}

// PlaybackProgressRecord represents a persisted playback progress row in SQLite.
type PlaybackProgressRecord struct {
	TrackKey        string
	RawTrackID      string
	Source          string
	SourceID        string
	Title           string
	Artist          string
	Album           string
	Cover           string
	PositionMS      int64
	DurationMS      int64
	Completed       bool
	ClientUpdatedAt int64
	UpdatedAt       int64
}

// PlaybackProgressListOptions configures filtering and paging when listing playback progress.
type PlaybackProgressListOptions struct {
	Limit          int
	UnfinishedOnly bool
	Source         string
}

// NormalizePlaybackProgressState clamps negative/overflowed positions and applies
// the unified auto-completion rule.
func NormalizePlaybackProgressState(positionMS, durationMS int64, completed bool) (int64, int64, bool) {
	if positionMS < 0 {
		positionMS = 0
	}
	if durationMS < 0 {
		durationMS = 0
	}
	if durationMS > 0 && positionMS > durationMS {
		positionMS = durationMS
	}
	if completed {
		return 0, durationMS, true
	}
	if durationMS >= 15000 {
		nearEnd := durationMS-positionMS <= 5000
		var ratioReached bool
		if durationMS <= math.MaxInt64/100 {
			ratioReached = positionMS*100 >= durationMS*98
		} else {
			ratioReached = float64(positionMS) >= float64(durationMS)*0.98
		}
		if nearEnd || ratioReached {
			return 0, durationMS, true
		}
	}
	return positionMS, durationMS, false
}

type playbackProgressScanner interface {
	Scan(dest ...any) error
}

const playbackProgressSelectCols = `
	track_key, raw_track_id, source, source_id,
	title, artist, album, cover,
	position_ms, duration_ms, completed,
	client_updated_at, updated_at
`

func scanPlaybackProgress(scanner playbackProgressScanner) (PlaybackProgressRecord, error) {
	var rec PlaybackProgressRecord
	var completed int
	if err := scanner.Scan(
		&rec.TrackKey,
		&rec.RawTrackID,
		&rec.Source,
		&rec.SourceID,
		&rec.Title,
		&rec.Artist,
		&rec.Album,
		&rec.Cover,
		&rec.PositionMS,
		&rec.DurationMS,
		&completed,
		&rec.ClientUpdatedAt,
		&rec.UpdatedAt,
	); err != nil {
		return PlaybackProgressRecord{}, err
	}
	rec.Completed = completed == 1
	return rec, nil
}

// UpsertPlaybackProgress inserts or updates playback progress inside a transaction.
// It rejects out-of-order stale writes based on client_updated_at and backfills empty
// metadata and zero duration from the existing row.
func (s *Store) UpsertPlaybackProgress(ctx context.Context, rec PlaybackProgressRecord) (PlaybackProgressRecord, bool, error) {
	rec.TrackKey = strings.TrimSpace(rec.TrackKey)
	if rec.TrackKey == "" {
		return PlaybackProgressRecord{}, false, model.NewError(model.ErrInvalidInput, http.StatusBadRequest, "track_key 不能为空")
	}
	rec.RawTrackID = strings.TrimSpace(rec.RawTrackID)
	rec.Source = strings.TrimSpace(rec.Source)
	rec.SourceID = strings.TrimSpace(rec.SourceID)
	rec.Title = strings.TrimSpace(rec.Title)
	rec.Artist = strings.TrimSpace(rec.Artist)
	rec.Album = strings.TrimSpace(rec.Album)
	rec.Cover = strings.TrimSpace(rec.Cover)
	now := rec.UpdatedAt
	if now <= 0 {
		now = time.Now().UTC().UnixMilli()
	}
	rec.UpdatedAt = now
	rec.ClientUpdatedAt = ClampPlaybackProgressClientUpdatedAt(rec.ClientUpdatedAt, now)

	var out PlaybackProgressRecord
	var ignored bool
	err := s.WithTx(ctx, func(tx *sql.Tx) error {
		existing, err := scanPlaybackProgress(tx.QueryRowContext(ctx,
			`SELECT `+playbackProgressSelectCols+` FROM playback_progress WHERE track_key = ?`,
			rec.TrackKey,
		))
		hasExisting := false
		if err == nil {
			hasExisting = true
		} else if !errors.Is(err, sql.ErrNoRows) {
			return err
		}

		if hasExisting {
			effectiveExisting := existing.ClientUpdatedAt
			if effectiveExisting <= 0 {
				effectiveExisting = existing.UpdatedAt
			}
			if effectiveExisting > now && effectiveExisting-now > MaxPlaybackProgressClockSkewMS {
				effectiveExisting = existing.UpdatedAt
				if effectiveExisting > now {
					effectiveExisting = now
				}
			}
			if effectiveExisting > 0 && rec.ClientUpdatedAt < effectiveExisting {
				out = existing
				ignored = true
				return nil
			}
		} else if rec.ClientUpdatedAt <= 0 {
			rec.ClientUpdatedAt = now
		}

		if hasExisting {
			if rec.RawTrackID == "" {
				rec.RawTrackID = existing.RawTrackID
			}
			if rec.Source == "" {
				rec.Source = existing.Source
			}
			if rec.SourceID == "" {
				rec.SourceID = existing.SourceID
			}
			if rec.Title == "" {
				rec.Title = existing.Title
			}
			if rec.Artist == "" {
				rec.Artist = existing.Artist
			}
			if rec.Album == "" {
				rec.Album = existing.Album
			}
			if rec.Cover == "" {
				rec.Cover = existing.Cover
			}
			if rec.DurationMS <= 0 && existing.DurationMS > 0 {
				rec.DurationMS = existing.DurationMS
			}
		}

		rec.PositionMS, rec.DurationMS, rec.Completed = NormalizePlaybackProgressState(rec.PositionMS, rec.DurationMS, rec.Completed)

		if _, err := tx.ExecContext(ctx, `
			INSERT INTO playback_progress(
				track_key, raw_track_id, source, source_id,
				title, artist, album, cover,
				position_ms, duration_ms, completed,
				client_updated_at, updated_at
			) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT(track_key) DO UPDATE SET
				raw_track_id = excluded.raw_track_id,
				source = excluded.source,
				source_id = excluded.source_id,
				title = excluded.title,
				artist = excluded.artist,
				album = excluded.album,
				cover = excluded.cover,
				position_ms = excluded.position_ms,
				duration_ms = excluded.duration_ms,
				completed = excluded.completed,
				client_updated_at = excluded.client_updated_at,
				updated_at = excluded.updated_at
		`,
			rec.TrackKey,
			rec.RawTrackID,
			rec.Source,
			rec.SourceID,
			rec.Title,
			rec.Artist,
			rec.Album,
			rec.Cover,
			rec.PositionMS,
			rec.DurationMS,
			boolToInt(rec.Completed),
			rec.ClientUpdatedAt,
			rec.UpdatedAt,
		); err != nil {
			return err
		}
		out = rec
		return nil
	})
	if err != nil {
		return PlaybackProgressRecord{}, false, err
	}
	return out, ignored, nil
}

// GetPlaybackProgress retrieves a single playback progress record by canonical track_key.
func (s *Store) GetPlaybackProgress(ctx context.Context, trackKey string) (PlaybackProgressRecord, bool, error) {
	trackKey = strings.TrimSpace(trackKey)
	if trackKey == "" {
		return PlaybackProgressRecord{}, false, nil
	}
	rec, err := scanPlaybackProgress(s.reader.QueryRowContext(ctx,
		`SELECT `+playbackProgressSelectCols+` FROM playback_progress WHERE track_key = ?`,
		trackKey,
	))
	if errors.Is(err, sql.ErrNoRows) {
		return PlaybackProgressRecord{}, false, nil
	}
	if err != nil {
		return PlaybackProgressRecord{}, false, err
	}
	return rec, true, nil
}

// GetPlaybackProgressBatch fetches playback progress rows for a list of canonical track_keys.
func (s *Store) GetPlaybackProgressBatch(ctx context.Context, trackKeys []string) (map[string]PlaybackProgressRecord, error) {
	out := make(map[string]PlaybackProgressRecord)
	if len(trackKeys) == 0 {
		return out, nil
	}
	seen := make(map[string]bool, len(trackKeys))
	args := make([]any, 0, len(trackKeys))
	placeholders := make([]string, 0, len(trackKeys))
	for _, rawKey := range trackKeys {
		k := strings.TrimSpace(rawKey)
		if k == "" || seen[k] {
			continue
		}
		seen[k] = true
		args = append(args, k)
		placeholders = append(placeholders, "?")
	}
	if len(args) == 0 {
		return out, nil
	}

	query := `SELECT ` + playbackProgressSelectCols + ` FROM playback_progress WHERE track_key IN (` + strings.Join(placeholders, ",") + `)`
	rows, err := s.reader.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	for rows.Next() {
		rec, err := scanPlaybackProgress(rows)
		if err != nil {
			return nil, err
		}
		out[rec.TrackKey] = rec
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	return out, nil
}

// ListPlaybackProgress returns playback progress entries ordered by updated_at descending.
func (s *Store) ListPlaybackProgress(ctx context.Context, opts PlaybackProgressListOptions) ([]PlaybackProgressRecord, error) {
	limit := opts.Limit
	if limit <= 0 {
		limit = defaultPlaybackProgressListLimit
	} else if limit > maxPlaybackProgressListLimit {
		limit = maxPlaybackProgressListLimit
	}
	sourceFilter := strings.TrimSpace(opts.Source)

	var conditions []string
	var args []any
	if opts.UnfinishedOnly {
		conditions = append(conditions, "completed = 0", "position_ms > 0")
	}
	if sourceFilter != "" {
		conditions = append(conditions, "source = ?")
		args = append(args, sourceFilter)
	}

	query := `SELECT ` + playbackProgressSelectCols + ` FROM playback_progress`
	if len(conditions) > 0 {
		query += " WHERE " + strings.Join(conditions, " AND ")
	}
	query += " ORDER BY updated_at DESC, track_key ASC LIMIT ?"
	args = append(args, limit)

	rows, err := s.reader.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := make([]PlaybackProgressRecord, 0)
	for rows.Next() {
		rec, err := scanPlaybackProgress(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, rec)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	return out, nil
}

// DeletePlaybackProgress removes a playback progress record by canonical track_key.
func (s *Store) DeletePlaybackProgress(ctx context.Context, trackKey string) (bool, error) {
	trackKey = strings.TrimSpace(trackKey)
	if trackKey == "" {
		return false, nil
	}
	var deleted bool
	err := s.WithTx(ctx, func(tx *sql.Tx) error {
		res, err := tx.ExecContext(ctx, `DELETE FROM playback_progress WHERE track_key = ?`, trackKey)
		if err != nil {
			return err
		}
		n, _ := res.RowsAffected()
		deleted = n > 0
		return nil
	})
	if err != nil {
		return false, err
	}
	return deleted, nil
}

// ClearPlaybackProgress removes all playback progress records inside a transaction
// and returns the number of rows deleted.
func (s *Store) ClearPlaybackProgress(ctx context.Context) (int64, error) {
	var deleted int64
	err := s.WithTx(ctx, func(tx *sql.Tx) error {
		res, err := tx.ExecContext(ctx, `DELETE FROM playback_progress`)
		if err != nil {
			return err
		}
		n, err := res.RowsAffected()
		if err != nil {
			return err
		}
		deleted = n
		return nil
	})
	if err != nil {
		return 0, err
	}
	return deleted, nil
}
