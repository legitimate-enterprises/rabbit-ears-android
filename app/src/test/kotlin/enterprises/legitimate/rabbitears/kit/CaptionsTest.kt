package enterprises.legitimate.rabbitears.kit

import android.view.accessibility.CaptioningManager.CaptionStyle.EDGE_TYPE_DROP_SHADOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptionsTest {
    private class FakeSource : CaptionSource<String> {
        override var fontScale = 1f
        override var hasForegroundColor = false
        override var foregroundColor = 0
        override var hasBackgroundColor = false
        override var backgroundColor = 0
        override var hasWindowColor = false
        override var windowColor = 0
        override var hasEdgeType = false
        override var edgeType = 0
        override var hasEdgeColor = false
        override var edgeColor = 0
        override var typeface: String? = null
        var onChange: (() -> Unit)? = null

        override fun listen(onChange: () -> Unit): () -> Unit {
            this.onChange = onChange
            return { this.onChange = null }
        }
    }

    /** Every value set, but no `has` flag: the device holds values the person never chose. */
    private val unset =
        FakeSource().apply {
            foregroundColor = 0xFF00FF00.toInt()
            backgroundColor = 0xFF0000FF.toInt()
            windowColor = 0xFFFF0000.toInt()
            edgeType = EDGE_TYPE_DROP_SHADOW
            edgeColor = 0xFF123456.toInt()
        }

    @Test
    fun noFlagSetKeepsEveryDefault() {
        assertEquals(CaptionStyle<String>(), CaptionStyle.of(unset))
    }

    private fun set(change: FakeSource.() -> Unit) = change

    @Test
    fun eachFlagAppliesOnlyItsValue() {
        val default = CaptionStyle<String>()
        val cases: List<Pair<FakeSource.() -> Unit, CaptionStyle<String>>> =
            listOf(
                set { hasForegroundColor = true } to default.copy(foreground = 0xFF00FF00.toInt()),
                set { hasBackgroundColor = true } to default.copy(background = 0xFF0000FF.toInt()),
                set { hasWindowColor = true } to default.copy(window = 0xFFFF0000.toInt()),
                set { hasEdgeType = true } to default.copy(edgeType = EDGE_TYPE_DROP_SHADOW),
                set { hasEdgeColor = true } to default.copy(edgeColor = 0xFF123456.toInt()),
            )
        cases.forEach { (flag, expected) ->
            val source =
                FakeSource().apply {
                    foregroundColor = unset.foregroundColor
                    backgroundColor = unset.backgroundColor
                    windowColor = unset.windowColor
                    edgeType = unset.edgeType
                    edgeColor = unset.edgeColor
                    flag()
                }
            assertEquals(expected, CaptionStyle.of(source))
        }
    }

    @Test
    fun typefaceAndFontScaleApply() {
        val style =
            CaptionStyle.of(
                FakeSource().apply {
                    typeface = "serif"
                    fontScale = 1.5f
                },
            )
        assertEquals("serif", style.typeface)
        assertEquals(1.5f, style.fontScale)
        assertNull(CaptionStyle.of(FakeSource()).typeface)
    }

    @Test
    fun aChangeIsReadUntilStopped() {
        val source = FakeSource()
        val captions = Captions(source)
        val stop = captions.listen()
        source.fontScale = 2f
        source.hasForegroundColor = true
        source.foregroundColor = 0xFFFFFF00.toInt()
        source.onChange!!()
        assertEquals(2f, captions.style.fontScale)
        assertEquals(0xFFFFFF00.toInt(), captions.style.foreground)
        stop()
        assertNull(source.onChange)
    }
}
