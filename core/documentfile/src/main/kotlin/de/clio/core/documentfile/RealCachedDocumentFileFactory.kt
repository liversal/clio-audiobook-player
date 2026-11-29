package de.clio.core.documentfile

import android.content.Context
import android.net.Uri
import androidx.core.net.toFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding

@ContributesBinding(AppScope::class)
class RealCachedDocumentFileFactory(private val context: Context) : CachedDocumentFileFactory {
  override fun create(uri: Uri): CachedDocumentFile {
    if (uri.scheme == "file") {
      return FileBasedDocumentFile(uri.toFile())
    }
    return RealCachedDocumentFile(context = context, uri = uri, preFilledContent = null)
  }
}
