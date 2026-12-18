package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Edition
import enterprises.legitimate.rabbitears.api.models.EditionCopy
import enterprises.legitimate.rabbitears.api.models.HdrFormat
import enterprises.legitimate.rabbitears.api.models.WatchState

/**
 * A title's editions as details offers them. A title with one edition, or whose editions are not
 * known, offers no choice and names none, so it plays and resumes as the server decides.
 */
object Editions {
    fun default(editions: List<Edition>): Edition? =
        editions.firstOrNull { it.isDefault } ?: editions.firstOrNull()

    /** The edition the saved position belongs to, else the default. */
    fun preselected(editions: List<Edition>, watch: WatchState?): Edition? =
        editions.firstOrNull { it.id == watch?.editionId } ?: default(editions)

    /** A position that names no edition belongs to the default one. */
    fun resumes(editions: List<Edition>, chosen: Edition?, watch: WatchState?): Boolean {
        if (watch == null || watch.positionMs <= 0) return false
        if (editions.size < 2 || chosen == null) return true
        return (watch.editionId ?: default(editions)?.id) == chosen.id
    }

    /** The runtime of the edition [requested], else the default, that a play of it shows. */
    fun runtimeMs(editions: List<Edition>, requested: String?): Long? =
        (editions.firstOrNull { it.id == requested } ?: default(editions))?.runtimeMs

    /** `Extended · 3h 48m · 4K, 1080p`. */
    fun label(edition: Edition): String =
        listOfNotNull(
                edition.name,
                edition.runtimeMs?.let(Format::minutes),
                edition.copies
                    .mapNotNull { it.quality }
                    .distinct()
                    .joinToString(", ")
                    .ifEmpty { null },
            )
            .joinToString(" · ")

    /** The editionId a play or an add sends. */
    fun requested(editions: List<Edition>, chosen: Edition?): String? =
        chosen?.id?.takeIf { editions.size > 1 }

    /** The file details describes: the chosen edition's first copy, else the item's first file. */
    fun described(editions: List<Edition>, chosen: Edition?): String? =
        chosen?.copies?.firstOrNull()?.mediaFileId?.takeIf { editions.size > 1 }

    fun titled(title: String, editionName: String?): String =
        editionName?.let { "$title · $it" } ?: title

    /** One of edition.Repo's editions of an item, with or without files. */
    internal class Cut(
        val id: ByteArray,
        val tag: String,
        val runtimeMs: Long?,
        val files: Long,
        val onDisk: Long,
        var name: String = "",
        var isDefault: Boolean = false,
    )

    /**
     * Every edition of an item in id order, each runtime falling back to its largest file's, named
     * and the default picked as edition.all does: an untagged cut is "Standard", or "N-minute cut"
     * while the title has several with files; the default is the first untagged one with a file on
     * disk, else the first with one, else the same among those with files.
     */
    internal fun cuts(item: ByteArray, db: SQLiteConnection): List<Cut> {
        val cuts =
            db.rows(
                "SELECT e.id, COALESCE(e.tag, '') AS tag, " +
                    "COALESCE(e.runtime_ms, (SELECT f.duration_ms FROM edition_file ef " +
                    "JOIN media_file f ON f.id = ef.media_file_id WHERE ef.edition_id = e.id " +
                    "ORDER BY f.size_bytes DESC, f.id LIMIT 1)) AS runtime_ms, " +
                    "(SELECT COUNT(*) FROM edition_file ef WHERE ef.edition_id = e.id) AS files, " +
                    "(SELECT COUNT(*) FROM edition_file ef JOIN media_file f ON f.id = ef.media_file_id " +
                    "WHERE ef.edition_id = e.id AND f.missing_at IS NULL) AS on_disk " +
                    "FROM edition e WHERE e.item_id = ? ORDER BY e.id",
                item,
            ) {
                Cut(
                    it.getBlob(0),
                    it.getText(1),
                    if (it.isNull(2)) null else it.getLong(2),
                    it.getLong(3),
                    it.getLong(4),
                )
            }
        val untagged = cuts.count { it.tag.isEmpty() && it.files > 0 }
        var chosen: Int? = null
        for (needOnDisk in listOf(true, false)) {
            if (chosen != null) break
            for ((index, cut) in cuts.withIndex()) {
                if (
                    cut.files > 0 &&
                        (!needOnDisk || cut.onDisk > 0) &&
                        (chosen?.let { cuts[it].tag.isNotEmpty() && cut.tag.isEmpty() } ?: true)
                )
                    chosen = index
            }
        }
        for ((index, cut) in cuts.withIndex()) {
            cut.isDefault = index == chosen
            cut.name = cut.tag.ifEmpty { "Standard" }
            if (cut.tag.isEmpty() && untagged > 1 && cut.runtimeMs != null)
                cut.name = "${(cut.runtimeMs + 30_000) / 60_000}-minute cut"
        }
        return cuts
    }

    /**
     * The name a row shows for one of the item's editions, as the server's editionName: null while
     * the item has fewer than two editions with files.
     */
    internal fun name(edition: ByteArray, item: ByteArray, db: SQLiteConnection): String? {
        val cuts = cuts(item, db)
        if (cuts.count { it.files > 0 } <= 1) return null
        return cuts.firstOrNull { it.id.contentEquals(edition) }?.name
    }

    /**
     * The item's editions that have files, default first then by name, each with its copies, the
     * tallest picture first.
     */
    internal fun of(item: ByteArray, db: SQLiteConnection): List<Edition> =
        cuts(item, db)
            .filter { it.files > 0 }
            .sortedWith(compareBy<Cut> { !it.isDefault }.thenBy { it.name.lowercase() })
            .map {
                Edition(Uid.text(it.id), it.name, it.isDefault, copies(it.id, db), it.runtimeMs)
            }

    private fun copies(edition: ByteArray, db: SQLiteConnection): List<EditionCopy> =
        db.rows(
            "SELECT f.id, t.width, t.height, t.hdr_format, f.missing_at IS NOT NULL AS missing " +
                "FROM edition_file ef JOIN media_file f ON f.id = ef.media_file_id " +
                "LEFT JOIN track t ON t.id = (SELECT v.id FROM track v " +
                "WHERE v.media_file_id = f.id AND v.kind = 'video' ORDER BY v.stream_index LIMIT 1) " +
                "WHERE ef.edition_id = ? " +
                "ORDER BY COALESCE(t.height, 0) DESC, COALESCE(t.width, 0) DESC, f.size_bytes DESC, f.id",
            edition,
        ) {
            val width = if (it.isNull(1)) null else it.getLong(1).toInt()
            val height = if (it.isNull(2)) null else it.getLong(2).toInt()
            val hdr = if (it.isNull(3)) null else it.getText(3)
            EditionCopy(
                Uid.text(it.getBlob(0)),
                quality(width ?: 0, height ?: 0),
                width,
                height,
                HdrFormat.entries.firstOrNull { f -> f.value == hdr },
                if (it.getLong(4) == 1L) true else null,
            )
        }

    /** edition.Copy.Quality: null for a file without video. */
    internal fun quality(width: Int, height: Int): String? =
        when {
            width >= 3200 || height >= 2000 -> "4K"
            width >= 1600 || height >= 1000 -> "1080p"
            width >= 1200 || height >= 700 -> "720p"
            width > 0 || height > 0 -> "SD"
            else -> null
        }
}
