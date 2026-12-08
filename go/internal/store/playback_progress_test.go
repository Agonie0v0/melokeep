package store_test

import (
	"context"
	"testing"

	"github.com/agonie0v0/melokeep/internal/store"
)

func TestPlaybackProgressUpsertBackfillStaleWriteAndLifecycle(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	// 1. Initial insert clamps position and persists metadata.
	saved, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:song-1",
		RawTrackID:      "navidrome-song-1",
		Source:          "navidrome",
		SourceID:        "song-1",
		Title:           "Chapter 1",
		Artist:          "Narrator",
		Album:           "Book A",
		Cover:           "/api/navidrome/cover/song-1",
		PositionMS:      45000,
		DurationMS:      180000,
		ClientUpdatedAt: 2000,
		UpdatedAt:       1000,
	})
	if err != nil || ignored {
		t.Fatalf("initial upsert: ignored=%v err=%v", ignored, err)
	}
	if saved.PositionMS != 45000 || saved.Completed || saved.Title != "Chapter 1" {
		t.Fatalf("unexpected saved record: %+v", saved)
	}

	// 2. Out-of-order stale write (client_updated_at < existing.ClientUpdatedAt) must be ignored.
	staleResp, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:song-1",
		RawTrackID:      "navidrome-song-1",
		Source:          "navidrome",
		SourceID:        "song-1",
		Title:           "Stale Title",
		PositionMS:      10000,
		DurationMS:      180000,
		ClientUpdatedAt: 1500,
		UpdatedAt:       1100,
	})
	if err != nil || !ignored {
		t.Fatalf("expected stale write ignored, got ignored=%v err=%v", ignored, err)
	}
	if staleResp.PositionMS != 45000 || staleResp.Title != "Chapter 1" {
		t.Fatalf("stale write mutated existing record: %+v", staleResp)
	}

	// 3. Newer write with empty metadata/zero duration backfills from existing row.
	updated, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:song-1",
		PositionMS:      90000,
		DurationMS:      0,
		ClientUpdatedAt: 2500,
		UpdatedAt:       1200,
	})
	if err != nil || ignored {
		t.Fatalf("backfill upsert failed: ignored=%v err=%v", ignored, err)
	}
	if updated.Title != "Chapter 1" || updated.Artist != "Narrator" || updated.Album != "Book A" ||
		updated.Cover != "/api/navidrome/cover/song-1" || updated.DurationMS != 180000 ||
		updated.RawTrackID != "navidrome-song-1" || updated.PositionMS != 90000 {
		t.Fatalf("expected metadata & duration backfilled, got %+v", updated)
	}

	// 4. Auto-completion when near end (with duration backfilled from existing row).
	completedRec, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:song-1",
		PositionMS:      176000,
		DurationMS:      0,
		ClientUpdatedAt: 3000,
		UpdatedAt:       1300,
	})
	if err != nil || ignored {
		t.Fatalf("completion upsert failed: ignored=%v err=%v", ignored, err)
	}
	if !completedRec.Completed || completedRec.PositionMS != 0 {
		t.Fatalf("expected auto-completed and position reset to 0, got %+v", completedRec)
	}

	// 5. Seed additional rows to test batch lookup, unfinished_only, source filter, and ordering.
	if _, _, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:a1",
		RawTrackID:      "asset:a1",
		Source:          "local",
		SourceID:        "a1",
		Title:           "Local Episode",
		PositionMS:      12000,
		DurationMS:      60000,
		ClientUpdatedAt: 1000,
		UpdatedAt:       1400,
	}); err != nil {
		t.Fatalf("upsert asset:a1: %v", err)
	}
	if _, _, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "provider:bilibili:BV1",
		RawTrackID:      "pub-1",
		Source:          "bilibili",
		SourceID:        "BV1",
		Title:           "Podcast Zero Pos",
		PositionMS:      0,
		DurationMS:      60000,
		ClientUpdatedAt: 1000,
		UpdatedAt:       1500,
	}); err != nil {
		t.Fatalf("upsert provider zero pos: %v", err)
	}
	if _, _, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "provider:bilibili:BV2",
		RawTrackID:      "pub-2",
		Source:          "bilibili",
		SourceID:        "BV2",
		Title:           "Podcast Active",
		PositionMS:      25000,
		DurationMS:      120000,
		ClientUpdatedAt: 1000,
		UpdatedAt:       1600,
	}); err != nil {
		t.Fatalf("upsert provider active: %v", err)
	}

	got, ok, err := st.GetPlaybackProgress(ctx, "asset:a1")
	if err != nil || !ok || got.PositionMS != 12000 {
		t.Fatalf("GetPlaybackProgress(asset:a1): ok=%v err=%v got=%+v", ok, err, got)
	}

	batch, err := st.GetPlaybackProgressBatch(ctx, []string{"asset:a1", "missing:1", "provider:bilibili:BV2"})
	if err != nil {
		t.Fatalf("GetPlaybackProgressBatch: %v", err)
	}
	if len(batch) != 2 || batch["asset:a1"].Title != "Local Episode" || batch["provider:bilibili:BV2"].PositionMS != 25000 {
		t.Fatalf("unexpected batch result: %+v", batch)
	}

	unfinished, err := st.ListPlaybackProgress(ctx, store.PlaybackProgressListOptions{
		UnfinishedOnly: true,
		Limit:          50,
	})
	if err != nil {
		t.Fatalf("ListPlaybackProgress unfinished: %v", err)
	}
	if len(unfinished) != 2 || unfinished[0].TrackKey != "provider:bilibili:BV2" || unfinished[1].TrackKey != "asset:a1" {
		t.Fatalf("unexpected unfinished list: %+v", unfinished)
	}

	biliOnly, err := st.ListPlaybackProgress(ctx, store.PlaybackProgressListOptions{
		Source: "bilibili",
		Limit:  50,
	})
	if err != nil {
		t.Fatalf("ListPlaybackProgress source=bilibili: %v", err)
	}
	if len(biliOnly) != 2 {
		t.Fatalf("expected 2 bilibili rows, got %d", len(biliOnly))
	}

	deleted, err := st.DeletePlaybackProgress(ctx, "asset:a1")
	if err != nil || !deleted {
		t.Fatalf("DeletePlaybackProgress(asset:a1): deleted=%v err=%v", deleted, err)
	}
	deletedAgain, err := st.DeletePlaybackProgress(ctx, "asset:a1")
	if err != nil || deletedAgain {
		t.Fatalf("expected second delete false, got deleted=%v err=%v", deletedAgain, err)
	}
}

