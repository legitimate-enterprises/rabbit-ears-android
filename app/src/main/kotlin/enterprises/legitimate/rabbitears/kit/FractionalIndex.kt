package enterprises.legitimate.rabbitears.kit

sealed class FractionalIndexError(message: String) : Exception(message) {
    data class InvalidKey(val key: String) : FractionalIndexError("Invalid key $key.")

    data class InvalidHead(val head: String) : FractionalIndexError("Invalid head $head.")

    data class OutOfOrder(val lower: String, val upper: String) :
        FractionalIndexError("$lower is not before $upper.")

    data object TrailingZero : FractionalIndexError("A key ends in the zero digit.")

    data object Exhausted : FractionalIndexError("No key is left.")

    data class NegativeCount(val count: Int) : FractionalIndexError("Count $count.")
}

/**
 * Port of rocicorp/fractional-indexing `generateKeyBetween` (commit 648d2e6) with its default
 * alphabets. The server's Go port (roci.dev/fracdex) must return identical keys for identical
 * inputs. Keys are compared as text, which for the ASCII a valid key holds is their byte order.
 */
object FractionalIndex {
    /** Ascending byte order, so keys compare correctly under SQLite's BINARY collation. */
    private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    /** Integer-part heads: A-Z give lengths 27...2, a-z give lengths 2...27. */
    private const val HEADS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    private const val ZERO = '0'

    private val SMALLEST_INTEGER = HEADS[0] + ZERO.toString().repeat(HEADS.length / 2)

    fun key(lower: String?, upper: String?): String {
        lower?.let(::validate)
        upper?.let(::validate)
        // Upstream accepts either order and swaps.
        if (lower != null && upper != null && lower > upper) return between(upper, lower)
        return between(lower, upper)
    }

    fun keys(lower: String?, upper: String?, count: Int): List<String> {
        if (count < 0) throw FractionalIndexError.NegativeCount(count)
        if (count == 0) return emptyList()
        if (count == 1) return listOf(key(lower, upper))
        if (upper == null) {
            var mid = key(lower, upper)
            val result = mutableListOf(mid)
            repeat(count - 1) {
                mid = key(mid, upper)
                result += mid
            }
            return result
        }
        if (lower == null) {
            var mid = key(lower, upper)
            val result = mutableListOf(mid)
            repeat(count - 1) {
                mid = key(lower, mid)
                result += mid
            }
            return result.reversed()
        }
        val half = count / 2
        val pivot = key(lower, upper)
        return keys(lower, pivot, half) + pivot + keys(pivot, upper, count - half - 1)
    }

    private fun between(lower: String?, upper: String?): String {
        if (lower == null) {
            if (upper == null) return "${HEADS[26]}${DIGITS[0]}"
            val ib = integerPart(upper)
            val fb = upper.substring(ib.length)
            if (ib == SMALLEST_INTEGER) return ib + midpoint("", fb)
            if (ib < upper) return ib
            return decrement(ib) ?: throw FractionalIndexError.Exhausted
        }
        if (upper == null) {
            val ia = integerPart(lower)
            increment(ia)?.let {
                return it
            }
            return ia + midpoint(lower.substring(ia.length), null)
        }
        val ia = integerPart(lower)
        val fa = lower.substring(ia.length)
        val ib = integerPart(upper)
        val fb = upper.substring(ib.length)
        if (ia == ib) return ia + midpoint(fa, fb)
        val index = increment(ia) ?: throw FractionalIndexError.Exhausted
        if (index < upper) return index
        return ia + midpoint(fa, null)
    }

    /** [lower] may be empty and [upper] is null or non-empty; neither may end in the zero digit. */
    private fun midpoint(lower: String, upper: String?): String {
        if (upper != null && lower >= upper) throw FractionalIndexError.OutOfOrder(lower, upper)
        if (lower.lastOrNull() == ZERO || upper?.lastOrNull() == ZERO)
            throw FractionalIndexError.TrailingZero
        if (upper != null) {
            var common = 0
            while (
                common < upper.length && (lower.getOrNull(common) ?: ZERO) == upper[common]
            ) common++
            if (common > 0)
                return upper.substring(0, common) +
                    midpoint(lower.drop(common), upper.substring(common))
        }
        val digitA = lower.firstOrNull()?.let(::digitValue) ?: 0
        val digitB = upper?.let { digitValue(it[0]) } ?: DIGITS.length
        // Matches JS Math.round for the non-negative half-integers that arise here.
        if (digitB - digitA > 1) return DIGITS[(digitA + digitB + 1) / 2].toString()
        if (upper != null && upper.length > 1) return upper.substring(0, 1)
        return DIGITS[digitA] + midpoint(lower.drop(1), null)
    }

    private fun digitValue(c: Char) = DIGITS.indexOf(c).coerceAtLeast(0)

    private fun integerLength(head: Char): Int {
        val index = HEADS.indexOf(head)
        if (index < 0) throw FractionalIndexError.InvalidHead(head.toString())
        val half = HEADS.length / 2
        return if (index < half) half - index + 1 else index - half + 2
    }

    private fun integerPart(key: String): String {
        val length = integerLength(key[0])
        if (length > key.length) throw FractionalIndexError.InvalidKey(key)
        return key.substring(0, length)
    }

    /** The fractional part is checked as well so a stray byte cannot silently read as zero. */
    private fun validate(key: String) {
        val invalid = FractionalIndexError.InvalidKey(key)
        if (key.isEmpty() || key == SMALLEST_INTEGER) throw invalid
        val integer = integerPart(key)
        if (key.drop(1).any { it !in DIGITS }) throw invalid
        if (key.length > integer.length && key.last() == ZERO) throw invalid
    }

    /** Null when [integer] is the largest integer. */
    private fun increment(integer: String) = step(integer, 1, DIGITS[0], DIGITS.length)

    /** Null when [integer] is the smallest integer. */
    private fun decrement(integer: String) = step(integer, -1, DIGITS.last(), -1)

    private fun step(integer: String, delta: Int, carry: Char, limit: Int): String? {
        val head = integer[0]
        var trailing = ""
        for (index in integer.length - 1 downTo 1) {
            val value = digitValue(integer[index]) + delta
            if (value == limit) trailing = carry + trailing
            else return head + integer.substring(1, index) + DIGITS[value] + trailing
        }
        val next = HEADS.indexOf(head) + delta
        if (next !in HEADS.indices) return null
        val newHead = HEADS[next]
        val lengthDelta = integerLength(newHead) - integerLength(head)
        if (lengthDelta > 0) return newHead + trailing + carry
        if (lengthDelta < 0) return newHead + trailing.drop(1)
        return newHead + trailing
    }
}
