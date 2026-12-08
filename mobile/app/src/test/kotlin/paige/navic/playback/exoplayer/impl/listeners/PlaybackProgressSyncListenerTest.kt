package paige.navic.playback.exoplayer.impl.listeners

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import io.github.agonie0v0.melokeep.shared.MeloContinueListeningPrefs
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgress
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressDeleteResponse
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressLookupResponse
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressUpsertRequest
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressWriteResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackProgressSyncListenerTest {

	private class FakePlayerController {
		var currentMediaItem: MediaItem? = null
		var currentPositionMs: Long = 0L
		var durationMs: Long = 0L
		var isPlaying: Boolean = false
		var playWhenReady: Boolean = false
		var playbackState: Int = Player.STATE_READY
		val seekCalls = mutableListOf<Long>()
		val listeners = mutableListOf<Player.Listener>()

		val player: Player = Proxy.newProxyInstance(
			Player::class.java.classLoader,
			arrayOf(Player::class.java),
		) { _, method, args ->
			when (method.name) {
				"addListener" -> {
					(args?.firstOrNull() as? Player.Listener)?.let { listeners.add(it) }
					Unit
				}
				"removeListener" -> {
					(args?.firstOrNull() as? Player.Listener)?.let { listeners.remove(it) }
					Unit
				}
				"getCurrentMediaItem" -> currentMediaItem
				"getCurrentPosition" -> currentPositionMs
				"getDuration" -> durationMs
				"isPlaying" -> isPlaying
				"getPlayWhenReady" -> playWhenReady
				"getPlaybackState" -> playbackState
				"seekTo" -> {
					val target = when (args?.size) {
						1 -> (args[0] as? Number)?.toLong() ?: 0L
						2 -> (args[1] as? Number)?.toLong() ?: 0L
						else -> 0L
					}
					seekCalls.add(target)
					currentPositionMs = target
					Unit
				}
				else -> when (method.returnType) {
					Boolean::class.javaPrimitiveType -> false
					Int::class.javaPrimitiveType -> 0
					Long::class.javaPrimitiveType -> 0L
					Float::class.javaPrimitiveType -> 0f
					Double::class.javaPrimitiveType -> 0.0
					else -> null
				}
			}
		} as Player
	}

	private class FakeBackend(
		initialPrefs: MeloContinueListeningPrefs = MeloContinueListeningPrefs(),
		var authenticated: Boolean = true,
	) : PlaybackProgressSyncBackend {
		val prefsFlow = MutableStateFlow(initialPrefs)
		override val continueListeningPrefs: StateFlow<MeloContinueListeningPrefs>
			get() = prefsFlow

		var lookupHandler: (String, String?, String?) -> MeloPlaybackProgressLookupResponse =
			{ _, _, _ -> MeloPlaybackProgressLookupResponse(found = false, item = null) }

		val lookupCalls = mutableListOf<String>()
		val savedRequests = mutableListOf<MeloPlaybackProgressUpsertRequest>()
		val deletedTrackIds = mutableListOf<String>()
		val resumedNotices = mutableListOf<String>()
		var refreshCount: Int = 0

		override fun isAuthenticated(): Boolean = authenticated

		override fun sanitizeCoverUrl(url: String): String? = url

		override suspend fun lookupPlaybackProgress(
			trackId: String,
			source: String?,
			sourceId: String?,
		): MeloPlaybackProgressLookupResponse {
			lookupCalls.add(trackId)
			return lookupHandler(trackId, source, sourceId)
		}

		override suspend fun savePlaybackProgress(
			request: MeloPlaybackProgressUpsertRequest,
		): MeloPlaybackProgressWriteResponse {
			savedRequests.add(request)
			return MeloPlaybackProgressWriteResponse(
				ok = true,
				item = MeloPlaybackProgress(
					trackId = request.trackId,
					source = request.source.orEmpty(),
					sourceId = request.sourceId.orEmpty(),
					positionMs = request.positionMs,
					durationMs = request.durationMs,
					completed = request.completed == true,
					updatedAt = 1_000L + savedRequests.size,
				),
			)
		}

		override suspend fun deletePlaybackProgress(
			trackId: String,
			source: String?,
			sourceId: String?,
		): MeloPlaybackProgressDeleteResponse {
			deletedTrackIds.add(trackId)
			return MeloPlaybackProgressDeleteResponse(ok = true, deleted = true, deletedCount = 1L)
		}

		override fun refreshProgressList() {
			refreshCount += 1
		}

		override fun notifyPlaybackResumed(clock: String) {
			resumedNotices.add(clock)
		}
	}

	private fun buildMediaItem(
		mediaId: String,
		durationMs: Long,
		title: String = "Track $mediaId",
	): MediaItem = MediaItem.Builder()
		.setMediaId(mediaId)
		.setMediaMetadata(
			MediaMetadata.Builder()
				.setTitle(title)
				.setArtist("Artist")
				.setAlbumTitle("Album")
				.setDurationMs(durationMs)
				.build()
		)
		.build()

	private fun createListener(
		fakePlayer: FakePlayerController,
		backend: FakeBackend,
		explicitMap: Map<String, Pair<Boolean, Long>> = emptyMap(),
	): PlaybackProgressSyncListener = PlaybackProgressSyncListener(
		player = fakePlayer.player,
		backend = backend,
		mainDispatcher = Dispatchers.Unconfined,
		ioDispatcher = Dispatchers.Unconfined,
		elapsedRealtimeProvider = { 10_000L },
		explicitResumeReader = { item -> explicitMap[item.mediaId] ?: (false to 0L) },
	)

	@Test
	fun featureDisabledPerformsNoLookupSaveOrDelete() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = false,
				resumeMinDurationSec = -1,
			),
		)
		val listener = createListener(fakePlayer, backend)

		val longTrack = buildMediaItem("song-1", durationMs = 900_000L)
		val nextTrack = buildMediaItem("song-2", durationMs = 900_000L)
		fakePlayer.currentMediaItem = longTrack
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		fakePlayer.isPlaying = true
		listener.onMediaItemTransition(longTrack, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		fakePlayer.currentPositionMs = 120_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false)

		fakePlayer.currentMediaItem = nextTrack
		listener.onMediaItemTransition(nextTrack, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
		listener.onPlaybackStateChanged(Player.STATE_ENDED)
		listener.release()

		assertTrue(backend.lookupCalls.isEmpty())
		assertTrue(backend.savedRequests.isEmpty())
		assertTrue(backend.deletedTrackIds.isEmpty())
	}

	@Test
	fun manualSkipWithDefaultPrefsRevokesSessionTempRecordAndNeverSavesAgain() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				recordOnManualSkip = false,
				minRecordPositionSec = 30,
			),
		)
		val listener = createListener(fakePlayer, backend)

		val trackA = buildMediaItem("song-a", durationMs = 900_000L)
		val trackB = buildMediaItem("song-b", durationMs = 900_000L)

		fakePlayer.currentMediaItem = trackA
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		fakePlayer.isPlaying = true
		listener.onMediaItemTransition(trackA, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		// 暂停在 60 秒，满足时长门槛与最短有效收听时长 -> 写入一次临时进度
		fakePlayer.currentPositionMs = 60_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false)
		assertEquals(1, backend.savedRequests.size)
		assertEquals("song-a", backend.savedRequests.single().trackId)
		assertEquals(60_000L, backend.savedRequests.single().positionMs)

		// 随后在 75 秒手动切歌 -> 不再上报当前进度，且主动撤销本次产生的临时记录
		fakePlayer.currentPositionMs = 75_000L
		fakePlayer.currentMediaItem = trackB
		listener.onMediaItemTransition(trackB, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)

		assertEquals(1, backend.savedRequests.size)
		assertEquals(listOf("song-a"), backend.deletedTrackIds)
		assertTrue(backend.refreshCount >= 2)
		listener.release()
	}

	@Test
	fun manualSkipProtectsExistingPriorRemoteUnfinishedRecord() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				autoResumeOnPlay = false,
				recordOnManualSkip = false,
				minRecordPositionSec = 30,
			),
		).apply {
			lookupHandler = { trackId, _, _ ->
				if (trackId == "song-prior") {
					MeloPlaybackProgressLookupResponse(
						found = true,
						item = MeloPlaybackProgress(
							trackId = "song-prior",
							positionMs = 180_000L,
							durationMs = 900_000L,
							completed = false,
							updatedAt = 500L,
						),
					)
				} else {
					MeloPlaybackProgressLookupResponse(found = false, item = null)
				}
			}
		}
		val listener = createListener(fakePlayer, backend)

		val trackPrior = buildMediaItem("song-prior", durationMs = 900_000L)
		val trackNext = buildMediaItem("song-next", durationMs = 900_000L)

		fakePlayer.currentMediaItem = trackPrior
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		fakePlayer.isPlaying = true
		listener.onMediaItemTransition(trackPrior, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		// autoResumeOnPlay == false -> 普通点播不自动跳转
		assertTrue(fakePlayer.seekCalls.isEmpty())
		assertTrue(backend.resumedNotices.isEmpty())

		// 播到 45 秒暂停写入进度，然后手动切歌 -> 因为播放前远程已有未播完记录，不可误删
		fakePlayer.currentPositionMs = 45_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false)
		assertEquals(1, backend.savedRequests.size)

		fakePlayer.currentMediaItem = trackNext
		listener.onMediaItemTransition(trackNext, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)

		assertEquals(1, backend.savedRequests.size)
		assertTrue(backend.deletedTrackIds.isEmpty())
		listener.release()
	}

	@Test
	fun explicitContinueResumeSeeksEvenWhenAutoResumeOnPlayIsFalseAndProtectsRecord() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				autoResumeOnPlay = false,
				recordOnManualSkip = false,
				minRecordPositionSec = 30,
			),
		)
		val trackResume = buildMediaItem("song-resume", durationMs = 900_000L)
		val trackOther = buildMediaItem("song-other", durationMs = 900_000L)
		val listener = createListener(
			fakePlayer = fakePlayer,
			backend = backend,
			explicitMap = mapOf("song-resume" to (true to 240_000L)),
		)

		// 模拟 player 起播瞬间仍在 0ms（需要 listener 兜底定位到 240_000ms）
		fakePlayer.currentMediaItem = trackResume
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		fakePlayer.isPlaying = true
		listener.onMediaItemTransition(trackResume, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		assertEquals(listOf(240_000L), fakePlayer.seekCalls)
		assertEquals(240_000L, fakePlayer.currentPositionMs)

		// 暂停上报后切歌 -> 显式从继续收听起播视为已有远程未播完记录，绝不撤销删除
		fakePlayer.currentPositionMs = 260_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false)
		assertEquals(1, backend.savedRequests.size)

		fakePlayer.currentMediaItem = trackOther
		listener.onMediaItemTransition(trackOther, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
		assertTrue(backend.deletedTrackIds.isEmpty())
		listener.release()
	}

	@Test
	fun manualSkipWithRecordOnSkipEnabledHonorsDurationAndMinPositionPolicy() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				recordOnManualSkip = true,
				minRecordPositionSec = 30,
			),
		)
		val listener = createListener(fakePlayer, backend)

		// 1. 短歌（3 分钟 < 10 分钟门槛）即使播了 60 秒切歌也不上报
		val shortTrack = buildMediaItem("short-1", durationMs = 180_000L)
		val longTrack1 = buildMediaItem("long-1", durationMs = 900_000L)
		val longTrack2 = buildMediaItem("long-2", durationMs = 900_000L)

		fakePlayer.currentMediaItem = shortTrack
		fakePlayer.durationMs = 180_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(shortTrack, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
		fakePlayer.currentPositionMs = 60_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false) // 暂停也不应上报短歌
		fakePlayer.currentMediaItem = longTrack1
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(longTrack1, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
		assertTrue(backend.savedRequests.isEmpty())

		// 2. 长歌但只播了 10 秒（< 30 秒）切歌也不上报
		fakePlayer.currentPositionMs = 10_000L
		fakePlayer.isPlaying = false
		listener.onIsPlayingChanged(false)
		fakePlayer.currentMediaItem = longTrack2
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(longTrack2, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
		assertTrue(backend.savedRequests.isEmpty())

		// 3. 长歌播了 45 秒（>= 30 秒），通过 onPositionDiscontinuity 捕获切歌位置后切走 -> 上报
		fakePlayer.currentPositionMs = 45_000L
		listener.onPositionDiscontinuity(
			Player.PositionInfo(null, 0, longTrack2, null, 0, 45_000L, 45_000L, -1, -1),
			Player.PositionInfo(null, 1, shortTrack, null, 1, 0L, 0L, -1, -1),
			Player.DISCONTINUITY_REASON_SEEK,
		)
		fakePlayer.currentMediaItem = shortTrack
		fakePlayer.durationMs = 180_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(shortTrack, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)

		assertEquals(1, backend.savedRequests.size)
		assertEquals("long-2", backend.savedRequests.single().trackId)
		assertEquals(45_000L, backend.savedRequests.single().positionMs)
		listener.release()
	}

	@Test
	fun naturalFinishMarksEligibleTrackCompletedAndSkipsIneligibleShortTrack() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				recordOnManualSkip = false,
				minRecordPositionSec = 30,
			),
		)
		val listener = createListener(fakePlayer, backend)

		// 短歌自然播完且无历史记录 -> 不发送 completed 请求
		val shortTrack = buildMediaItem("short-auto", durationMs = 200_000L)
		val longTrack = buildMediaItem("long-auto", durationMs = 900_000L)
		fakePlayer.currentMediaItem = shortTrack
		fakePlayer.durationMs = 200_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(shortTrack, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		listener.onPositionDiscontinuity(
			Player.PositionInfo(null, 0, shortTrack, null, 0, 199_000L, 199_000L, -1, -1),
			Player.PositionInfo(null, 1, longTrack, null, 1, 0L, 0L, -1, -1),
			Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
		)
		fakePlayer.currentMediaItem = longTrack
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(longTrack, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
		assertTrue(backend.savedRequests.isEmpty())

		// 达标长音频自然播完 -> 标记 completed = true
		listener.onPositionDiscontinuity(
			Player.PositionInfo(null, 0, longTrack, null, 0, 898_000L, 898_000L, -1, -1),
			Player.PositionInfo(null, 1, shortTrack, null, 1, 0L, 0L, -1, -1),
			Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
		)
		fakePlayer.currentMediaItem = shortTrack
		fakePlayer.durationMs = 200_000L
		fakePlayer.currentPositionMs = 0L
		listener.onMediaItemTransition(shortTrack, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

		assertEquals(1, backend.savedRequests.size)
		assertEquals("long-auto", backend.savedRequests.single().trackId)
		assertEquals(true, backend.savedRequests.single().completed)
		assertEquals(0L, backend.savedRequests.single().positionMs)
		listener.release()
	}

	@Test
	fun autoResumeOnPlayEnabledSeeksToRemotePosition() {
		val fakePlayer = FakePlayerController()
		val backend = FakeBackend(
			initialPrefs = MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = 600,
				autoResumeOnPlay = true,
			),
		).apply {
			lookupHandler = { _, _, _ ->
				MeloPlaybackProgressLookupResponse(
					found = true,
					item = MeloPlaybackProgress(
						trackId = "song-auto",
						positionMs = 150_000L,
						durationMs = 900_000L,
						completed = false,
						updatedAt = 2_000L,
					),
				)
			}
		}
		val listener = createListener(fakePlayer, backend)

		val track = buildMediaItem("song-auto", durationMs = 900_000L)
		fakePlayer.currentMediaItem = track
		fakePlayer.durationMs = 900_000L
		fakePlayer.currentPositionMs = 0L
		fakePlayer.isPlaying = true
		listener.onMediaItemTransition(track, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)

		assertEquals(listOf(150_000L), fakePlayer.seekCalls)
		assertEquals(listOf("02:30"), backend.resumedNotices)
		listener.release()
	}
}
