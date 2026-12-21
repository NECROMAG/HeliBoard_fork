// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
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
        }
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
            setPadding(leftPadding, dp(3), rightPadding, dp(3))
        }

        keepNormalTopBar()
        postRestyleVisibleCards()
    }

    fun stopClipboardHistory() {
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
        private val BLANK_LINES_REGEX = Regex("[ \\t]*\\r?\\n(?:[ \\t]*\\r?\\n)+")
    }
}
