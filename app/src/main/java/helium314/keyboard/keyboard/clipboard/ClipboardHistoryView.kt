// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.keyboard.internal.KeyDrawParams
import helium314.keyboard.keyboard.internal.KeyVisualAttributes
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange
import java.util.WeakHashMap

@SuppressLint("CustomViewStyleable")
class ClipboardHistoryView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyle: Int = R.attr.clipboardHistoryViewStyle
) : LinearLayout(context, attrs, defStyle), View.OnClickListener,
    ClipboardDao.Listener, OnKeyEventListener,
    View.OnLongClickListener, SharedPreferences.OnSharedPreferenceChangeListener {

    private val clipboardLayoutParams = ClipboardLayoutParams(context)
    private val pinIconId: Int
    private val keyBackgroundId: Int
    private val attachedLayoutListeners = WeakHashMap<View, Boolean>()

    private val uiHandler = Handler(Looper.getMainLooper())
    private var deleteButton: TextView? = null
    private var enterButton: TextView? = null
    private var clearButton: TextView? = null
    private var isDeletePressed = false
    private var isClearArmed = false
    private var lastKeyTypeface: android.graphics.Typeface? = null

    private var activeClipboardToolbarBtn: View? = null
    private var originalClipboardBg: Drawable? = null
    private var originalClipboardDrawable: Drawable? = null
    private var isClipboardIconModified = false

    private val deleteRepeatRunnable = object : Runnable {
        override fun run() {
            if (!isDeletePressed || !isAttachedToWindow) return
            if (!this@ClipboardHistoryView::keyboardActionListener.isInitialized) return
            keyboardActionListener.onCodeInput(
                KeyCode.DELETE,
                Constants.NOT_A_COORDINATE,
                Constants.NOT_A_COORDINATE,
                true
            )
            uiHandler.postDelayed(this, DELETE_REPEAT_INTERVAL_MS)
        }
    }

    private val disarmClearRunnable = Runnable {
        disarmClearButton()
    }

    private lateinit var clipboardRecyclerView: ClipboardHistoryRecyclerView
    private lateinit var placeholderView: TextView
    private lateinit var clipboardAdapter: ClipboardAdapter

    lateinit var keyboardActionListener: KeyboardActionListener
    private lateinit var clipboardHistoryManager: ClipboardHistoryManager

    private val adapterObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = postRestyleVisibleCards()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = postRestyleVisibleCards()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = postRestyleVisibleCards()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = postRestyleVisibleCards()
    }

    init {
        val clipboardViewAttr = context.obtainStyledAttributes(attrs,
                R.styleable.ClipboardHistoryView, defStyle, R.style.ClipboardHistoryView)
        pinIconId = clipboardViewAttr.getResourceId(R.styleable.ClipboardHistoryView_iconPinnedClip, 0)
        clipboardViewAttr.recycle()
        @SuppressLint("UseKtx")
        val keyboardViewAttr = context.obtainStyledAttributes(attrs, R.styleable.KeyboardView, defStyle, R.style.KeyboardView)
        keyBackgroundId = keyboardViewAttr.getResourceId(R.styleable.KeyboardView_keyBackground, 0)
        keyboardViewAttr.recycle()
        fitsSystemWindows = true
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val res = context.resources
        val width = ResourceUtils.getKeyboardWidth(context, Settings.getValues()) + paddingLeft + paddingRight
        val height = ResourceUtils.getSecondaryKeyboardHeight(res, Settings.getValues()) + paddingTop + paddingBottom
        setMeasuredDimension(width, height)

        val contentHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val rowHeight = contentHeight / 4
        val actionKeyHeight = (rowHeight - dp(6)).coerceIn(dp(42), dp(54))

        deleteButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                btn.measure(
                    MeasureSpec.makeMeasureSpec(dp(52), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(actionKeyHeight, MeasureSpec.EXACTLY)
                )
            }
        }
        enterButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                btn.measure(
                    MeasureSpec.makeMeasureSpec(dp(52), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(actionKeyHeight, MeasureSpec.EXACTLY)
                )
            }
        }
        clearButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                val clearWidth = if (isClearArmed) dp(104) else dp(42)
                btn.measure(
                    MeasureSpec.makeMeasureSpec(clearWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(36), MeasureSpec.EXACTLY)
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val totalW = r - l
        val totalH = b - t
        val contentH = (totalH - paddingTop - paddingBottom).coerceAtLeast(1)
        val rowH = contentH / 4
        val rightEdge = totalW - paddingRight - dp(6)

        // Backspace in its standard keyboard spot: right edge of row 3
        deleteButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                val bw = btn.measuredWidth
                val bh = btn.measuredHeight
                val row3Top = paddingTop + rowH * 2
                val top = row3Top + (rowH - bh) / 2
                btn.layout(rightEdge - bw, top, rightEdge, top + bh)
            }
        }

        // Enter in its standard keyboard spot: right edge of row 4 (directly below Backspace)
        enterButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                val bw = btn.measuredWidth
                val bh = btn.measuredHeight
                val row4Top = paddingTop + rowH * 3
                val top = row4Top + (rowH - bh) / 2
                btn.layout(rightEdge - bw, top, rightEdge, top + bh)
            }
        }

        // Clear history tucked in bottom-left corner (away from thumb & guarded by 2-step confirm)
        clearButton?.let { btn ->
            if (btn.visibility != View.GONE) {
                val bw = btn.measuredWidth
                val bh = btn.measuredHeight
                val left = paddingLeft + dp(8)
                val bottom = totalH - paddingBottom - dp(8)
                btn.layout(left, bottom - bh, left + bw, bottom)
            }
        }
    }

    override fun onDetachedFromWindow() {
        stopDeleteRepeat(notifyRelease = false)
        disarmClearButton()
        restoreClipboardToolbarButton()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayButtons() {
        if (deleteButton == null) {
            val btn = TextView(context).apply {
                text = "⌫"
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                elevation = dp(4).toFloat()
                isClickable = true
                isFocusable = false
                setOnTouchListener { v, event ->
                    if (!this@ClipboardHistoryView::keyboardActionListener.isInitialized) {
                        return@setOnTouchListener false
                    }
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            disarmClearButton()
                            isDeletePressed = true
                            v.alpha = 0.65f
                            v.scaleX = 0.94f
                            v.scaleY = 0.94f
                            keyboardActionListener.onPressKey(KeyCode.DELETE, 0, 1, HapticEvent.KEY_PRESS)
                            keyboardActionListener.onCodeInput(
                                KeyCode.DELETE,
                                Constants.NOT_A_COORDINATE,
                                Constants.NOT_A_COORDINATE,
                                false
                            )
                            uiHandler.removeCallbacks(deleteRepeatRunnable)
                            uiHandler.postDelayed(deleteRepeatRunnable, DELETE_REPEAT_DELAY_MS)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            stopDeleteRepeat(notifyRelease = true)
                            true
                        }
                        else -> true
                    }
                }
            }
            deleteButton = btn
            addView(btn, LinearLayout.LayoutParams(0, 0))
        }

        if (enterButton == null) {
            val btn = TextView(context).apply {
                text = "↵"
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                elevation = dp(4).toFloat()
                isClickable = true
                isFocusable = false
                setOnTouchListener { v, event ->
                    if (!this@ClipboardHistoryView::keyboardActionListener.isInitialized) {
                        return@setOnTouchListener false
                    }
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            disarmClearButton()
                            v.alpha = 0.65f
                            v.scaleX = 0.94f
                            v.scaleY = 0.94f
                            keyboardActionListener.onPressKey(Constants.CODE_ENTER, 0, 1, HapticEvent.KEY_PRESS)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            v.alpha = 0.92f
                            v.scaleX = 1f
                            v.scaleY = 1f
                            keyboardActionListener.onCodeInput(
                                Constants.CODE_ENTER,
                                Constants.NOT_A_COORDINATE,
                                Constants.NOT_A_COORDINATE,
                                false
                            )
                            keyboardActionListener.onReleaseKey(Constants.CODE_ENTER, false)
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            v.alpha = 0.92f
                            v.scaleX = 1f
                            v.scaleY = 1f
                            keyboardActionListener.onReleaseKey(Constants.CODE_ENTER, false)
                            true
                        }
                        else -> true
                    }
                }
            }
            enterButton = btn
            addView(btn, LinearLayout.LayoutParams(0, 0))
        }

        if (clearButton == null) {
            val btn = TextView(context).apply {
                text = "🗑"
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                elevation = dp(4).toFloat()
                isClickable = true
                isFocusable = false
                setOnClickListener {
                    if (!this@ClipboardHistoryView::clipboardHistoryManager.isInitialized) return@setOnClickListener
                    if (this@ClipboardHistoryView::keyboardActionListener.isInitialized) {
                        keyboardActionListener.onPressKey(KeyCode.NOT_SPECIFIED, 0, 1, HapticEvent.KEY_PRESS)
                        keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
                    }
                    if (!isClearArmed) {
                        armClearButton()
                    } else {
                        disarmClearButton()
                        clipboardHistoryManager.clearHistory()
                        if (this@ClipboardHistoryView::clipboardAdapter.isInitialized) {
                            clipboardAdapter.notifyDataSetChanged()
                        }
                    }
                }
            }
            clearButton = btn
            addView(btn, LinearLayout.LayoutParams(0, 0))
        }
    }

    private fun armClearButton() {
        isClearArmed = true
        uiHandler.removeCallbacks(disarmClearRunnable)
        uiHandler.postDelayed(disarmClearRunnable, CLEAR_CONFIRM_TIMEOUT_MS)
        styleClearButton()
        requestLayout()
    }

    private fun disarmClearButton() {
        uiHandler.removeCallbacks(disarmClearRunnable)
        if (!isClearArmed) return
        isClearArmed = false
        styleClearButton()
        requestLayout()
    }

    private fun styleOverlayButtons(params: KeyDrawParams) {
        lastKeyTypeface = params.mTypeface
        val colors = Settings.getValues().mColors
        val textColor = colors.get(ColorType.KEY_TEXT)
        val bgColor = colors.get(ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        val strokeColor = (textColor and 0x00FFFFFF) or 0x33000000

        listOfNotNull(deleteButton, enterButton).forEach { btn ->
            btn.setTextColor(textColor)
            btn.typeface = params.mTypeface
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(bgColor)
                setStroke(dp(1), strokeColor)
            }
            btn.alpha = 0.92f
            btn.scaleX = 1f
            btn.scaleY = 1f
            btn.visibility = View.VISIBLE
            btn.bringToFront()
        }

        styleClearButton()
        clearButton?.let { btn ->
            btn.visibility = View.VISIBLE
            btn.bringToFront()
        }
    }

    private fun styleClearButton() {
        val btn = clearButton ?: return
        val colors = Settings.getValues().mColors
        val textColor = colors.get(ColorType.KEY_TEXT)
        val bgColor = colors.get(ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        lastKeyTypeface?.let { btn.typeface = it }

        if (isClearArmed) {
            btn.text = "Очистить?"
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            btn.setTextColor(Color.WHITE)
            btn.alpha = 1f
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(0xFFD32F2F.toInt())
                setStroke(dp(1), 0x66FFFFFF)
            }
        } else {
            btn.text = "🗑"
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            btn.setTextColor(textColor)
            btn.alpha = 0.72f
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(bgColor)
                setStroke(dp(1), (textColor and 0x00FFFFFF) or 0x26000000)
            }
        }
    }

    private fun stopDeleteRepeat(notifyRelease: Boolean) {
        uiHandler.removeCallbacks(deleteRepeatRunnable)
        val wasPressed = isDeletePressed
        isDeletePressed = false
        deleteButton?.let {
            it.alpha = 0.92f
            it.scaleX = 1f
            it.scaleY = 1f
        }
        if (notifyRelease && wasPressed && this::keyboardActionListener.isInitialized) {
            keyboardActionListener.onReleaseKey(KeyCode.DELETE, false)
        }
    }

    private fun findToolbarKeyView(root: View, key: ToolbarKey): View? {
        if (root.tag == key) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findToolbarKeyView(root.getChildAt(i), key)?.let { return it }
            }
        }
        return null
    }

    private fun applyActiveClipboardToolbarButton(suggestionStrip: View) {
        val btn = findToolbarKeyView(suggestionStrip, ToolbarKey.CLIPBOARD) ?: return
        if (isClipboardIconModified && activeClipboardToolbarBtn === btn) return
        if (isClipboardIconModified) restoreClipboardToolbarButton()

        activeClipboardToolbarBtn = btn
        originalClipboardBg = btn.background
        val colors = Settings.getValues().mColors
        val keyTextColor = colors.get(ColorType.KEY_TEXT)
        val badgeFillColor = colors.get(ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)

        btn.isActivated = true
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor((keyTextColor and 0x00FFFFFF) or 0x26000000)
            setStroke(dp(1), (keyTextColor and 0x00FFFFFF) or 0x55000000)
        }

        if (btn is ImageView) {
            val baseDrawable = btn.drawable
            if (baseDrawable != null && baseDrawable !is ActiveToggleIconDrawable) {
                originalClipboardDrawable = baseDrawable
                btn.setImageDrawable(
                    ActiveToggleIconDrawable(
                        base = baseDrawable,
                        badgeFillColor = badgeFillColor,
                        badgeInkColor = keyTextColor
                    )
                )
            }
        }
        isClipboardIconModified = true
    }

    private fun restoreClipboardToolbarButton() {
        val btn = activeClipboardToolbarBtn
        if (btn != null && isClipboardIconModified) {
            btn.isActivated = false
            btn.background = originalClipboardBg
            if (btn is ImageView && originalClipboardDrawable != null) {
                btn.setImageDrawable(originalClipboardDrawable)
            }
        }
        activeClipboardToolbarBtn = null
        originalClipboardBg = null
        originalClipboardDrawable = null
        isClipboardIconModified = false
    }

    private class ActiveToggleIconDrawable(
        private val base: Drawable,
        private val badgeFillColor: Int,
        private val badgeInkColor: Int
    ) : Drawable() {

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = badgeFillColor
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = (badgeInkColor and 0x00FFFFFF) or 0x88000000.toInt()
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = badgeInkColor
        }

        override fun getIntrinsicWidth(): Int = base.intrinsicWidth
        override fun getIntrinsicHeight(): Int = base.intrinsicHeight

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            base.bounds = bounds
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            base.bounds = b
            base.draw(canvas)

            val size = minOf(b.width(), b.height()).toFloat()
            if (size <= 0f) return

            val r = size * 0.24f
            val cx = b.right - r * 0.9f
            val cy = b.bottom - r * 0.9f
            val stroke = maxOf(1.5f, size * 0.075f)

            canvas.drawCircle(cx, cy, r, fillPaint)
            ringPaint.strokeWidth = maxOf(1f, stroke * 0.65f)
            canvas.drawCircle(cx, cy, r, ringPaint)

            crossPaint.strokeWidth = stroke
            val arm = r * 0.46f
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, crossPaint)
            canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, crossPaint)
        }

        override fun setAlpha(alpha: Int) {
            base.alpha = alpha
            fillPaint.alpha = alpha
            ringPaint.alpha = alpha
            crossPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            base.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initialize() {
        if (this::clipboardAdapter.isInitialized) return
        clipboardAdapter = ClipboardAdapter(clipboardLayoutParams, this).apply {
            itemBackgroundId = keyBackgroundId
            pinnedIconResId = pinIconId
            registerAdapterDataObserver(adapterObserver)
        }
        placeholderView = findViewById(R.id.clipboard_empty_view)
        clipboardRecyclerView = findViewById<ClipboardHistoryRecyclerView>(R.id.clipboard_list).apply {
            layoutManager = StaggeredGridLayoutManager(1, StaggeredGridLayoutManager.VERTICAL)
            @Suppress("deprecation")
            persistentDrawingCache = PERSISTENT_NO_CACHE
            clipboardLayoutParams.setListProperties(this)
            placeholderView = this@ClipboardHistoryView.placeholderView
            addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    attachCompactStyling(view)
                }
                override fun onChildViewDetachedFromWindow(view: View) {}
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState != RecyclerView.SCROLL_STATE_IDLE) {
                        disarmClearButton()
                    }
                }
            })
        }
        ensureOverlayButtons()
    }

    private fun attachCompactStyling(card: View) {
        styleClipCard(card)
        card.post {
            if (card.isAttachedToWindow) styleClipCard(card)
        }
        if (attachedLayoutListeners.put(card, true) == null) {
            card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.isAttachedToWindow) styleClipCard(v)
            }
        }
    }

    private fun postRestyleVisibleCards() {
        if (!this::clipboardRecyclerView.isInitialized) return
        clipboardRecyclerView.post {
            for (i in 0 until clipboardRecyclerView.childCount) {
                styleClipCard(clipboardRecyclerView.getChildAt(i))
            }
        }
    }

    private fun collectViews(root: View, texts: MutableList<TextView>, images: MutableList<ImageView>) {
        if (root is TextView) texts.add(root)
        else if (root is ImageView) images.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                collectViews(root.getChildAt(i), texts, images)
            }
        }
    }

    private fun isPinOrIcon(iv: ImageView): Boolean {
        val name = runCatching { resources.getResourceEntryName(iv.id) }.getOrNull().orEmpty()
        return name.contains("pin", ignoreCase = true) || name.contains("icon", ignoreCase = true)
    }

    private fun styleClipCard(card: View) {
        val texts = mutableListOf<TextView>()
        val images = mutableListOf<ImageView>()
        collectViews(card, texts, images)

        val contentImage = images.firstOrNull { !isPinOrIcon(it) }
        val hasImage = contentImage != null &&
            contentImage.visibility == View.VISIBLE &&
            contentImage.drawable != null

        val gapV = dp(2)
        val cardLp = card.layoutParams
        if (cardLp is ViewGroup.MarginLayoutParams) {
            var changed = false
            if (cardLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cardLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                changed = true
            }
            if (cardLp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                cardLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                changed = true
            }
            if (cardLp.topMargin != gapV || cardLp.bottomMargin != gapV || cardLp.leftMargin != 0 || cardLp.rightMargin != 0) {
                cardLp.setMargins(0, gapV, 0, gapV)
                changed = true
            }
            if (changed) card.layoutParams = cardLp
        }
        if (card.minimumHeight != 0) card.minimumHeight = 0

        if (hasImage && contentImage != null) {
            val imgHeight = dp(72)
            if (contentImage.adjustViewBounds) contentImage.adjustViewBounds = false
            if (contentImage.scaleType != ImageView.ScaleType.CENTER_CROP) {
                contentImage.scaleType = ImageView.ScaleType.CENTER_CROP
            }
            if (contentImage.maxHeight != imgHeight) contentImage.maxHeight = imgHeight
            val imgLp = contentImage.layoutParams
            if (imgLp != null && (imgLp.width != ViewGroup.LayoutParams.MATCH_PARENT || imgLp.height != imgHeight)) {
                imgLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                imgLp.height = imgHeight
                contentImage.layoutParams = imgLp
            }
            // Hide filename/caption on photo & screenshot cards
            for (tv in texts) {
                if (tv.visibility != View.GONE) tv.visibility = View.GONE
            }
            val padImg = dp(3)
            if (card !is TextView && (card.paddingTop != padImg || card.paddingBottom != padImg)) {
                card.setPadding(padImg, padImg, padImg, padImg)
            }
        } else {
            val padH = dp(10)
            val padV = dp(6)
            if (card !is TextView && (card.paddingTop != 0 || card.paddingBottom != 0)) {
                card.setPadding(0, 0, 0, 0)
            }
            for (tv in texts) {
                if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
                if (tv.maxLines != 2) tv.maxLines = 2
                if (tv.ellipsize != TextUtils.TruncateAt.END) tv.ellipsize = TextUtils.TruncateAt.END
                if (tv.minHeight != 0) tv.minHeight = 0
                if (tv.paddingLeft != padH || tv.paddingTop != padV || tv.paddingRight != padH || tv.paddingBottom != padV) {
                    tv.setPadding(padH, padV, padH, padV)
                }
                val rawSeq = tv.text
                if (!rawSeq.isNullOrEmpty()) {
                    val isLong = rawSeq.length > MAX_PREVIEW_CHARS
                    val slice = if (isLong) {
                        rawSeq.subSequence(0, MAX_PREVIEW_CHARS - 1).toString()
                    } else {
                        rawSeq.toString()
                    }
                    val compact = BLANK_LINES_REGEX.replace(slice, "\n").trim()
                    val display = if (isLong) "$compact…" else compact
                    if (isLong || display != slice) {
                        tv.text = display
                    }
                }
            }
        }
    }

    private fun keepNormalTopBar() {
        post {
            val clipboardStrip = KeyboardSwitcher.getInstance().clipboardStrip ?: return@post
            clipboardStrip.visibility = View.GONE
            val parent = clipboardStrip.parent as? ViewGroup
            if (parent is HorizontalScrollView) {
                parent.visibility = View.GONE
            }
            var ancestor: View? = parent
            repeat(3) {
                val group = ancestor as? ViewGroup ?: return@repeat
                for (i in 0 until group.childCount) {
                    val child = group.getChildAt(i)
                    if (child === clipboardStrip || child === parent) continue
                    val name = runCatching { resources.getResourceEntryName(child.id) }.getOrNull().orEmpty()
                    if (name == "suggestion_strip_view" || name.contains("suggestion_strip", ignoreCase = true)) {
                        child.visibility = View.VISIBLE
                        applyActiveClipboardToolbarButton(child)
                        return@post
                    }
                }
                ancestor = group.parent as? View
            }
        }
    }

    private fun setupClipKey(params: KeyDrawParams) {
        clipboardAdapter.apply {
            itemBackgroundId = keyBackgroundId
            itemTypeFace = params.mTypeface
            itemTextColor = params.mTextColor
            itemTextSize = params.mLabelSize.toFloat()
        }
    }

    private fun hideBottomRowKeyboard() {
        findViewById<MainKeyboardView>(R.id.bottom_row_keyboard)?.visibility = View.GONE
    }

    fun setHardwareAcceleratedDrawingEnabled(enabled: Boolean) {
        if (!enabled) return
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun startClipboardHistory(
            historyManager: ClipboardHistoryManager,
            keyVisualAttr: KeyVisualAttributes?,
            editorInfo: EditorInfo,
            keyboardActionListener: KeyboardActionListener
    ) {
        this.keyboardActionListener = keyboardActionListener
        clipboardHistoryManager = historyManager
        initialize()
        historyManager.prepareClipboardHistory()
        historyManager.setHistoryChangeListener(this)
        clipboardAdapter.clipboardHistoryManager = historyManager

        val params = KeyDrawParams()
        params.updateParams(clipboardLayoutParams.bottomRowKeyboardHeight, keyVisualAttr)
        val settings = Settings.getInstance()
        KeyboardTypeface.customTypeface()?.let { params.mTypeface = it }
        setupClipKey(params)
        hideBottomRowKeyboard()

        placeholderView.apply {
            KeyboardTypeface.applyToTextView(this)
            setTextColor(params.mTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, params.mLabelSize.toFloat() * 2)
        }
        clipboardRecyclerView.apply {
            adapter = clipboardAdapter
            val keyboardWidth = ResourceUtils.getKeyboardWidth(context, settings.current)
            val fullHeight = ResourceUtils.getSecondaryKeyboardHeight(resources, settings.current)
            ClipboardLayoutParams(context).setListProperties(this)
            layoutParams.width = keyboardWidth
            layoutParams.height = fullHeight

            val keyboardAttr = context.obtainStyledAttributes(
                null, R.styleable.Keyboard, R.attr.keyboardStyle, R.style.Keyboard)
            val leftPadding = (keyboardAttr.getFraction(R.styleable.Keyboard_keyboardLeftPadding,
                keyboardWidth, keyboardWidth, 0f)
                    * settings.current.mSidePaddingScale).toInt()
            val rightPadding = (keyboardAttr.getFraction(R.styleable.Keyboard_keyboardRightPadding,
                keyboardWidth, keyboardWidth, 0f)
                    * settings.current.mSidePaddingScale).toInt()
            keyboardAttr.recycle()
            clipToPadding = false
            setPadding(leftPadding, dp(3), rightPadding, dp(50))
        }

        disarmClearButton()
        styleOverlayButtons(params)
        keepNormalTopBar()
        postRestyleVisibleCards()
    }

    fun stopClipboardHistory() {
        stopDeleteRepeat(notifyRelease = false)
        disarmClearButton()
        restoreClipboardToolbarButton()
        if (!this::clipboardAdapter.isInitialized) return
        attachedLayoutListeners.clear()
        clipboardRecyclerView.adapter = null
        clipboardHistoryManager.setHistoryChangeListener(null)
        clipboardAdapter.clipboardHistoryManager = null
    }

    override fun onClick(view: View) {
        if (view.tag is ToolbarKey) {
            onClickToolbarKey(view) {
                keyboardActionListener.onCodeInput(it, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
            }
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view) { code, isRepeat ->
                keyboardActionListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isRepeat)
            }
            return true
        }
        return false
    }

    override fun onKeyDown(clipId: Long) {
        disarmClearButton()
        keyboardActionListener.onPressKey(KeyCode.NOT_SPECIFIED, 0, 1, HapticEvent.KEY_PRESS)
    }

    override fun onKeyUp(clipId: Long) {
        val clipContent = clipboardHistoryManager.getHistoryEntryContent(clipId)
        if (clipContent?.filename != null) {
            keyboardActionListener.onContent(clipContent.getContentInfo(context))
        } else {
            clipContent?.text?.let { clipboardHistoryManager.pasteTextFast(it) }
        }
        keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
        if (Settings.getValues().mAlphaAfterClipHistoryEntry)
            keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
    }

    override fun onClipInserted(position: Int) {
        clipboardAdapter.notifyItemInserted(position)
    }

    override fun onClipsRemoved(position: Int, count: Int) {
        clipboardAdapter.notifyItemRangeRemoved(position, count)
    }

    override fun onClipMoved(oldPosition: Int, newPosition: Int) {
        clipboardAdapter.notifyItemMoved(oldPosition, newPosition)
        clipboardAdapter.notifyItemChanged(newPosition)
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        KeyboardSwitcher.getInstance().clipboardStrip?.let {
            setToolbarButtonsActivatedStateOnPrefChange(it, key)
        }

        if (::clipboardHistoryManager.isInitialized && key == Settings.PREF_CLIPBOARD_HISTORY_PINNED_FIRST) {
            Settings.getInstance().onSharedPreferenceChanged(prefs, key)
            clipboardHistoryManager.sortHistoryEntries()
            clipboardAdapter.notifyDataSetChanged()
        }
    }

    companion object {
        private const val MAX_PREVIEW_CHARS = 240
        private const val DELETE_REPEAT_DELAY_MS = 380L
        private const val DELETE_REPEAT_INTERVAL_MS = 55L
        private const val CLEAR_CONFIRM_TIMEOUT_MS = 2500L
        private val BLANK_LINES_REGEX = Regex("[ \\t]*\\r?\\n(?:[ \\t]*\\r?\\n)+")
    }
}
