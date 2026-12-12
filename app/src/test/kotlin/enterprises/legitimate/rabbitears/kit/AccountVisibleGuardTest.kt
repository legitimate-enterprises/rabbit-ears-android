package enterprises.legitimate.rabbitears.kit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app reads people only through the views [Replica] lays over the rows sync writes, which show
 * the active profile no one account_visible does not. Only [Replica], which writes for sync, may
 * name the rows behind them: a private table, or the server's own view in `main`.
 */
class AccountVisibleGuardTest {
    private val sources = File(Spec.root, "app/src/main/kotlin")

    private val writer = "Replica.kt"

    @Test
    fun onlyTheSyncWriterNamesTheRowsBehindThePeopleViews() {
        val files = sources.walk().filter { it.extension == "kt" }.toList()
        assertTrue("no sources under $sources", files.any { it.name == writer })
        val shown = Replica.PEOPLE.keys.joinToString("|")
        val behind =
            Regex("\\bprivate_\\w|\\bmain\\s*\\.\\s*\"?(?:$shown)\\b", RegexOption.IGNORE_CASE)
        val naming =
            files
                .filter { it.name != writer }
                .flatMap { file ->
                    file
                        .readLines()
                        .withIndex()
                        .filter { behind.containsMatchIn(it.value) }
                        .map { "${file.name}:${it.index + 1}: ${it.value.trim()}" }
                }
        assertEquals(
            "rows behind the people views named outside $writer",
            emptyList<String>(),
            naming,
        )
    }
}
