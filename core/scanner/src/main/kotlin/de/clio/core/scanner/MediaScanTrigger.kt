package de.clio.core.scanner

import android.net.Uri
import de.clio.core.data.BookId
import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.folders.AudiobookFolders
import de.clio.core.data.folders.FolderType
import de.clio.core.data.repo.BookContentRepo
import de.clio.core.data.repo.BookRepository
import de.clio.core.data.repo.ChapterRepo
import de.clio.core.data.resolveChapterName
import de.clio.core.documentfile.CachedDocumentFile
import de.clio.core.documentfile.CachedDocumentFileFactory
import de.clio.core.logging.api.Logger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.time.measureTime

@SingleIn(AppScope::class)
@Inject
public class MediaScanTrigger
internal constructor(
  private val audiobookFolders: AudiobookFolders,
  private val scanner: MediaScanner,
  private val coverScanner: CoverScanner,
  private val bookRepo: BookRepository,
  private val documentFileFactory: CachedDocumentFileFactory,
  private val chapterRepo: ChapterRepo,
  private val contentRepo: BookContentRepo,
  private val mediaAnalyzer: MediaAnalyzer,
  private val bookParser: BookParser,
) {

  public val scannerActive: Flow<Boolean>
    field = MutableStateFlow(false)

  private val scope = CoroutineScope(
    SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable -> Logger.e(throwable, "Scan failed") },
  )
  private var scanningJob: Job? = null

  public suspend fun scanAndAwait(restartIfScanning: Boolean = false) {
    scan(restartIfScanning)
    scanningJob?.join()
  }

  public suspend fun importRemoteAudio(
    uri: Uri,
    displayName: String? = null,
    preferredTitle: String? = null,
  ): BookId? = withContext(Dispatchers.IO) {
    audiobookFolders.restoreToLibrary(setOf(uri))
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return@withContext null

    val baseFile = documentFileFactory.create(uri)
    val sourceFile = object : CachedDocumentFile by baseFile {
      override val name: String? = displayName?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
        ?: baseFile.name
        ?: uri.lastPathSegment
        ?: "Audio"
      override val isFile: Boolean = true
    }
    val analyzedMetadata = mediaAnalyzer.analyze(sourceFile) ?: return@withContext null
    val metadata = preferredTitle?.let { title ->
      analyzedMetadata.copy(album = title, title = title, fileName = title)
    } ?: analyzedMetadata
    val chapterId = ChapterId(uri)
    val chapter = Chapter(
      id = chapterId,
      name = resolveChapterName(
        title = metadata.title,
        album = metadata.album,
        fileName = metadata.fileName,
        author = metadata.artist,
      ),
      duration = metadata.duration,
      fileLastModified = Instant.now(),
      fileSize = sourceFile.length,
      markData = metadata.chapters,
    )
    chapterRepo.put(chapter)

    val content = bookParser.parseAndStore(listOf(chapter), sourceFile, metadata)
    if (!content.isActive) {
      contentRepo.put(content.copy(isActive = true))
    }
    content.id
  }

  public suspend fun removeFromLibrary(bookIds: Set<BookId>): Unit = withContext(Dispatchers.IO) {
    if (bookIds.isEmpty()) return@withContext
    val chapterIds = bookIds.flatMap { bookId ->
      contentRepo.get(bookId)?.chapters.orEmpty()
    }
    audiobookFolders.excludeFromLibrary(bookIds.map { it.toUri() }.toSet())
    contentRepo.setInactive(bookIds)
    if (chapterIds.isNotEmpty()) {
      chapterRepo.delete(chapterIds)
    }
  }

  public suspend fun renameBook(
    bookId: BookId,
    title: String,
  ): Unit = withContext(Dispatchers.IO) {
    val existing = contentRepo.get(bookId) ?: return@withContext
    contentRepo.put(existing.copy(name = title))
  }

  public fun scan(restartIfScanning: Boolean = false) {
    Logger.i("scanForFiles with restartIfScanning=$restartIfScanning")
    if (scanningJob?.isActive == true && !restartIfScanning) {
      return
    }
    val oldJob = scanningJob
    scanningJob = scope.launch {
      try {
        oldJob?.cancelAndJoin()
        scannerActive.value = true

        measureTime {
          val folders: Map<FolderType, List<CachedDocumentFile>> = audiobookFolders.all()
            .first()
            .mapValues { (_, documentFilesWithUri) ->
              documentFilesWithUri.map {
                documentFileFactory.create(it.documentFile.uri)
              }
            }
          val excludedBookIds = audiobookFolders.excludedFromLibrary().first().map(::BookId).toSet()
          scanner.scan(folders, excludedBookIds)
        }.also {
          Logger.i("scan took $it")
        }

        scannerActive.value = false

        val books = bookRepo.all()
        coverScanner.scan(books)
      } finally {
        scannerActive.value = false
      }
    }
  }
}
