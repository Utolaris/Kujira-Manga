package com.par9uet.jm.favorites.data

import com.par9uet.jm.favorites.model.FavoritesQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.par9uet.jm.data.models.TagFilterLogic

/** Count and page share the same membership scope, bound arguments and grouping. */
internal fun FavoritesQuery.toSql(countOnly: Boolean): SupportSQLiteQuery {
    val clauses = mutableListOf("c.accountId = ?")
    val args = mutableListOf<Any>(accountId)
    clauses += "m.folderId = ?"
    args += folderId

    val query = filter.searchText.trim().lowercase()
    if (query.isNotBlank()) {
        clauses += "(LOWER(c.title) LIKE ? OR EXISTS (SELECT 1 FROM favorite_metadata_terms s WHERE s.accountId = c.accountId AND s.albumId = c.albumId AND s.normalizedValue LIKE ?))"
        val pattern = "%$query%"
        args += pattern
        args += pattern
    }

    blockedTagList.normalizedTerms().forEach { tag ->
        clauses += "NOT EXISTS (SELECT 1 FROM favorite_metadata_terms b WHERE b.accountId = c.accountId AND b.albumId = c.albumId AND b.termType = ? AND b.normalizedValue = ?)"
        args += FAVORITE_TERM_TAG
        args += tag
    }

    val normalizedTags = filter.selectedTags.normalizedTerms()
    when (filter.tagLogic) {
        TagFilterLogic.AND -> normalizedTags.forEach { tag ->
            clauses += termExistsClause("t", FAVORITE_TERM_TAG)
            args += tag
        }
        TagFilterLogic.OR -> if (normalizedTags.isNotEmpty()) {
            clauses += normalizedTags.joinToString(" OR ", prefix = "(") { _ -> termExistsClause("t", FAVORITE_TERM_TAG) } + ")"
            normalizedTags.forEach { args += it }
        }
        TagFilterLogic.NOT -> normalizedTags.forEach { tag ->
            clauses += "NOT ${termExistsClause("t", FAVORITE_TERM_TAG)}"
            args += tag
        }
    }

    val normalizedAuthors = filter.selectedAuthors.normalizedTerms()
    if (normalizedAuthors.isNotEmpty()) {
        clauses += normalizedAuthors.joinToString(" OR ", prefix = "(") { _ -> termExistsClause("a", FAVORITE_TERM_AUTHOR) } + ")"
        normalizedAuthors.forEach { args += it }
    }

    // Scope-aware ordering: each folder list follows its own synchronized membership order.
    // GROUP BY 消除 JOIN 膨胀：同一 album 理论上 folderId 唯一，但同步/迁移异常时
    // 不该把重复行交给 LazyGrid 的 key（会直接 IllegalArgumentException）。
    val orderBy = "MIN(m.remoteOrder) ASC"
    val selection = if (countOnly) "c.albumId" else "c.*"
    val sql = "SELECT $selection FROM favorite_comics c " +
            "JOIN favorite_folder_memberships m ON m.accountId = c.accountId AND m.albumId = c.albumId " +
            "WHERE ${clauses.joinToString(" AND ")} " +
            "GROUP BY c.accountId, c.albumId"
    return SimpleSQLiteQuery(
        if (countOnly) "SELECT COUNT(*) FROM ($sql)" else "$sql ORDER BY $orderBy, c.albumId ASC",
        args.toTypedArray(),
    )
}

private fun Collection<String>.normalizedTerms(): List<String> =
    map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()

private fun termExistsClause(alias: String, type: String): String =
    "EXISTS (SELECT 1 FROM favorite_metadata_terms $alias WHERE $alias.accountId = c.accountId AND $alias.albumId = c.albumId AND $alias.termType = '$type' AND $alias.normalizedValue = ?)"
