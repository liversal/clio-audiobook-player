package de.clio.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import de.clio.core.data.repo.ChapterRepo
import de.clio.core.logging.api.Logger
import de.clio.core.playback.session.MediaId
import de.clio.core.playback.session.toMediaIdOrNull
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

@Inject
class DurationInconsistenciesUpdater(private val chapterRepo: ChapterRepo) : Player.Listener {

  private lateinit var player: Player

  private val scope = MainScope()

  fun attachTo(player: Player) {
    this.player = player
    player.addListener(this)
  }

  override fun onPlaybackStateChanged(playbackState: Int) {
    if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) {
      updateDurationIfNeeded()
    }
  }

  override fun onTimelineChanged(
    timeline: Timeline,
    reason: Int,
  ) {
    if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) {
      updateDurationIfNeeded()
    }
  }

  override fun onMediaItemTransition(
    mediaItem: MediaItem?,
    reason: Int,
  ) {
    if (player.playbackState == Player.STATE_READY) {
      updateDurationIfNeeded()
    }
  }

  private fun updateDurationIfNeeded() {
    val mediaItem = player.currentMediaItem ?: return
    val mediaId = mediaItem.mediaId.toMediaIdOrNull() ?: return
    val playerDuration = player.duration
    if (playerDuration == C.TIME_UNSET || playerDuration <= 0L) return

    val (chapterId, reportedDuration) = when (mediaId) {
      is MediaId.Chapter -> mediaId.chapterId to playerDuration
      is MediaId.ChapterMark -> {
        if (mediaItem.clippingConfiguration.endPositionMs != C.TIME_END_OF_SOURCE) {
          return
        }
        mediaId.chapterId to (mediaId.startMs + playerDuration)
      }
      is MediaId.Book, MediaId.Recent, MediaId.Root -> return
    }

    scope.launch {
      val chapter = chapterRepo.get(chapterId)
      if (chapter != null && reportedDuration > chapter.duration) {
        Logger.d(
          """For chapter=${chapter.id}, we had ${chapter.duration},
          |but the player reported $reportedDuration. Updating the chapter now
          """.trimMargin(),
        )
        chapterRepo.put(chapter.copy(duration = reportedDuration))
      }
    }
  }
}
