package io.silex.appstream.pool

import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.ComponentType
import io.silex.appstream.model.MetadataScope

enum class CategoryMatchMode {
    ANY,
    ALL,
}

enum class SortOrder {
    RELEVANCE,
    NAME_ASC,
    NAME_DESC,
    ID_ASC,
}

/**
 * Strongly-typed query specification for searching and filtering an [AppStreamPool].
 */
data class AppStreamQuery(
    val text: String? = null,
    val categories: Set<String> = emptySet(),
    val categoryMatchMode: CategoryMatchMode = CategoryMatchMode.ANY,
    val types: Set<ComponentType> = emptySet(),
    val origins: Set<String> = emptySet(),
    val scopes: Set<MetadataScope> = emptySet(),
    val bundleTypes: Set<BundleType> = emptySet(),
    val packageName: String? = null,
    val providesMediaType: String? = null,
    val providesBinary: String? = null,
    val extendsId: String? = null,
    val licenseContains: String? = null,
    val locale: LocalePreference = LocalePreference.DEFAULT,
    val sortBy: SortOrder = SortOrder.RELEVANCE,
    val offset: Int = 0,
    val limit: Int = Int.MAX_VALUE,
)

data class ScoredItem<T>(
    val item: T,
    val score: Int,
)

data class QueryResult<T>(
    val items: List<ScoredItem<T>>,
    val totalMatches: Int,
    val offset: Int,
    val limit: Int,
) {
    val values: List<T> get() = items.map { it.item }
}
