package enterprises.legitimate.rabbitears.kit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every query in the app's sources that reads a person other than the active profile, or a
 * household of theirs, goes through account_visible, so no screen shows someone the server did not
 * make visible to that profile. A query is a run of string literals joined by `+`; a template
 * splits it, which only makes the check stricter.
 */
class AccountVisibleGuardTest {
    private val sources = File(Spec.root, "app/src/main/kotlin")

    private val people =
        Regex(
            "\\b(?:FROM|JOIN|,)\\s+(account|account_card|friend_card|friendship|" +
                "friend_request_in|profile_offer_in|household|household_member|membership)\\b",
            RegexOption.IGNORE_CASE,
        )

    /**
     * Each exempt fragment, as it reads in the source once joined, with why it may skip the join.
     */
    private val exempt =
        mapOf(
            "SELECT EXISTS (SELECT 1 FROM account a, replica_meta m " +
                "WHERE a.id = ? AND a.household_id = m.household_id)" to
                "the active profile's own row",
            "(SELECT kind FROM account WHERE id = ?1)" to "the active profile's own row",
            "SELECT kind FROM account WHERE id = ?" to "the active profile's own row",
            "(SELECT household_id FROM account WHERE id = ?2)" to "the active profile's own row",
            "SELECT has_pin FROM account WHERE id = ?" to
                "Who's watching, before a profile is active: the device's own household profile",
            "SELECT color, hide_kids_content, no_autoplay, skip_forward_seconds, " +
                "skip_back_seconds FROM account WHERE id = ?" to
                "Who's watching, before a profile is active: the device's own household profiles",
        )

    private fun queries(file: File): List<String> {
        val text = file.readText().replace(Regex("\"\"\"[\\s\\S]*?\"\"\""), "")
        val literal = "\"(?:[^\"\\\\\\n]|\\\\.)*\""
        return Regex("$literal(?:\\s*\\+\\s*$literal)*")
            .findAll(text)
            .map { run ->
                Regex(literal).findAll(run.value).joinToString("") { it.value.drop(1).dropLast(1) }
            }
            .toList()
    }

    @Test
    fun everyReadOfAnotherPersonJoinsAccountVisible() {
        val files = sources.walk().filter { it.extension == "kt" }.toList()
        assertTrue("no sources under $sources", files.isNotEmpty())
        val used = mutableSetOf<String>()
        val bypassing = files.flatMap { file ->
            queries(file)
                .filter { Regex("\\bSELECT\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .filter { query ->
                    val rest =
                        exempt.keys.fold(query) { q, fragment ->
                            val whole = Regex(Regex.escape(fragment) + "(?!\\w)")
                            if (whole.containsMatchIn(q)) used += fragment
                            q.replace(whole, "")
                        }
                    people.containsMatchIn(rest) && "account_visible" !in rest
                }
                .map { "${file.name}: $it" }
        }
        assertEquals("reads of people that bypass account_visible", emptyList<String>(), bypassing)
        assertEquals("exemptions no query uses", emptySet<String>(), exempt.keys - used)
    }
}
