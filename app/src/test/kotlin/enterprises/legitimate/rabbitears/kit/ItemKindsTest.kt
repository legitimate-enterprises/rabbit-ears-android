package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ItemKindsTest {
    @Test
    fun aReplicaKindIsReadAsItsFavoriteKindAndAnotherAsNone() {
        for (kind in FavoriteKind.entries) assertEquals(kind, replicaKind(kind.value))
        assertNull(replicaKind("hologram"))
        assertNull(replicaKind(null))
    }

    @Test
    fun aKindIsQuotedForSql() {
        assertEquals("'episode'", FavoriteKind.episode.sql)
    }
}