func TestPlaybackProgressFastClockClampAndHealing(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	const serverNow int64 = 1_700_000_000_000
	const oneDayMS int64 = 24 * 60 * 60 * 1000

	// 1. A device with a clock 1 day ahead writes progress; client_updated_at must be clamped to serverNow.
	fastSaved, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:fast-1",
		RawTrackID:      "navidrome-fast-1",
		Source:          "navidrome",
		SourceID:        "fast-1",
		Title:           "Clock Skew Episode",
		PositionMS:      30000,
		DurationMS:      300000,
		ClientUpdatedAt: serverNow + oneDayMS,
		UpdatedAt:       serverNow,
	})
	if err != nil || ignored {
		t.Fatalf("fast-clock upsert failed: ignored=%v err=%v", ignored, err)
	}
	if fastSaved.ClientUpdatedAt != serverNow {
		t.Fatalf("expected fast client_updated_at clamped to serverNow=%d, got %d", serverNow, fastSaved.ClientUpdatedAt)
	}

	// 2. A normal-clock device writing 1 second later must NOT be blocked.
	normalSaved, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:fast-1",
		PositionMS:      45000,
		DurationMS:      300000,
		ClientUpdatedAt: serverNow + 1000,
		UpdatedAt:       serverNow + 1000,
	})
	if err != nil || ignored {
		t.Fatalf("normal-clock write blocked after fast-clock write: ignored=%v err=%v", ignored, err)
	}
	if normalSaved.PositionMS != 45000 || normalSaved.ClientUpdatedAt != serverNow+1000 {
		t.Fatalf("unexpected normalSaved: %+v", normalSaved)
	}

	// 3. Moderate clock skew within the allowed 60s window still preserves out-of-order rejection.
	skewSaved, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:skew-ok",
		PositionMS:      60000,
		DurationMS:      300000,
		ClientUpdatedAt: serverNow + 30_000,
		UpdatedAt:       serverNow,
	})
	if err != nil || ignored || skewSaved.ClientUpdatedAt != serverNow+30_000 {
		t.Fatalf("expected +30s skew preserved, got ignored=%v err=%v rec=%+v", ignored, err, skewSaved)
	}
	staleSkew, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "navidrome:skew-ok",
		PositionMS:      50000,
		DurationMS:      300000,
		ClientUpdatedAt: serverNow + 25_000,
		UpdatedAt:       serverNow + 500,
	})
	if err != nil || !ignored || staleSkew.PositionMS != 60000 {
		t.Fatalf("expected out-of-order +25s write ignored, got ignored=%v err=%v rec=%+v", ignored, err, staleSkew)
	}

	// 4. Pre-existing poisoned row in DB with far-future client_updated_at is healed by a normal-clock write.
	if _, err := st.Writer().ExecContext(ctx, `
		INSERT INTO playback_progress(
			track_key, raw_track_id, source, source_id,
			title, artist, album, cover,
			position_ms, duration_ms, completed,
			client_updated_at, updated_at
		) VALUES(?, ?, ?, ?, ?, '', '', '', ?, ?, 0, ?, ?)
	`, "asset:poisoned", "asset:poisoned", "local", "poisoned", "Poisoned Track", 20000, 200000, serverNow+2*oneDayMS, serverNow-5000); err != nil {
		t.Fatalf("seed poisoned row: %v", err)
	}
	healed, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:poisoned",
		PositionMS:      80000,
		DurationMS:      200000,
		ClientUpdatedAt: serverNow,
		UpdatedAt:       serverNow,
	})
	if err != nil || ignored || healed.PositionMS != 80000 || healed.ClientUpdatedAt != serverNow {
		t.Fatalf("expected poisoned row healed by normal write, got ignored=%v err=%v rec=%+v", ignored, err, healed)
	}
}

