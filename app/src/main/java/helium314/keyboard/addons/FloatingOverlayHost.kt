// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.addons

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.utils.Log
import java.lang.ref.WeakReference

object FloatingOverlayHost {
    private const val TAG = "FloatingOverlayHost"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var imeRef: WeakReference<InputMethodService>? = null
    private var anchorViewRef: WeakReference<View>? = null
    private var currentEditorInfo: EditorInfo? = null

    private var listPanelView: FloatingListPanelView? = null
    private var listPanelParams: WindowManager.LayoutParams? = null

    private var navPadView: View? = null
    private var navPadParams: WindowManager.LayoutParams? = null

    private var screenOffReceiver: BroadcastReceiver? = null
    private var anchorLayoutListener: View.OnLayoutChangeListener? = null
    private var onStateChangedListener: ((listOpen: Boolean, navOpen: Boolean) -> Unit)? = null

    @JvmStatic
    var isListPanelOpen: Boolean = false
        private set

    @JvmStatic
    var isNavPadOpen: Boolean = false
        private set

    @JvmStatic
    fun setStateChangedListener(listener: ((listOpen: Boolean, navOpen: Boolean) -> Unit)?) {
        onStateChangedListener = listener
    }

    @JvmStatic
    fun attachIme(ime: InputMethodService) {
        imeRef = WeakReference(ime)
    }

    @JvmStatic
    fun detachIme(ime: InputMethodService) {
        hideAll()
        if (imeRef?.get() === ime) {
            imeRef = null
        }
    }

