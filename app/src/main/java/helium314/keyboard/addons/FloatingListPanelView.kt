// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.addons

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

@SuppressLint("ViewConstructor")
class FloatingListPanelView(
    context: Context,
    private val onBulletClick: (useDot: Boolean) -> Unit,
    private val onNumberedClick: () -> Unit,
    private val onIndentClick: () -> Unit,
    private val onOutdentClick: () -> Unit,
    private val onSmartEnterToggle: () -> Unit
) : LinearLayout(context) {

    private val bulletBtn: ImageView
    private val numberedBtn: ImageView
    private val indentBtn: ImageView
    private val outdentBtn: ImageView
    private val smartEnterBtn: TextView

    private var activeListType: UniversalListEngine.ActiveListType = UniversalListEngine.ActiveListType.NONE
    private var smartEnterOn: Boolean = UniversalListEngine.isSmartEnterEnabled(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = dp(8)
        val padV = dp(4)
        setPadding(padH, padV, padH, padV)
        elevation = dp(6).toFloat()

        bulletBtn = createIconButton().apply {
            contentDescription = "Bullet list"
            setOnClickListener {
                haptic(this)
                onBulletClick(false)
            }
            setOnLongClickListener {
                haptic(this)
                onBulletClick(true)
                true
            }
        }
        numberedBtn = createIconButton().apply {
            contentDescription = "Numbered list"
            setOnClickListener {
                haptic(this)
                onNumberedClick()
            }
        }
        indentBtn = createIconButton().apply {
            contentDescription = "Indent +4 spaces"
            setOnClickListener {
                haptic(this)
                onIndentClick()
            }
        }
        outdentBtn = createIconButton().apply {
            contentDescription = "Outdent -4 spaces"
            setOnClickListener {
                haptic(this)
                onOutdentClick()
            }
        }
        smartEnterBtn = TextView(context).apply {
            text = "↵A"
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            contentDescription = "Auto list on Enter"
            isClickable = true
            isFocusable = false
            attachPressAnimation(this)
            setOnClickListener {
                haptic(this)
                onSmartEnterToggle()
            }
        }

        val btnLp = LayoutParams(dp(44), dp(36)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        val autoLp = LayoutParams(dp(46), dp(36)).apply {
            marginStart = dp(4)
            marginEnd = dp(2)
        }

        addView(bulletBtn, btnLp)
        addView(numberedBtn, btnLp)
        addView(indentBtn, btnLp)
        addView(outdentBtn, btnLp)
        addView(smartEnterBtn, autoLp)

        applyThemeAndState()
    }

    fun updateState(listType: UniversalListEngine.ActiveListType, smartEnterEnabled: Boolean) {
        if (activeListType == listType && smartEnterOn == smartEnterEnabled) return
        activeListType = listType
        smartEnterOn = smartEnterEnabled
        applyThemeAndState()
    }

    fun applyThemeAndState() {
        val pillBg = colorByName("KEYBOARD_BACKGROUND", "STRIP_BACKGROUND", fallback = 0xFF1F2227.toInt())
        val iconColor = colorByName("KEY_TEXT", "FUNCTIONAL_KEY_TEXT", fallback = Color.WHITE)
        val accentColor = colorByName("ACTION_KEY_BACKGROUND", "ACCENT", fallback = 0xFF5B8DEF.toInt())
        val accentTextColor = colorByName("ACTION_KEY_ICON", "ACTION_KEY_TEXT", fallback = Color.WHITE)

        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setColor(withAlpha(pillBg, 0xEC))
            setStroke(dp(1), withAlpha(iconColor, 0x26))
        }

        styleButton(
            btn = bulletBtn,
            active = activeListType == UniversalListEngine.ActiveListType.BULLET,
            accentColor = accentColor,
            activeInk = accentTextColor,
            normalInk = iconColor,
            drawableFactory = { BulletIconDrawable(it) }
        )
        styleButton(
            btn = numberedBtn,
            active = activeListType == UniversalListEngine.ActiveListType.NUMBERED,
            accentColor = accentColor,
            activeInk = accentTextColor,
            normalInk = iconColor,
            drawableFactory = { NumberedIconDrawable(it) }
        )
        styleButton(
            btn = indentBtn,
            active = false,
            accentColor = accentColor,
            activeInk = accentTextColor,
            normalInk = iconColor,
            drawableFactory = { IndentIconDrawable(it, right = true) }
        )
        styleButton(
            btn = outdentBtn,
            active = false,
            accentColor = accentColor,
            activeInk = accentTextColor,
            normalInk = iconColor,
            drawableFactory = { IndentIconDrawable(it, right = false) }
        )

        smartEnterBtn.setTextColor(if (smartEnterOn) accentTextColor else withAlpha(iconColor, 0x99))
        smartEnterBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            if (smartEnterOn) {
                setColor(withAlpha(accentColor, 0xD8))
            } else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), withAlpha(iconColor, 0x2A))
            }
        }
    }

    private fun styleButton(
        btn: ImageView,
        active: Boolean,
        accentColor: Int,
        activeInk: Int,
        normalInk: Int,
        drawableFactory: (Int) -> Drawable
    ) {
        btn.setImageDrawable(drawableFactory(if (active) activeInk else normalInk))
        btn.background = if (active) {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(withAlpha(accentColor, 0xD8))
            }
        } else {
            null
        }
    }

    private fun createIconButton(): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        val padH = dp(10)
        val padV = dp(7)
        setPadding(padH, padV, padH, padV)
        isClickable = true
        isFocusable = false
        attachPressAnimation(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressAnimation(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.scaleX = 0.90f
                    v.scaleY = 0.90f
                    v.alpha = 0.72f
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.scaleX = 1f
                    v.scaleY = 1f
                    v.alpha = 1f
                }
            }
            false
        }
    }

    private fun haptic(view: View) {
        runCatching {
            AudioAndHapticFeedbackManager.getInstance()
                .performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    private fun colorByName(vararg names: String, fallback: Int): Int {
        val colors = runCatching { Settings.getValues()?.mColors }.getOrNull() ?: return fallback
        val types = enumValues<ColorType>()
        for (name in names) {
            val type = types.firstOrNull { it.name == name } ?: continue
            val resolved = runCatching { colors.get(type) }.getOrNull()
            if (resolved != null && resolved != Color.TRANSPARENT) return resolved
        }
        return fallback
    }

    private class BulletIconDrawable(color: Int) : Drawable() {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            this.color = color
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = minOf(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val left = cx - s * 0.38f
            val lineStart = cx - s * 0.14f
            val right = cx + s * 0.40f
            val dy = s * 0.28f
            val r = maxOf(1.6f, s * 0.08f)
            linePaint.strokeWidth = maxOf(1.8f, s * 0.095f)

            for (row in -1..1) {
                val y = cy + row * dy
                canvas.drawCircle(left, y, r, dotPaint)
                canvas.drawLine(lineStart, y, right, y, linePaint)
            }
        }

        override fun setAlpha(alpha: Int) { linePaint.alpha = alpha; dotPaint.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { linePaint.colorFilter = cf; dotPaint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class NumberedIconDrawable(color: Int) : Drawable() {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            this.color = color
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            this.color = color
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = minOf(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val numX = cx - s * 0.30f
            val lineStart = cx - s * 0.06f
            val right = cx + s * 0.40f
            val dy = s * 0.28f
            linePaint.strokeWidth = maxOf(1.8f, s * 0.095f)
            textPaint.textSize = s * 0.30f
            val baselineOffset = (textPaint.descent() + textPaint.ascent()) * 0.5f

            val labels = arrayOf("1", "2", "3")
            for (idx in 0..2) {
                val y = cy + (idx - 1) * dy
                canvas.drawText(labels[idx], numX, y - baselineOffset, textPaint)
                canvas.drawLine(lineStart, y, right, y, linePaint)
            }
        }

        override fun setAlpha(alpha: Int) { linePaint.alpha = alpha; textPaint.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { linePaint.colorFilter = cf; textPaint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class IndentIconDrawable(color: Int, private val right: Boolean) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        private val chevron = Path()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = minOf(b.width(), b.height()).toFloat()
            if (s <= 0f) return
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val left = cx - s * 0.40f
            val rightX = cx + s * 0.40f
            val midLeft = cx - s * 0.05f
            val dy = s * 0.28f
            paint.strokeWidth = maxOf(1.8f, s * 0.095f)

            // Top and bottom full lines, middle indented line
            canvas.drawLine(left, cy - dy, rightX, cy - dy, paint)
            canvas.drawLine(midLeft, cy, rightX, cy, paint)
            canvas.drawLine(left, cy + dy, rightX, cy + dy, paint)

            // Arrow on the left indicating direction
            val ax = left + s * 0.12f
            val arm = s * 0.12f
            chevron.reset()
            if (right) {
                chevron.moveTo(ax - arm * 0.5f, cy - arm)
                chevron.lineTo(ax + arm * 0.6f, cy)
                chevron.lineTo(ax - arm * 0.5f, cy + arm)
            } else {
                chevron.moveTo(ax + arm * 0.6f, cy - arm)
                chevron.lineTo(ax - arm * 0.5f, cy)
                chevron.lineTo(ax + arm * 0.6f, cy + arm)
            }
            canvas.drawPath(chevron, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
