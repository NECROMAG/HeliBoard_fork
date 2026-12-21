// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ClipboardHistoryManager(
        private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var clipboardSuggestionView: View? = null
    private var clipboardDao: ClipboardDao? = null
    private var tempPrimaryClip = false
    private var screenshotWatcher: ScreenshotWatcher? = null
    private var lastSavedUri: Uri? = null
    private var lastSavedTime: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var restoreClipRunnable: Runnable? = null
    private var clearTempFlagRunnable: Runnable? = null
    private var savedPrimaryClip: ClipData? = null

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        clipboardDao = ClipboardDao.getInstance(latinIME)
        if (latinIME.mSettings.current.mClipboardHistoryEnabled)
            fetchPrimaryClip()
        screenshotWatcher = ScreenshotWatcher(latinIME) { uri, mimeType, displayName ->
            onScreenshotCaptured(uri, mimeType, displayName)
        }
        screenshotWatcher?.ensureStarted()
    }

    fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        restoreClipRunnable = null
        clearTempFlagRunnable = null
        savedPrimaryClip = null
        tempPrimaryClip = false
        screenshotWatcher?.shutdown()
        screenshotWatcher = null
        clipboardManager.removePrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        if (tempPrimaryClip) return
        // Make sure we read clipboard content only if history settings is set
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) {
            fetchPrimaryClip()
            dontShowCurrentSuggestion = false
        }
    }

    private fun onScreenshotCaptured(uri: Uri, mimeType: String, displayName: String) {
        if (!latinIME.mSettings.current.mClipboardHistoryEnabled) return
        val now = System.currentTimeMillis()
        if (uri == lastSavedUri && now - lastSavedTime < 5000L) return
        if (!maySaveFromUri(uri, latinIME)) return
        lastSavedUri = uri
        lastSavedTime = now
        val label = displayName.ifBlank { "Screenshot" }
        val description = ClipDescription(label, arrayOf(mimeType))
        clipboardDao?.addClipUri(now, false, uri, description, latinIME)
    }

    /**
     * Instant plain-text paste for clipboard history & suggestions.
     * Short single-line snippets go through onTextInput; long or multi-line text uses native
     * android.R.id.paste with a pure text/plain ClipData so WebView/Obsidian inserts in one tick.
     */
    fun pasteTextFast(text: String) {
        if (text.isEmpty()) return

        if (text.length <= FAST_PASTE_THRESHOLD && !text.contains('\n') && !text.contains('\r')) {
            latinIME.onTextInput(text)
            return
        }

        val currentClip = runCatching { clipboardManager.primaryClip }.getOrNull()
        val desc = currentClip?.description
        val existingText = if (currentClip != null && currentClip.itemCount > 0) {
            currentClip.getItemAt(0)?.text
        } else null
        val alreadyCleanMatch = !tempPrimaryClip &&
            desc != null &&
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) &&
            !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) &&
            existingText != null &&
            existingText.length == text.length &&
            existingText.toString() == text

        if (alreadyCleanMatch) {
            triggerNativePaste()
            return
        }

        restoreClipRunnable?.let { mainHandler.removeCallbacks(it) }
        clearTempFlagRunnable?.let { mainHandler.removeCallbacks(it) }
        restoreClipRunnable = null
        clearTempFlagRunnable = null

        if (!tempPrimaryClip) {
            savedPrimaryClip = currentClip
        }

        tempPrimaryClip = true
        val setOk = try {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("", text))
            true
        } catch (e: Exception) {
            Log.w(TAG, "fast paste setPrimaryClip failed", e)
            false
        }

        if (!setOk) {
            tempPrimaryClip = false
            savedPrimaryClip = null
            latinIME.onTextInput(text)
            return
        }

        triggerNativePaste()

        val restore = Runnable {
            restoreClipRunnable = null
            val original = savedPrimaryClip
            savedPrimaryClip = null
            if (original != null) {
                restorePrimaryClip(original)
            }
            val clearFlag = Runnable {
                clearTempFlagRunnable = null
                tempPrimaryClip = false
            }
            clearTempFlagRunnable = clearFlag
            mainHandler.postDelayed(clearFlag, 150L)
        }
        restoreClipRunnable = restore
        mainHandler.postDelayed(restore, 450L)
    }

    private fun triggerNativePaste() {
        val ic = latinIME.currentInputConnection
        val pasted = ic?.performContextMenuAction(android.R.id.paste) == true
        if (!pasted) {
            latinIME.onEvent(
                Event.createSoftwareKeypressEvent(
                    KeyCode.CLIPBOARD_PASTE, 0,
                    Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
                )
            )
        }
    }

    private fun restorePrimaryClip(primaryClip: ClipData) {
        try {
            clipboardManager.setPrimaryClip(primaryClip)
        } catch (e: Exception) {
            Log.i(TAG, "could not go back to old primary clip", e)
            val clip = clipboardDao?.getAll()?.firstOrNull {
                it.timeStamp == ClipboardManagerCompat.getClipTimestamp(primaryClip)
            }
            runCatching {
                if (clip?.filename != null) {
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription(clip.text, clip.mimeTypes?.toTypedArray()),
                        ClipData.Item(clip.getContentUri(latinIME))
                    ))
                } else if (clip != null) {
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf("text/*")),
                        ClipData.Item(clip.text)
                    ))
                }
            }
        }
    }

    private fun fetchPrimaryClip() {
        if (tempPrimaryClip) return // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description ?: return
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)

        if (description.hasMimeType("text/*")) {
            val content = clipItem.text ?: clipItem.coerceToText(latinIME)
            if (TextUtils.isEmpty(content)) return
            clipboardDao?.addClip(timeStamp, false, content.toString())
        } else if (maySaveFromUri(clipItem.uri, latinIME)) {
            lastSavedUri = clipItem.uri
            lastSavedTime = timeStamp
            clipboardDao?.addClipUri(timeStamp, false, clipItem.uri, description, latinIME)
        }
    }

    fun getPrimaryClipIfText(): String? {
        if (tempPrimaryClip) return null // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        return if (clipData.description?.hasMimeType("text/*") == true)
            (clipItem.text ?: clipItem.coerceToText(latinIME)).toString().takeIf { it.isNotEmpty() }
        else null
    }

    fun pasteWithoutChangingClips(content: InputContentInfoCompat) {
        Log.d(TAG, "trying fallback pasting with system clipboard")
        val primaryClip = clipboardManager.primaryClip
        val tempClip = ClipData(content.description, ClipData.Item(content.contentUri))
        tempPrimaryClip = true
        clipboardManager.setPrimaryClip(tempClip)
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
            Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        tempPrimaryClip = false
        if (primaryClip == null)
            return
        GlobalScope.launch {
            delay(500)
            restorePrimaryClip(primaryClip)
        }
    }

    fun toggleClipPinned(id: Long) {
        clipboardDao?.togglePinned(id)
    }

    fun clearHistory() {
        clipboardDao?.clearNonPinned()
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
        removeClipboardSuggestion()
    }

    fun canRemove(index: Int) = clipboardDao?.isPinned(index) == false

    fun removeEntry(index: Int) {
        if (canRemove(index))
            clipboardDao?.deleteClipAt(index)
    }

    fun sortHistoryEntries() {
        clipboardDao?.sort()
    }

    fun prepareClipboardHistory() = run {
        screenshotWatcher?.ensureStarted()
        clipboardDao?.clearOldClips(true)
    }

    fun getHistorySize() = clipboardDao?.count() ?: 0

    fun getHistoryEntry(position: Int) = clipboardDao?.getAt(position)

    fun getHistoryEntryContent(id: Long) = clipboardDao?.get(id)

    fun setHistoryChangeListener(listener: ClipboardDao.Listener?) {
        clipboardDao?.listener = listener
    }

    private fun isClipSensitive(inputType: Int): Boolean {
        ClipboardManagerCompat.getClipSensitivity(clipboardManager.primaryClip?.description)?.let { return it }
        return InputTypeUtils.isPasswordInputType(inputType)
    }

    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        screenshotWatcher?.ensureStarted()
        clipboardSuggestionView = null

        if (!latinIME.mSettings.current.mSuggestClipboardContent) return null
        if (dontShowCurrentSuggestion) return null
        if (parent == null) return null
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        val hasText = clipData.description?.hasMimeType("text/*") == true
        val hasImage = clipData.description?.hasMimeType("image/*") == true && clipItem.uri != null
        if (!hasText && !hasImage) return null
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        if (System.currentTimeMillis() - timeStamp > RECENT_TIME_MILLIS) return null
        val content = clipItem.text ?: clipItem.coerceToText(latinIME)

        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        if (hasText) {
            if (TextUtils.isEmpty(content)) return null
            if (InputTypeUtils.isNumberInputType(inputType) && !content.isValidNumber()) return null
            val shortenedContent = content.take(200)
            KeyboardTypeface.applyToTextView(textView)
            textView.text = (if (isClipSensitive(inputType)) "*".repeat(shortenedContent.length) else shortenedContent)
        }
        val onClickListener = View.OnClickListener {
            dontShowCurrentSuggestion = true
            if (hasText) pasteTextFast(content.toString())
            else latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
        }
        textView.setOnClickListener(onClickListener)

        if (hasImage) {
            if (InputTypeUtils.isNumberInputType(inputType)) return null
            val imageView = binding.clipboardSuggestionImage
            imageView.isVisible = true
            try {
                imageView.setImageURI(clipItem.uri)
            } catch (e: Exception) {
                Log.w(TAG, "error setting clipboard image", e)
                return null
            }
            imageView.setOnClickListener(onClickListener)
        }

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.scaleX = 0.8f
        closeButton.scaleY = 0.8f
        closeButton.setOnClickListener { removeClipboardSuggestion() }

        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)

        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    private fun removeClipboardSuggestion() {
        dontShowCurrentSuggestion = true
        val csv = clipboardSuggestionView ?: return
        if (csv.parent != null && !csv.isGone) {
            latinIME.setNeutralSuggestionStrip()
            latinIME.mHandler.postResumeSuggestions(false)
        }
        csv.isGone = true
    }

    companion object {
        private val TAG = "ClipboardHistoryManager"
        private const val FAST_PASTE_THRESHOLD = 120

        private var dontShowCurrentSuggestion: Boolean = false

        const val RECENT_TIME_MILLIS = 3 * 60 * 1000L

        /**
         * Native in-process copy/cut/selectAll via performContextMenuAction.
         * Bypasses InputConnection.getSelectedText() and its ~32 KB (~1000-line) IPC limit.
         */
        @JvmStatic
        fun nativeCopy(ic: InputConnection?): Boolean {
            if (ic == null) return false
            if (ic.performContextMenuAction(android.R.id.copy)) return true
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                sendKey(ic, KeyEvent.KEYCODE_COPY)
            } else {
                sendKey(ic, KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
            }
        }

        @JvmStatic
        fun nativeCut(ic: InputConnection?): Boolean {
            if (ic == null) return false
            if (ic.performContextMenuAction(android.R.id.cut)) return true
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                sendKey(ic, KeyEvent.KEYCODE_CUT)
            } else {
                sendKey(ic, KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON)
            }
        }

        @JvmStatic
        fun nativeSelectAll(ic: InputConnection?): Boolean {
            if (ic == null) return false
            ic.finishComposingText()
            if (ic.performContextMenuAction(android.R.id.selectAll)) return true
            return sendKey(ic, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        }

        private fun sendKey(ic: InputConnection, keyCode: Int, metaState: Int = 0): Boolean {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState)
            return ic.sendKeyEvent(down) && ic.sendKeyEvent(up)
        }

        private fun maySaveFromUri(uri: Uri?, context: Context): Boolean {
            val maxSize = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT)
            val saveUriData = context.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)
            if (uri == null || !saveUriData) return false
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null).use {
                    if (it?.moveToFirst() != true) return false
                    val size = it.getLong(0)
                    return size <= maxSize * 1000000
                }
            } catch (e: Exception) {
                Log.w(TAG, "error checking clip size", e)
                return false
            }
        }
    }
}