    @JvmStatic
    fun onKeyboardVisible(rootView: View?, editorInfo: EditorInfo?) {
        detachAnchorListener()
        anchorViewRef = if (rootView != null) WeakReference(rootView) else null
        currentEditorInfo = editorInfo
        if (rootView != null) {
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (isListPanelOpen || isNavPadOpen) {
                    repositionAll()
                }
            }
            anchorLayoutListener = listener
            rootView.addOnLayoutChangeListener(listener)
        }
        if (isListPanelOpen || isNavPadOpen) {
            mainHandler.post {
                repositionAll()
                syncListPanelState()
            }
        }
    }

    @JvmStatic
    fun onKeyboardHidden() {
        hideAll()
    }

    @JvmStatic
    fun onSelectionUpdated(selStart: Int, selEnd: Int) {
        if (isListPanelOpen) {
            syncListPanelState()
        }
    }

    @JvmStatic
    fun toggleListPanel(): Boolean {
        val ime = imeRef?.get() ?: return false
        if (isListPanelOpen) {
            hideListPanel()
            return false
        }
        if (!OverlayPermissionHelper.canDrawOverlays(ime)) {
            OverlayPermissionHelper.requestOverlayPermission(ime)
            return false
        }
        showListPanel(ime)
        return isListPanelOpen
    }

    @JvmStatic
    fun toggleNavPad(): Boolean {
        // Wired in Phase 2 once FloatingNavPadView is added
        val ime = imeRef?.get() ?: return false
        if (!OverlayPermissionHelper.canDrawOverlays(ime)) {
            OverlayPermissionHelper.requestOverlayPermission(ime)
            return false
        }
        return false
    }

    @JvmStatic
    fun hideAll() {
        hideNavPadInternal()
        hideListPanelInternal()
        unregisterScreenOffReceiver()
        notifyStateChanged()
    }

    private fun showListPanel(ime: InputMethodService) {
        val wm = ime.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        hideListPanelInternal()

        val view = FloatingListPanelView(
            context = ime,
            onBulletClick = { useDot ->
                UniversalListEngine.toggleBullet(currentIc(), useDot)
                syncListPanelState()
            },
            onNumberedClick = {
                UniversalListEngine.toggleNumbered(currentIc())
                syncListPanelState()
            },
            onIndentClick = {
                UniversalListEngine.indent(currentIc())
                syncListPanelState()
            },
            onOutdentClick = {
                UniversalListEngine.outdent(currentIc())
                syncListPanelState()
            },
            onSmartEnterToggle = {
                val next = !UniversalListEngine.isSmartEnterEnabled(ime)
                UniversalListEngine.setSmartEnterEnabled(ime, next)
                syncListPanelState()
            }
        )

        val params = createOverlayParams(Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            y = computeListPanelY(ime)
        }

        try {
            wm.addView(view, params)
            listPanelView = view
            listPanelParams = params
            isListPanelOpen = true
            ensureScreenOffReceiver(ime)
            syncListPanelState()
            repositionAll()
            notifyStateChanged()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to add FloatingListPanelView", t)
            isListPanelOpen = false
            listPanelView = null
            listPanelParams = null
        }
    }

    private fun hideListPanel() {
        hideListPanelInternal()
        if (!isNavPadOpen) unregisterScreenOffReceiver()
        repositionAll()
        notifyStateChanged()
    }

    private fun hideListPanelInternal() {
        val view = listPanelView
        listPanelView = null
        listPanelParams = null
        isListPanelOpen = false
        if (view != null) {
            removeOverlayViewSafely(view)
        }
    }

    private fun hideNavPadInternal() {
        val view = navPadView
        navPadView = null
        navPadParams = null
        isNavPadOpen = false
        if (view != null) {
            removeOverlayViewSafely(view)
        }
    }

    private fun removeOverlayViewSafely(view: View) {
        val ctx = imeRef?.get() ?: view.context
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching {
            if (view.isAttachedToWindow) {
                wm.removeViewImmediate(view)
            }
        }.onFailure {
            Log.w(TAG, "Failed to remove overlay view", it)
        }
    }

    private fun repositionAll() {
        val ime = imeRef?.get() ?: return
        val wm = ime.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val listY = computeListPanelY(ime)

        listPanelView?.let { v ->
            val lp = listPanelParams
            if (lp != null && v.isAttachedToWindow && lp.y != listY) {
                lp.y = listY
                runCatching { wm.updateViewLayout(v, lp) }
            }
        }

        navPadView?.let { v ->
            val lp = navPadParams
            if (lp != null && v.isAttachedToWindow) {
                val navH = if (v.height > 0) v.height else dp(ime, 136)
                val baseTop = if (isListPanelOpen) listY else computeKeyboardTopY(ime)
                val navY = (baseTop - dp(ime, 8) - navH).coerceAtLeast(dp(ime, 32))
                if (lp.y != navY) {
                    lp.y = navY
                    runCatching { wm.updateViewLayout(v, lp) }
                }
            }
        }
    }

    private fun computeKeyboardTopY(ime: InputMethodService): Int {
        val anchor = anchorViewRef?.get()
        if (anchor != null && anchor.isAttachedToWindow && anchor.height > 0) {
            val loc = IntArray(2)
            anchor.getLocationOnScreen(loc)
            if (loc[1] > 0) return loc[1]
        }
        val screenH = ime.resources.displayMetrics.heightPixels
        return (screenH * 0.62f).toInt()
    }

    private fun computeListPanelY(ime: InputMethodService): Int {
        val keyboardTop = computeKeyboardTopY(ime)
        val panelH = listPanelView?.height?.takeIf { it > 0 } ?: dp(ime, 44)
        return (keyboardTop - dp(ime, 8) - panelH).coerceAtLeast(dp(ime, 32))
    }

    private fun createOverlayParams(gravityFlags: Int): WindowManager.LayoutParams {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = gravityFlags
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.fitInsetsTypes = 0
        }
        return lp
    }

    private fun syncListPanelState() {
        val ime = imeRef?.get() ?: return
        val panel = listPanelView ?: return
        val type = UniversalListEngine.detectActiveListType(currentIc())
        val smartEnter = UniversalListEngine.isSmartEnterEnabled(ime)
        panel.updateState(type, smartEnter)
    }

    private fun currentIc(): InputConnection? = imeRef?.get()?.currentInputConnection

    private fun ensureScreenOffReceiver(context: Context) {
        if (screenOffReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    hideAll()
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenOffReceiver = receiver
        }
    }

    private fun unregisterScreenOffReceiver() {
        val receiver = screenOffReceiver ?: return
        screenOffReceiver = null
        val ctx = imeRef?.get()?.applicationContext ?: return
        runCatching { ctx.unregisterReceiver(receiver) }
    }

    private fun detachAnchorListener() {
        val view = anchorViewRef?.get()
        val listener = anchorLayoutListener
        if (view != null && listener != null) {
            view.removeOnLayoutChangeListener(listener)
        }
        anchorLayoutListener = null
    }

    private fun notifyStateChanged() {
        onStateChangedListener?.invoke(isListPanelOpen, isNavPadOpen)
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
