package de.clio.core.playback.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaItem.ClippingConfiguration
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.clio.core.data.BookId
import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.MarkData
import de.clio.core.data.repo.ChapterRepo
import de.clio.core.playback.session.MediaId
import de.clio.core.playback.session.MediaItemProvider
import de.clio.core.playback.session.search.book
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DurationInconsistenciesUpdaterTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `playbackItems does not end-clip single mark or last chapter mark`() {
    val provider = MediaItemProvider(mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
    val singleMarkChapter = Chapter(
      id = ChapterId("file:///single.mp3"),
      name = "Single",
      duration = 480_000L,
      fileLastModified = Instant.EPOCH,
      fileSize = 1024L,
      markData = emptyList(),
    )
    val multiMarkChapter = Chapter(
      id = ChapterId("file:///multi.m4b"),
      name = "Multi",
      duration = 600_000L,
      fileLastModified = Instant.EPOCH,
      fileSize = 2048L,
      markData = listOf(
        MarkData(startMs = 0L, name = "Part 1"),
        MarkData(startMs = 200_000L, name = "Part 2"),
      ),
    )

    val items = provider.playbackItems(book(listOf(singleMarkChapter, multiMarkChapter)))

    assertEquals(expected = 3, actual = items.size)
    assertEquals(expected = ClippingConfiguration.UNSET, actual = items[0].clippingConfiguration)
    assertEquals(expected = 0L, actual = items[1].clippingConfiguration.startPositionMs)
    assertEquals(expected = 199_999L, actual = items[1].clippingConfiguration.endPositionMs)
    assertEquals(expected = 200_000L, actual = items[2].clippingConfiguration.startPositionMs)
    assertEquals(expected = C.TIME_END_OF_SOURCE, actual = items[2].clippingConfiguration.endPositionMs)
  }

  @Test
  fun `updates underestimated chapter duration for unclipped chapter mark`() = runTest {
    val chapterId = ChapterId("file:///audio.mp3")
    val chapterRepo = InMemoryChapterRepo(
      Chapter(
        id = chapterId,
        name = "Audio",
        duration = 480_000L,
        fileLastModified = Instant.EPOCH,
        fileSize = 1024L,
        markData = emptyList(),
      ),
    )
    val mediaId = MediaId.ChapterMark(
      bookId = BookId("file:///audio.mp3"),
      chapterId = chapterId,
      markIndex = 0,
      startMs = 0L,
      endMs = 479_999L,
    )
    val mediaItem = MediaItem.Builder()
      .setMediaId(Json.encodeToString(MediaId.serializer(), mediaId))
      .setClippingConfiguration(ClippingConfiguration.UNSET)
      .build()

    val player = mockk<Player>(relaxed = true) {
      every { currentMediaItem } returns mediaItem
      every { duration } returns 600_000L
      every { playbackState } returns Player.STATE_READY
    }

    val updater = DurationInconsistenciesUpdater(chapterRepo)
    updater.attachTo(player)
    updater.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)

    assertEquals(expected = 600_000L, actual = chapterRepo.get(chapterId)?.duration)
  }

  @Test
  fun `does not overwrite chapter duration with clipped intermediate mark or shorter estimate`() = runTest {
    val chapterId = ChapterId("file:///audio.mp3")
    val chapterRepo = InMemoryChapterRepo(
      Chapter(
        id = chapterId,
        name = "Audio",
        duration = 600_000L,
        fileLastModified = Instant.EPOCH,
        fileSize = 1024L,
        markData = emptyList(),
      ),
    )
    val mediaId = MediaId.ChapterMark(
      bookId = BookId("file:///audio.mp3"),
      chapterId = chapterId,
      markIndex = 0,
      startMs = 0L,
      endMs = 200_000L,
    )
    val clippedItem = MediaItem.Builder()
      .setMediaId(Json.encodeToString(MediaId.serializer(), mediaId))
      .setClippingConfiguration(
        ClippingConfiguration.Builder()
          .setStartPositionMs(0L)
          .setEndPositionMs(200_000L)
          .build(),
      )
      .build()

    val player = mockk<Player>(relaxed = true) {
      every { currentMediaItem } returns clippedItem
      every { duration } returns 200_000L
      every { playbackState } returns Player.STATE_READY
    }

    val updater = DurationInconsistenciesUpdater(chapterRepo)
    updater.attachTo(player)
    updater.onPlaybackStateChanged(Player.STATE_READY)

    assertEquals(expected = 600_000L, actual = chapterRepo.get(chapterId)?.duration)

    val unclippedShorterItem = MediaItem.Builder()
      .setMediaId(Json.encodeToString(MediaId.serializer(), mediaId))
      .setClippingConfiguration(ClippingConfiguration.UNSET)
      .build()
    every { player.currentMediaItem } returns unclippedShorterItem
    every { player.duration } returns 480_000L
    updater.onPlaybackStateChanged(Player.STATE_READY)

    assertEquals(expected = 600_000L, actual = chapterRepo.get(chapterId)?.duration)
  }

  private class InMemoryChapterRepo(initial: Chapter) : ChapterRepo {
    private val map = mutableMapOf(initial.id to initial)

    override suspend fun get(id: ChapterId): Chapter? = map[id]

    override suspend fun put(chapter: Chapter) {
      map[chapter.id] = chapter
    }

    override suspend fun delete(ids: List<ChapterId>) {
      ids.forEach { map.remove(it) }
    }
  }
}