func TestPlaybackProgressZeroOrMissingClientUpdatedAtCannotBypassStaleCheck(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	// 1. Seed a valid timestamped record.
	if _, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:protected",
		RawTrackID:      "asset:protected",
		Source:          "local",
		SourceID:        "protected",
		Title:           "Protected Track",
		PositionMS:      60000,
		DurationMS:      180000,
		ClientUpdatedAt: 50000,
		UpdatedAt:       50000,
	}); err != nil || ignored {
		t.Fatalf("seed protected record: ignored=%v err=%v", ignored, err)
	}

	// 2. Writing with client_updated_at = 0 MUST NOT overwrite existing progress.
	zeroResp, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:protected",
		PositionMS:      10000,
		DurationMS:      180000,
		ClientUpdatedAt: 0,
		UpdatedAt:       51000,
	})
	if err != nil || !ignored || zeroResp.PositionMS != 60000 {
		t.Fatalf("expected client_updated_at=0 ignored, got ignored=%v err=%v rec=%+v", ignored, err, zeroResp)
	}

	// 3. Writing with negative client_updated_at MUST also be ignored.
	negResp, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:protected",
		PositionMS:      5000,
		DurationMS:      180000,
		ClientUpdatedAt: -100,
		UpdatedAt:       52000,
	})
	if err != nil || !ignored || negResp.PositionMS != 60000 {
		t.Fatalf("expected negative client_updated_at ignored, got ignored=%v err=%v rec=%+v", ignored, err, negResp)
	}

	// 4. Fresh record inserted without client_updated_at anchors at server time so stale & zero writes are blocked.
	fresh, ignored, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:anchored",
		PositionMS:      30000,
		DurationMS:      180000,
		ClientUpdatedAt: 0,
		UpdatedAt:       70000,
	})
	if err != nil || ignored || fresh.ClientUpdatedAt != 70000 {
		t.Fatalf("expected fresh zero-timestamp insert anchored at 70000, got ignored=%v err=%v rec=%+v", ignored, err, fresh)
	}
	if resp, ig, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:anchored",
		PositionMS:      12000,
		DurationMS:      180000,
		ClientUpdatedAt: 65000,
		UpdatedAt:       71000,
	}); err != nil || !ig || resp.PositionMS != 30000 {
		t.Fatalf("expected stale write after anchored insert ignored, got ignored=%v err=%v rec=%+v", ig, err, resp)
	}
	if resp, ig, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:anchored",
		PositionMS:      15000,
		DurationMS:      180000,
		ClientUpdatedAt: 0,
		UpdatedAt:       72000,
	}); err != nil || !ig || resp.PositionMS != 30000 {
		t.Fatalf("expected second zero-timestamp write ignored, got ignored=%v err=%v rec=%+v", ig, err, resp)
	}
	if resp, ig, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:anchored",
		PositionMS:      90000,
		DurationMS:      180000,
		ClientUpdatedAt: 75000,
		UpdatedAt:       75000,
	}); err != nil || ig || resp.PositionMS != 90000 {
		t.Fatalf("expected newer timestamped write accepted, got ignored=%v err=%v rec=%+v", ig, err, resp)
	}
}

