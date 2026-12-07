package enterprises.legitimate.rabbitears

import android.content.Context
import android.graphics.Typeface
import android.view.accessibility.CaptioningManager
import enterprises.legitimate.rabbitears.kit.CaptionSource

/** Reads the person's caption style from CaptioningManager. */
class SystemCaptions(context: Context) : CaptionSource<Typeface> {
    private val manager = context.getSystemService(CaptioningManager::class.java)
    private val style
        get() = manager.userStyle

    override val fontScale
        get() = manager.fontScale

    override val hasForegroundColor
        get() = style.hasForegroundColor()

    override val foregroundColor
        get() = style.foregroundColor

    override val hasBackgroundColor
        get() = style.hasBackgroundColor()

    override val backgroundColor
        get() = style.backgroundColor

    override val hasWindowColor
        get() = style.hasWindowColor()

    override val windowColor
        get() = style.windowColor

    override val hasEdgeType
        get() = style.hasEdgeType()

    override val edgeType
        get() = style.edgeType

    override val hasEdgeColor
        get() = style.hasEdgeColor()

    override val edgeColor
        get() = style.edgeColor

    override val typeface: Typeface?
        get() = style.typeface

    override fun listen(onChange: () -> Unit): () -> Unit {
        val listener =
            object : CaptioningManager.CaptioningChangeListener() {
                override fun onEnabledChanged(enabled: Boolean) = onChange()

                override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) =
                    onChange()

                override fun onFontScaleChanged(fontScale: Float) = onChange()
            }
        manager.addCaptioningChangeListener(listener)
        return { manager.removeCaptioningChangeListener(listener) }
    }
}
