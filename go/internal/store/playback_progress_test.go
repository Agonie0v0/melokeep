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
