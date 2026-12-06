package de.clio.core.data.repo

import de.clio.core.data.BookContent
import de.clio.core.data.BookId
import kotlinx.coroutines.flow.Flow

public interface BookContentRepo {
  public fun flow(): Flow<List<BookContent>>

  public suspend fun all(): List<BookContent>
  public fun flow(id: BookId): Flow<BookContent?>

  public suspend fun get(id: BookId): BookContent?

  public suspend fun setAllInactiveExcept(
    ids: List<BookId>,
    excludedIds: Set<BookId> = emptySet(),
  )

  public suspend fun setInactive(ids: Set<BookId>)

  public suspend fun put(content: BookContent)
}

public suspend inline fun BookContentRepo.getOrPut(
  id: BookId,
  defaultValue: () -> BookContent,
): BookContent {
  return get(id) ?: defaultValue().also { put(it) }
}
