package com.twilightecho.android.ui.components

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.twilightecho.android.coreclient.DesktopLyricsAlignment
import com.twilightecho.android.coreclient.DesktopLyricsFont
import com.twilightecho.android.coreclient.DesktopLyricsStyle
import kotlin.math.roundToInt

/** The settings preview and the service window use the same text layout, including font fallback. */
class DesktopLyricsView(context: Context) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private val plate = GradientDrawable().apply { cornerRadius = dp(8).toFloat() }
    private val original = lyricText()
    private val translation = lyricText()
    private var applied: DesktopLyricsStyle? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = plate
        setPadding(dp(6), dp(6), dp(6), dp(6))
        addView(original, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(translation, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    private fun lyricText() = TextView(context).apply {
        setPadding(dp(10), dp(2), dp(10), dp(2))
    }

    fun bind(line: String, translated: String?, style: DesktopLyricsStyle) {
        if (applied != style) {
            applied = style
            val face = when (style.font) {
                DesktopLyricsFont.SYSTEM -> Typeface.DEFAULT
                DesktopLyricsFont.SERIF -> Typeface.SERIF
                DesktopLyricsFont.MONOSPACE -> Typeface.MONOSPACE
            }
            val horizontal = when (style.alignment) {
                DesktopLyricsAlignment.LEFT -> Gravity.LEFT
                DesktopLyricsAlignment.CENTER -> Gravity.CENTER_HORIZONTAL
                DesktopLyricsAlignment.RIGHT -> Gravity.RIGHT
            }
            fun TextView.format(size: Int, color: Int, bold: Boolean) {
                gravity = horizontal or Gravity.CENTER_VERTICAL
                typeface = face
                paint.isFakeBoldText = bold
                textSize = size.toFloat()
                setTextColor(color)
                alpha = style.textOpacityPercent / 100f
                if (style.shadow) setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                else setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }
            original.format(style.fontSizeSp, style.textArgb, style.bold)
            translation.format(style.translationSizeSp, style.translationArgb, false)
            plate.setColor(style.backgroundArgb)
            plate.alpha = (255 * style.backgroundOpacityPercent + 50) / 100
        }
        original.text = line
        translation.text = translated.orEmpty()
        translation.visibility = if (translated.isNullOrBlank()) View.GONE else View.VISIBLE
    }
}
