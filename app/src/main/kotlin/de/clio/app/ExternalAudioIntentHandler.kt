package de.clio.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.datastore.core.DataStore
import de.clio.core.data.BookId
import de.clio.core.data.folders.AudiobookFolders
import de.clio.core.data.folders.FolderType
import de.clio.core.data.repo.BookRepository
import de.clio.core.data.store.CurrentBookStore
import de.clio.core.playback.PlayerController
import de.clio.core.scanner.MediaScanTrigger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

@SingleIn(AppScope::class)
@Inject
class ExternalAudioIntentHandler(
  private val context: Context,
  private val audiobookFolders: AudiobookFolders,
  private val mediaScanTrigger: MediaScanTrigger,
  private val bookRepository: BookRepository,
  @CurrentBookStore
  private val currentBookStore: DataStore<BookId?>,
  private val playerController: PlayerController,
) {

  suspend fun importFrom(intent: Intent): BookId? = withContext(Dispatchers.IO) {
    if (intent.action != Intent.ACTION_VIEW) return@withContext null

    val sourceUri = intent.data ?: intent.clipData?.getItemAt(0)?.uri ?: return@withContext null
    val displayName = displayName(sourceUri) ?: sourceUri.lastPathSegment?.substringAfterLast('/')
    val preferredTitle = intent.getStringExtra(EXTRA_TITLE)
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
      ?.normalizeAudioTitle()

    if (sourceUri.scheme?.lowercase() == "http" || sourceUri.scheme?.lowercase() == "https") {
      val remoteDisplayName = preferredTitle?.let { it.withAudioExtension(displayName) } ?: displayName
      val bookId = mediaScanTrigger.importRemoteAudio(sourceUri, remoteDisplayName, preferredTitle)
        ?: throw IOException("Clio could not read audio from $sourceUri")

      currentBookStore.updateData { bookId }
      if (!playerController.playAndAwait()) {
        throw IOException("Clio could not start playback for $sourceUri")
      }
      return@withContext bookId
    }

    val nameExtension = displayName
      ?.substringAfterLast('.', missingDelimiterValue = "")
      ?.lowercase()
      .orEmpty()
    val providerMimeType = runCatching { context.contentResolver.getType(sourceUri) }.getOrNull()
    val mimeType = providerMimeType?.takeIf { it.startsWith("audio/") }
      ?: intent.type?.takeIf { it.startsWith("audio/") }
      ?: providerMimeType

    if (mimeType?.startsWith("audio/") != true && nameExtension !in supportedAudioExtensions) {
      return@withContext null
    }

    val mimeExtension = mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
    val extension = nameExtension.takeIf { it in supportedAudioExtensions }
      ?: mimeExtension
        ?.lowercase()
        ?.takeIf { it in supportedAudioExtensions }
      ?: return@withContext null

    val importedFile = copyIntoPrivateStorage(sourceUri, displayName, extension, preferredTitle)
    val importedUri = importedFile.toUri()
    val bookId = BookId(importedUri)

    try {
      audiobookFolders.add(importedUri, FolderType.SingleFile)
      audiobookFolders.all().first { folders ->
        folders[FolderType.SingleFile].orEmpty().any { it.uri == importedUri }
      }
      mediaScanTrigger.scanAndAwait(restartIfScanning = true)

      if (bookRepository.get(bookId) == null) {
        throw IOException("Clio could not index the selected audio file: $sourceUri")
      }
      if (preferredTitle != null) {
        mediaScanTrigger.renameBook(bookId, preferredTitle)
      }

      currentBookStore.updateData { bookId }
      if (!playerController.playAndAwait()) {
        throw IOException("Clio could not start playback for $sourceUri")
      }
      bookId
    } catch (exception: Exception) {
      audiobookFolders.remove(importedUri, FolderType.SingleFile)
      throw exception
    }
  }

  private fun displayName(uri: Uri): String? {
    return runCatching {
      context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
      )?.use { cursor ->
        if (cursor.moveToFirst()) {
          cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        } else {
          null
        }
      }
    }.getOrNull()
      ?.substringAfterLast('/')
      ?.replace('\\', '_')
  }

  private fun copyIntoPrivateStorage(
    sourceUri: Uri,
    displayName: String?,
    extension: String,
    preferredTitle: String?,
  ): File {
    val directory = File(context.filesDir, "external-audio")
    if (!directory.exists() && !directory.mkdirs()) {
      throw IOException("Could not create Clio's internal audio folder")
    }

    val sourceHash = sourceUri.toString().toSha256()
    val rawName = preferredTitle ?: displayName?.substringAfterLast('/')
    val nameWithoutExtension = if (preferredTitle != null) {
      rawName?.removeSuffixIgnoreCase(".$extension")
    } else {
      rawName?.let { name ->
        if (name.contains('.')) name.substringBeforeLast('.') else name
      }
    }
    val sourceName = nameWithoutExtension
      ?.normalizeAudioTitle()
      ?.take(120)
      ?.ifBlank { "Audio" }
      ?: "Audio"
    val bookDirectory = File(directory, sourceHash)
    if (!bookDirectory.exists() && !bookDirectory.mkdirs()) {
      throw IOException("Could not create the imported audio folder")
    }
    val destination = File(bookDirectory, "$sourceName.$extension")
    val temporary = File(bookDirectory, "$sourceName.importing")
    try {
      val input = context.contentResolver.openInputStream(sourceUri)
        ?: throw IOException("The selected audio file could not be opened")
      input.use { source ->
        temporary.outputStream().buffered().use { target ->
          source.copyTo(target)
        }
      }
      if (temporary.length() == 0L) {
        throw IOException("The selected audio file is empty")
      }
      if (destination.exists() && !destination.delete()) {
        throw IOException("Could not replace the previously imported audio file")
      }
      if (!temporary.renameTo(destination)) {
        throw IOException("Could not save the imported audio file")
      }
      return destination
    } catch (exception: Exception) {
      temporary.delete()
      throw exception
    }
  }

  private fun String.normalizeAudioTitle(): String {
    return replace(Regex("[\\/:*?\"<>|]"), "_")
      .trim()
      .take(120)
      .ifBlank { "Audio" }
  }

  private fun String.withAudioExtension(sourceName: String?): String {
    val extension = sourceName
      ?.substringAfterLast('.', missingDelimiterValue = "")
      ?.lowercase()
      ?.takeIf { it in supportedAudioExtensions }
      ?: return "$this."

    val title = removeSuffixIgnoreCase(".$extension")
    return "$title.$extension"
  }

  private fun String.removeSuffixIgnoreCase(suffix: String): String {
    return if (endsWith(suffix, ignoreCase = true)) {
      dropLast(suffix.length)
    } else {
      this
    }
  }

  private fun String.toSha256(): String {
    return MessageDigest.getInstance("SHA-256")
      .digest(toByteArray(Charsets.UTF_8))
      .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
  }

  private companion object {
    const val EXTRA_TITLE = "title"

    val supportedAudioExtensions = setOf(
      "3gp",
      "aac",
      "awb",
      "flac",
      "imy",
      "m4a",
      "m4b",
      "mid",
      "mka",
      "mkv",
      "mp3",
      "mp3package",
      "mp4",
      "mpga",
      "mxmf",
      "oga",
      "ogg",
      "ogx",
      "opus",
      "ota",
      "rtttl",
      "rtx",
      "wav",
      "webm",
      "xmf",
    )
  }
}
