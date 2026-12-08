package httpapi

import (
	"context"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

const (
	defaultPlaybackProgressLimit = 50
	maxPlaybackProgressLimit     = 200
	maxPlaybackProgressBatchIDs  = 100
	maxTrackKeyBytes             = 512
)

type normalizedTrackIdentity struct {
	Syncable bool
	TrackKey string
	TrackID  string
	Source   string
	SourceID string
}

func truncateBytesUTF8(s string, maxBytes int) string {
	if len(s) <= maxBytes {
		return s
	}
	b := s[:maxBytes]
	for len(b) > 0 && !utf8.ValidString(b) {
		b = b[:len(b)-1]
	}
	return b
}

func (s *Server) resolveTrackIdentity(ctx context.Context, rawTrackID, rawSource, rawSourceID string) (normalizedTrackIdentity, error) {
	rawID := strings.TrimSpace(rawTrackID)
	if strings.HasPrefix(rawID, "mk:") {
		rawID = strings.TrimSpace(strings.TrimPrefix(rawID, "mk:"))
	}
	if rawID == "" || strings.HasPrefix(rawID, "device:") || strings.HasPrefix(rawID, "radio_") {
		return normalizedTrackIdentity{Syncable: false}, nil
	}

	src := strings.TrimSpace(rawSource)
	srcID := strings.TrimSpace(rawSourceID)

	if strings.EqualFold(src, "navidrome") || strings.HasPrefix(rawID, "navidrome-") || strings.HasPrefix(rawID, "navidrome:") {
		subsonicID := rawID
		if strings.HasPrefix(subsonicID, "navidrome-") {
			subsonicID = strings.TrimPrefix(subsonicID, "navidrome-")
		} else if strings.HasPrefix(subsonicID, "navidrome:") {
			subsonicID = strings.TrimPrefix(subsonicID, "navidrome:")
		}
		subsonicID = strings.TrimSpace(subsonicID)
		if subsonicID == "" {
			return normalizedTrackIdentity{Syncable: false}, nil
		}
		return normalizedTrackIdentity{
			Syncable: true,
			TrackKey: truncateBytesUTF8("navidrome:"+subsonicID, maxTrackKeyBytes),
			TrackID:  "navidrome-" + subsonicID,
			Source:   "navidrome",
			SourceID: subsonicID,
		}, nil
	}

	if strings.HasPrefix(rawID, "asset:") || strings.HasPrefix(rawID, "local-") {
		assetID := rawID
		if strings.HasPrefix(assetID, "asset:") {
			assetID = strings.TrimPrefix(assetID, "asset:")
		} else if strings.HasPrefix(assetID, "local-") {
			assetID = strings.TrimPrefix(assetID, "local-")
		}
		assetID = strings.TrimSpace(assetID)
		if assetID == "" {
			return normalizedTrackIdentity{Syncable: false}, nil
		}
		return normalizedTrackIdentity{
			Syncable: true,
			TrackKey: truncateBytesUTF8("asset:"+assetID, maxTrackKeyBytes),
			TrackID:  "asset:" + assetID,
			Source:   "local",
			SourceID: assetID,
		}, nil
	}

	if s.deps.Store != nil {
		ref, _, ok, err := s.deps.Store.GetPublicRef(ctx, rawID)
		if err != nil {
			return normalizedTrackIdentity{}, err
		}
		if ok {
			switch ref.Kind {
			case "asset":
				targetID := strings.TrimSpace(ref.TargetID)
				if targetID != "" {
					return normalizedTrackIdentity{
						Syncable: true,
						TrackKey: truncateBytesUTF8("asset:"+targetID, maxTrackKeyBytes),
						TrackID:  "asset:" + targetID,
						Source:   "local",
						SourceID: targetID,
					}, nil
				}
			case "navidrome":
				targetID := strings.TrimSpace(ref.TargetID)
				if targetID != "" {
					return normalizedTrackIdentity{
						Syncable: true,
						TrackKey: truncateBytesUTF8("navidrome:"+targetID, maxTrackKeyBytes),
						TrackID:  "navidrome-" + targetID,
						Source:   "navidrome",
						SourceID: targetID,
					}, nil
				}
			case "candidate", "track":
				tr, _, tOK, tErr := s.deps.Store.GetProviderTrack(ctx, ref.TargetID)
				if tErr != nil {
					return normalizedTrackIdentity{}, tErr
				}
				if tOK && strings.TrimSpace(tr.Source) != "" && strings.TrimSpace(tr.Locator) != "" {
					trSource := strings.TrimSpace(tr.Source)
					trLocator := strings.TrimSpace(tr.Locator)
					return normalizedTrackIdentity{
						Syncable: true,
						TrackKey: truncateBytesUTF8("provider:"+trSource+":"+trLocator, maxTrackKeyBytes),
						TrackID:  rawID,
						Source:   trSource,
						SourceID: trLocator,
					}, nil
				}
				targetID := strings.TrimSpace(ref.TargetID)
				if targetID != "" {
					return normalizedTrackIdentity{
						Syncable: true,
						TrackKey: truncateBytesUTF8("provider:"+targetID, maxTrackKeyBytes),
						TrackID:  rawID,
						Source:   firstNonEmpty(strings.TrimSpace(ref.Source), src),
						SourceID: firstNonEmpty(strings.TrimSpace(ref.SourceID), srcID),
					}, nil
				}
			}
		}
	}

	if src != "" &&
		!strings.EqualFold(src, "local") &&
		!strings.EqualFold(src, "navidrome") &&
		!strings.EqualFold(src, "melokeep") &&
		srcID != "" {
		return normalizedTrackIdentity{
			Syncable: true,
			TrackKey: truncateBytesUTF8("provider:"+src+":"+srcID, maxTrackKeyBytes),
			TrackID:  rawID,
			Source:   src,
			SourceID: srcID,
		}, nil
	}

	if strings.HasPrefix(rawID, "provider:") {
		provSrc := src
		provSrcID := srcID
		if provSrc == "" || provSrcID == "" {
			rest := strings.TrimPrefix(rawID, "provider:")
			if idx := strings.IndexByte(rest, ':'); idx > 0 {
				if provSrc == "" {
					provSrc = rest[:idx]
				}
				if provSrcID == "" {
					provSrcID = rest[idx+1:]
				}
			}
		}
		return normalizedTrackIdentity{
			Syncable: true,
			TrackKey: truncateBytesUTF8(rawID, maxTrackKeyBytes),
			TrackID:  rawID,
			Source:   provSrc,
			SourceID: provSrcID,
		}, nil
	}

	return normalizedTrackIdentity{
		Syncable: true,
		TrackKey: truncateBytesUTF8(rawID, maxTrackKeyBytes),
		TrackID:  rawID,
		Source:   src,
		SourceID: srcID,
	}, nil
}

func playbackProgressDTOFromRecord(rec store.PlaybackProgressRecord) model.PlaybackProgressDTO {
	trackID := rec.RawTrackID
	source := rec.Source
	sourceID := rec.SourceID
	if strings.HasPrefix(rec.TrackKey, "navidrome:") {
		if id := strings.TrimPrefix(rec.TrackKey, "navidrome:"); id != "" {
			trackID = "navidrome-" + id
			source = "navidrome"
			sourceID = id
		}
	} else if strings.HasPrefix(rec.TrackKey, "asset:") {
		if id := strings.TrimPrefix(rec.TrackKey, "asset:"); id != "" {
			trackID = "asset:" + id
			source = "local"
			sourceID = id
		}
	} else if trackID == "" {
		trackID = rec.TrackKey
	}
	return model.PlaybackProgressDTO{
		TrackKey:        rec.TrackKey,
		TrackID:         trackID,
		Source:          source,
		SourceID:        sourceID,
		Title:           rec.Title,
		Artist:          rec.Artist,
		Album:           rec.Album,
		Cover:           rec.Cover,
		PositionMS:      rec.PositionMS,
		DurationMS:      rec.DurationMS,
		Completed:       rec.Completed,
		ClientUpdatedAt: rec.ClientUpdatedAt,
		UpdatedAt:       rec.UpdatedAt,
	}
}

func (s *Server) handlePlaybackProgressList(w http.ResponseWriter, r *http.Request) {
	if s.deps.Store == nil {
		writeJSON(w, http.StatusOK, model.PlaybackProgressListDTO{Items: []model.PlaybackProgressDTO{}})
		return
	}
	q := r.URL.Query()
	rawLimit := strings.TrimSpace(q.Get("limit"))
	hasExplicitLimit := false
	limit := defaultPlaybackProgressLimit
	if rawLimit != "" {
		if v, err := strconv.Atoi(rawLimit); err == nil {
			hasExplicitLimit = true
			if v < 1 {
				v = 1
			} else if v > maxPlaybackProgressLimit {
				v = maxPlaybackProgressLimit
			}
			limit = v
		}
	}
	rawUnfinished := strings.TrimSpace(q.Get("unfinished_only"))
	unfinishedOnly := rawUnfinished == "1" || strings.EqualFold(rawUnfinished, "true")
	sourceFilter := strings.TrimSpace(q.Get("source"))
	rawTrackIDs := strings.TrimSpace(q.Get("track_ids"))

	if rawTrackIDs != "" {
		parts := strings.Split(rawTrackIDs, ",")
		orderedKeys := make([]string, 0, len(parts))
		seenKeys := make(map[string]bool, len(parts))
		nonEmptyCount := 0
		for _, part := range parts {
			tid := strings.TrimSpace(part)
			if tid == "" {
				continue
			}
			nonEmptyCount++
			if nonEmptyCount > maxPlaybackProgressBatchIDs {
				break
			}
			norm, err := s.resolveTrackIdentity(r.Context(), tid, "", "")
			if err != nil {
				writeDomainError(w, err)
				return
			}
			if !norm.Syncable || norm.TrackKey == "" || seenKeys[norm.TrackKey] {
				continue
			}
			seenKeys[norm.TrackKey] = true
			orderedKeys = append(orderedKeys, norm.TrackKey)
		}
		if len(orderedKeys) == 0 {
			writeJSON(w, http.StatusOK, model.PlaybackProgressListDTO{Items: []model.PlaybackProgressDTO{}})
			return
		}
		byKey, err := s.deps.Store.GetPlaybackProgressBatch(r.Context(), orderedKeys)
		if err != nil {
			writeDomainError(w, err)
			return
		}
		items := make([]model.PlaybackProgressDTO, 0, len(orderedKeys))
		for _, k := range orderedKeys {
			rec, ok := byKey[k]
			if !ok {
				continue
			}
			if unfinishedOnly && (rec.Completed || rec.PositionMS <= 0) {
				continue
			}
			if sourceFilter != "" && rec.Source != sourceFilter {
				continue
			}
			items = append(items, playbackProgressDTOFromRecord(rec))
			if hasExplicitLimit && len(items) >= limit {
				break
			}
		}
		writeJSON(w, http.StatusOK, model.PlaybackProgressListDTO{Items: items})
		return
	}

	recs, err := s.deps.Store.ListPlaybackProgress(r.Context(), store.PlaybackProgressListOptions{
		Limit:          limit,
		UnfinishedOnly: unfinishedOnly,
		Source:         sourceFilter,
	})
	if err != nil {
		writeDomainError(w, err)
		return
	}
	items := make([]model.PlaybackProgressDTO, 0, len(recs))
	for _, rec := range recs {
		items = append(items, playbackProgressDTOFromRecord(rec))
	}
	writeJSON(w, http.StatusOK, model.PlaybackProgressListDTO{Items: items})
}

func (s *Server) handlePlaybackProgressLookup(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	trackID := strings.TrimSpace(q.Get("track_id"))
	if trackID == "" {
		writeError(w, http.StatusBadRequest, "track_id 不能为空")
		return
	}
	source := strings.TrimSpace(q.Get("source"))
	sourceID := strings.TrimSpace(q.Get("source_id"))

	norm, err := s.resolveTrackIdentity(r.Context(), trackID, source, sourceID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if !norm.Syncable {
		writeJSON(w, http.StatusOK, model.PlaybackProgressLookupDTO{
			Found:    false,
			TrackKey: "",
			Item:     nil,
		})
		return
	}
	if s.deps.Store == nil {
		writeJSON(w, http.StatusOK, model.PlaybackProgressLookupDTO{
			Found:    false,
			TrackKey: norm.TrackKey,
			Item:     nil,
		})
		return
	}
	rec, found, err := s.deps.Store.GetPlaybackProgress(r.Context(), norm.TrackKey)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if !found {
		writeJSON(w, http.StatusOK, model.PlaybackProgressLookupDTO{
			Found:    false,
			TrackKey: norm.TrackKey,
			Item:     nil,
		})
		return
	}
	dto := playbackProgressDTOFromRecord(rec)
	writeJSON(w, http.StatusOK, model.PlaybackProgressLookupDTO{
		Found:    true,
		TrackKey: norm.TrackKey,
		Item:     &dto,
	})
}

func sanitizePlaybackProgressCover(raw string) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return ""
	}
	u, err := url.Parse(trimmed)
	if err != nil {
		return trimmed
	}
	q := u.Query()
	lowerPath := strings.ToLower(u.Path)
	if (strings.HasSuffix(lowerPath, "/rest/getcoverart") || strings.HasSuffix(lowerPath, "/rest/getcoverart.view")) &&
		(q.Has("u") && (q.Has("t") || q.Has("s") || q.Has("p"))) {
		if id := strings.TrimSpace(q.Get("id")); id != "" {
			return "/api/navidrome/cover/" + url.PathEscape(id)
		}
		return ""
	}
	removedToken := false
	for k := range q {
		if strings.EqualFold(k, "media_token") {
			q.Del(k)
			removedToken = true
		}
	}
	if !removedToken {
		return trimmed
	}
	u.RawQuery = q.Encode()
	if isMediaStreamPath(u.Path) {
		u.Scheme = ""
		u.Host = ""
	}
	return u.String()
}

