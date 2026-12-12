package de.clio.core.data.repo

import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.repo.internals.dao.ChapterDao
import de.clio.core.data.runForMaxSqlVariableNumber
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
public class ChapterRepoImpl(private val dao: ChapterDao) : ChapterRepo {

  private val mutex = Mutex()
  private val cache = mutableMapOf<ChapterId, Chapter?>()
  private val _updates = MutableStateFlow(0L)
  internal val updates: StateFlow<Long> = _updates

  override suspend fun get(id: ChapterId): Chapter? = mutex.withLock {
    // this does not use getOrPut because a `null` value should also be cached
    if (!cache.containsKey(id)) {
      cache[id] = dao.chapter(id)
    }
    cache[id]
  }

  internal suspend fun warmup(ids: List<ChapterId>): Unit = mutex.withLock {
    val missing = ids.filter { it !in cache }
    missing
      .runForMaxSqlVariableNumber {
        dao.chapters(it)
      }
      .forEach { cache[it.id] = it }
  }

  override suspend fun put(chapter: Chapter): Unit = mutex.withLock {
    dao.insert(chapter)
    cache[chapter.id] = chapter
    _updates.update { it + 1L }
  }

  override suspend fun delete(ids: List<ChapterId>): Unit = mutex.withLock {
    if (ids.isEmpty()) return@withLock
    ids.chunked(999).forEach { chunk ->
      dao.delete(chunk)
    }
    ids.forEach { cache.remove(it) }
    _updates.update { it + 1L }
  }
}