func TestClearPlaybackProgress(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	// Clearing an empty table returns 0 rows deleted without error.
	n, err := st.ClearPlaybackProgress(ctx)
	if err != nil || n != 0 {
		t.Fatalf("ClearPlaybackProgress(empty): n=%d err=%v", n, err)
	}

	// Seed multiple records (unfinished, completed, zero position across sources).
	seed := []store.PlaybackProgressRecord{
		{
			TrackKey:        "navidrome:song-1",
			RawTrackID:      "navidrome-song-1",
			Source:          "navidrome",
			SourceID:        "song-1",
			Title:           "Song 1",
			PositionMS:      45000,
			DurationMS:      600000,
			ClientUpdatedAt: 1000,
			UpdatedAt:       1000,
		},
		{
			TrackKey:        "asset:a1",
			RawTrackID:      "asset:a1",
			Source:          "local",
			SourceID:        "a1",
			Title:           "Audio Book 1",
			PositionMS:      120000,
			DurationMS:      900000,
			ClientUpdatedAt: 2000,
			UpdatedAt:       2000,
		},
		{
			TrackKey:        "provider:bilibili:BV1",
			RawTrackID:      "pub-1",
			Source:          "bilibili",
			SourceID:        "BV1",
			Title:           "Completed Episode",
			PositionMS:      0,
			DurationMS:      300000,
			Completed:       true,
			ClientUpdatedAt: 3000,
			UpdatedAt:       3000,
		},
	}
	for _, rec := range seed {
		if _, ignored, err := st.UpsertPlaybackProgress(ctx, rec); err != nil || ignored {
			t.Fatalf("seed %s: ignored=%v err=%v", rec.TrackKey, ignored, err)
		}
	}

	n, err = st.ClearPlaybackProgress(ctx)
	if err != nil || n != int64(len(seed)) {
		t.Fatalf("ClearPlaybackProgress(seeded): n=%d want=%d err=%v", n, len(seed), err)
	}

	remaining, err := st.ListPlaybackProgress(ctx, store.PlaybackProgressListOptions{Limit: 50})
	if err != nil || len(remaining) != 0 {
		t.Fatalf("expected empty list after clear, got len=%d err=%v", len(remaining), err)
	}
	if _, found, err := st.GetPlaybackProgress(ctx, "navidrome:song-1"); err != nil || found {
		t.Fatalf("expected navidrome:song-1 removed, got found=%v err=%v", found, err)
	}

	// Clearing again is idempotent and returns 0.
	n, err = st.ClearPlaybackProgress(ctx)
	if err != nil || n != 0 {
		t.Fatalf("ClearPlaybackProgress(second): n=%d err=%v", n, err)
	}
}