func (s *Server) handlePlaybackProgressUpsert(w http.ResponseWriter, r *http.Request) {
	if s.deps.ReadOnly {
		writeError(w, http.StatusForbidden, "只读模式下不允许修改播放进度")
		return
	}
	var req model.PlaybackProgressUpsertRequest
	if !decodeJSON(w, r, s.defaultJSONLimit(), &req) {
		return
	}
	if strings.TrimSpace(req.TrackID) == "" {
		writeError(w, http.StatusBadRequest, "track_id 不能为空")
		return
	}

	norm, err := s.resolveTrackIdentity(r.Context(), req.TrackID, req.Source, req.SourceID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if !norm.Syncable {
		writeJSON(w, http.StatusOK, model.PlaybackProgressWriteDTO{
			OK:      true,
			Ignored: true,
			Item:    nil,
		})
		return
	}
	if s.deps.Store == nil {
		writeError(w, http.StatusServiceUnavailable, "存储服务未初始化")
		return
	}

	serverNow := time.Now().UTC().UnixMilli()
	posMS, durMS, completed := store.NormalizePlaybackProgressState(req.PositionMS, req.DurationMS, req.Completed)
	clientUpdatedAt := store.ClampPlaybackProgressClientUpdatedAt(req.ClientUpdatedAt, serverNow)

	saved, ignored, err := s.deps.Store.UpsertPlaybackProgress(r.Context(), store.PlaybackProgressRecord{
		TrackKey:        norm.TrackKey,
		RawTrackID:      norm.TrackID,
		Source:          norm.Source,
		SourceID:        norm.SourceID,
		Title:           req.Title,
		Artist:          req.Artist,
		Album:           req.Album,
		Cover:           sanitizePlaybackProgressCover(req.Cover),
		PositionMS:      posMS,
		DurationMS:      durMS,
		Completed:       completed,
		ClientUpdatedAt: clientUpdatedAt,
		UpdatedAt:       serverNow,
	})
	if err != nil {
		writeDomainError(w, err)
		return
	}
	dto := playbackProgressDTOFromRecord(saved)
	writeJSON(w, http.StatusOK, model.PlaybackProgressWriteDTO{
		OK:      true,
		Ignored: ignored,
		Item:    &dto,
	})
}

func (s *Server) handlePlaybackProgressDelete(w http.ResponseWriter, r *http.Request) {
	if s.deps.ReadOnly {
		writeError(w, http.StatusForbidden, "只读模式下不允许删除播放进度")
		return
	}
	q := r.URL.Query()
	rawAll := strings.TrimSpace(q.Get("all"))
	if rawAll == "1" || strings.EqualFold(rawAll, "true") {
		if s.deps.Store == nil {
			writeError(w, http.StatusServiceUnavailable, "存储服务未初始化")
			return
		}
		n, err := s.deps.Store.ClearPlaybackProgress(r.Context())
		if err != nil {
			writeDomainError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, model.PlaybackProgressDeleteDTO{
			OK:           true,
			Deleted:      n > 0,
			DeletedCount: n,
			TrackKey:     "",
		})
		return
	}
	trackID := strings.TrimSpace(q.Get("track_id"))
	if trackID == "" {
		writeError(w, http.StatusBadRequest, "track_id 不能为空")
		return
	}
	source := strings.TrimSpace(q.Get("source"))
	sourceID := strings.TrimSpace(q.Get("source_id"))

	norm, err := s.resolveTrackIdentity(r.Context(), trackID, source, sourceID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if !norm.Syncable {
		writeJSON(w, http.StatusOK, model.PlaybackProgressDeleteDTO{
			OK:       true,
			Deleted:  false,
			TrackKey: "",
		})
		return
	}
	if s.deps.Store == nil {
		writeError(w, http.StatusServiceUnavailable, "存储服务未初始化")
		return
	}
	deleted, err := s.deps.Store.DeletePlaybackProgress(r.Context(), norm.TrackKey)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	var deletedCount int64
	if deleted {
		deletedCount = 1
	}
	writeJSON(w, http.StatusOK, model.PlaybackProgressDeleteDTO{
		OK:           true,
		Deleted:      deleted,
		DeletedCount: deletedCount,
		TrackKey:     norm.TrackKey,
	})
}
