package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FractionalIndexTest {
    private fun key(lower: String?, upper: String?) = FractionalIndex.key(lower, upper)

    /** Vectors from rocicorp/fractional-indexing src/test.js; the server's Go port agrees. */
    @Test
    fun exactKeys() {
        val vectors =
            listOf(
                (null to null) to "a0",
                (null to "a0") to "Zz",
                (null to "Zz") to "Zy",
                ("a0" to null) to "a1",
                ("a1" to null) to "a2",
                ("a0" to "a1") to "a0V",
                ("a1" to "a2") to "a1V",
                ("a0V" to "a1") to "a0l",
                ("Zz" to "a0") to "ZzV",
                ("Zz" to "a1") to "a0",
                (null to "Y00") to "Xzzz",
                ("bzz" to null) to "c000",
                ("a0" to "a0V") to "a0G",
                ("a0" to "a0G") to "a08",
                ("b125" to "b129") to "b127",
                ("a0" to "a1V") to "a1",
                ("Zz" to "a01") to "a0",
                (null to "a0V") to "a0",
                (null to "b999") to "b99",
                (null to "A000000000000000000000000001") to "A000000000000000000000000000V",
                ("zzzzzzzzzzzzzzzzzzzzzzzzzzy" to null) to "zzzzzzzzzzzzzzzzzzzzzzzzzzz",
                ("zzzzzzzzzzzzzzzzzzzzzzzzzzz" to null) to "zzzzzzzzzzzzzzzzzzzzzzzzzzzV",
                ("a1" to "a0") to "a0V",
            )
        for ((bounds, expected) in vectors) {
            val (lower, upper) = bounds
            assertEquals("$lower, $upper", expected, key(lower, upper))
        }
    }

    @Test
    fun invalidInput() {
        val cases =
            listOf(
                (null to "A00000000000000000000000000") to
                    FractionalIndexError.InvalidKey("A00000000000000000000000000"),
                ("a00" to null) to FractionalIndexError.InvalidKey("a00"),
                ("a00" to "a1") to FractionalIndexError.InvalidKey("a00"),
                ("0" to "1") to FractionalIndexError.InvalidHead("0"),
                ("a0" to "a0") to FractionalIndexError.OutOfOrder("", ""),
                ("a0é" to null) to FractionalIndexError.InvalidKey("a0é"),
            )
        for ((bounds, expected) in cases) {
            val (lower, upper) = bounds
            assertEquals("$lower, $upper", expected, thrown { key(lower, upper) })
        }
    }

    @Test
    fun keysBetween() {
        assertEquals(listOf("a0", "a1", "a2", "a3", "a4"), FractionalIndex.keys(null, null, 5))
        assertEquals(listOf("a1", "a2", "a3"), FractionalIndex.keys("a0", null, 3))
        assertEquals(listOf("Zz", "a0"), FractionalIndex.keys(null, "a1", 2))
        assertEquals(listOf("a0G", "a0V", "a0l"), FractionalIndex.keys("a0", "a1", 3))
        assertEquals(emptyList<String>(), FractionalIndex.keys("a0", "a1", 0))
    }

    /** Outputs of the server's Go port for the same inputs. */
    @Test
    fun keysMatchServer() {
        assertEquals("azV", key("az", "b00"))
        assertEquals(listOf("a08", "a0G", "a0V", "a0d", "a0l"), FractionalIndex.keys("a0", "a1", 5))
        assertEquals(listOf("a0", "a1", "a2", "a3", "a4"), FractionalIndex.keys(null, null, 5))
        assertEquals(listOf("a2", "a1", "a0V"), FractionalIndex.keys("a5", "a0", 3))
    }

    @Test
    fun negativeCountThrows() {
        for ((lower, upper) in listOf(null to null, "a0" to null, null to "a1", "a0" to "a5")) {
            assertEquals(
                FractionalIndexError.NegativeCount(-1),
                thrown { FractionalIndex.keys(lower, upper, -1) },
            )
        }
    }

    /** Order is judged on UTF-8 bytes, as SQLite's BINARY collation does. */
    private fun assertBetween(result: String, lower: String?, upper: String?) {
        if (lower != null) assertTrue("$lower < $result", bytes(lower) < bytes(result))
        if (upper != null) assertTrue("$result < $upper", bytes(result) < bytes(upper))
    }

    @Test
    fun repeatedInsertAtFront() {
        var first = key(null, null)
        repeat(200) {
            val result = key(null, first)
            assertBetween(result, null, first)
            first = result
        }
    }

    @Test
    fun repeatedInsertAtBack() {
        var last = key(null, null)
        repeat(200) {
            val result = key(last, null)
            assertBetween(result, last, null)
            last = result
        }
    }

    @Test
    fun repeatedInsertBetweenAdjacentKeys() {
        var upper = "a1"
        repeat(200) {
            val result = key("a0", upper)
            assertBetween(result, "a0", upper)
            upper = result
        }
        var low = "a0"
        repeat(200) {
            val result = key(low, "a1")
            assertBetween(result, low, "a1")
            low = result
        }
    }

    @Test
    fun randomInsertsStaySorted() {
        var seed = 1L
        val list = mutableListOf<String>()
        repeat(1000) {
            seed = (seed * 1_103_515_245 + 12345) and 0x7fff_ffff
            val pos = (seed % (list.size + 1)).toInt()
            val lower = if (pos > 0) list[pos - 1] else null
            val upper = if (pos < list.size) list[pos] else null
            val result = key(lower, upper)
            assertBetween(result, lower, upper)
            list.add(pos, result)
        }
        assertEquals(list.sortedWith { a, b -> bytes(a).compareTo(bytes(b)) }, list)
    }

    private fun bytes(text: String) = text.toByteArray().map { it.toInt() and 0xff }

    private operator fun List<Int>.compareTo(other: List<Int>): Int {
        for (i in 0 until minOf(size, other.size)) if (this[i] != other[i])
            return this[i] - other[i]
        return size - other.size
    }

    private fun thrown(body: () -> Unit): FractionalIndexError? {
        try {
            body()
        } catch (e: FractionalIndexError) {
            return e
        }
        fail("nothing was thrown")
        return null
    }
}
