package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FavoriteKind

/** An item.kind literal for SQL. */
internal val FavoriteKind.sql
    get() = "'$value'"

/**
 * The kind of an item.kind the replica holds: the nine values of FavoriteKind that name an item.
 */
internal fun replicaKind(raw: String?): FavoriteKind? =
    FavoriteKind.entries.firstOrNull { it.value == raw }
