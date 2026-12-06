package io.github.soulteary.farpad

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

import java.util.Locale

class MainActivity : Activity(), DisplayManager.DisplayListener {
    companion object {
        private const val INK = 0xff162f32.toInt()
        private const val MUTED = 0xff4c6465.toInt()
        private const val ACCENT = 0xff176659.toInt()
        private const val PAPER = 0xfff3f6f4.toInt()
        private const val SURFACE = 0xffffffff.toInt()
        private const val POINTER_ACCELERATION = "pointer_acceleration"
        private const val POINTER_SPEED = "pointer_speed_percent"
        private const val POINTER_STRENGTH = "pointer_strength_percent"
        private const val SCROLL_SPEED = "scroll_speed_percent"
        private const val NATURAL_SCROLLING = "natural_scrolling"
        private const val SCROLL_INERTIA = "scroll_inertia_percent"

        @JvmStatic
        @JvmName("screen")
        internal fun screen(display: Display): DisplaySelection.Screen {
            val product = if (Build.VERSION.SDK_INT >= 31) {
                val info = display.deviceProductInfo
                val manufacturer = info?.manufacturerPnpId
                val productId = info?.productId
                if (manufacturer != null && productId != null) "$manufacturer/$productId" else null
            } else null
            return DisplaySelection.Screen(display.displayId, display.name, product)
        }
    }

    private lateinit var displays: DisplayManager
    private var selected = Display.INVALID_DISPLAY
    private lateinit var displaySettings: SharedPreferences
    private var hadSavedTarget = false
    private lateinit var selection: DisplaySelection
    private var allowFirstSingle = true
    private var restoredConfirmation = DisplaySelection.NONE
    private val remoteSize = Point()
    private var remoteRotation = 0
    private var active = false
    private var resumed = false
    private var recoveryDisplay = Display.INVALID_DISPLAY
    private var recoveryChecks = 0
    private val checkDesktop = Runnable(::checkDesktopRecovery)
    private var bound: DeskService? = null
    private var bindingService: DeskService? = null
    private var cursorBinding: CursorBinding? = null
    private val retryCursor = Runnable(::refresh)
    private lateinit var pad: TouchpadView
    private lateinit var device: Button
    private lateinit var launch: Button
    private lateinit var resolution: Button
    private lateinit var access: Button
    private lateinit var send: Button
    private lateinit var erase: Button
    private lateinit var enter: Button
    private lateinit var status: TextView
    private lateinit var connectionTitle: TextView
    private lateinit var connectionDetails: LinearLayout
    private lateinit var displayControls: LinearLayout
    private lateinit var connectionToggle: Button
    private var connectionExpanded: Boolean? = null
    private lateinit var draft: EditText
    private var imeVisible = false
    private var keyboardRequested = false
    private lateinit var pointerSettings: SharedPreferences
    private var chooser: AlertDialog? = null
    private var modeChooser: AlertDialog? = null
    private var tuningDialog: AlertDialog? = null
    private var modeSession: ExternalModes.Session? = null
    private val serviceChanged = Runnable(::refresh)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        displays = getSystemService(DisplayManager::class.java)
        displaySettings = getSharedPreferences("display_selection", MODE_PRIVATE)
        hadSavedTarget = displaySettings.contains("name")
        if (state != null) {
            // Older versions saved only a runtime display ID, which may now refer to another screen.
            allowFirstSingle = state.getBoolean("autoSelect", true) &&
                state.getInt("display", Display.INVALID_DISPLAY) == Display.INVALID_DISPLAY
            restoredConfirmation = state.getInt("confirmedDisplay", DisplaySelection.NONE)
            modeSession = lastNonConfigurationInstance as ExternalModes.Session?
            if (state.containsKey("connectionExpanded")) connectionExpanded = state.getBoolean("connectionExpanded")
        }
        window.statusBarColor = PAPER
        window.navigationBarColor = PAPER
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val resumeTyping = state?.getBoolean("typing") == true
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            (if (resumeTyping) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
             else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN))

        val controllerPage = column(0)
        controllerPage.setBackgroundColor(PAPER)
        setContentView(controllerPage)
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        controllerPage.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val page = column(0)
        page.setPadding(dp(16), dp(12), dp(16), dp(16))
        page.isFocusableInTouchMode = true
        scroll.addView(page)
        val heading = row(page)
        heading.gravity = Gravity.CENTER_VERTICAL
        val icon = ImageView(this)
        icon.setImageResource(applicationInfo.icon)
        icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val iconSize = LinearLayout.LayoutParams(dp(34), dp(34))
        iconSize.rightMargin = dp(8)
        heading.addView(icon, iconSize)
        val headingText = text(getString(R.string.app_name), 26, INK, true)
        headingText.isAccessibilityHeading = true
        heading.addView(headingText)
        val connection = card(page)
        val summary = row(connection)
        summary.gravity = Gravity.CENTER_VERTICAL
        val info = column(0)
        summary.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        connectionTitle = text("", 16, INK, true)
        info.addView(connectionTitle)
        status = text("", 14, MUTED, false)
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        info.addView(status)
        connectionToggle = button("连接设置") {
            val expanded = connectionDetails.visibility != View.VISIBLE
            connectionExpanded = expanded
            showConnectionDetails(expanded)
        }
        summary.addView(connectionToggle)
        connectionDetails = column(0)
        connection.addView(connectionDetails, full())
        displayControls = row(connectionDetails)
        device = button("选择显示器") { chooseDisplay() }
        addButton(displayControls, device)
        resolution = button("外屏分辨率") { chooseResolution() }
        addButton(displayControls, resolution)
        val setup = row(connectionDetails)
        addButton(setup, button("投屏设置") { openSettings(Settings.ACTION_CAST_SETTINGS) })
        access = button("启用控制") { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        addButton(setup, access)

        pad = TouchpadView(this, object : TouchpadView.Listener {
            private var dragOwner: DeskService? = null
            private var scrollOwner: DeskService? = null

            override fun move(dx: Float, dy: Float) {
                controller()?.move(dx * gain(), dy * gain())
            }

            override fun click() {
                if (controller()?.click() == false) message("外屏未接收点击，请重试")
            }

            override fun beginDrag(): Boolean {
                val service = controller()
                if (service != null && service.beginDrag()) {
                    dragOwner = service
                    return true
                }
                message("外屏未接收长按，请重试")
                return false
            }

            override fun dragBy(dx: Float, dy: Float) {
                dragOwner?.dragBy(dx * gain(), dy * gain())
            }

            override fun endDrag(cancelled: Boolean) {
                dragOwner?.endDrag(cancelled)
                dragOwner = null
            }

            override fun beginScroll(reportFailure: Boolean): Boolean {
                val service = controller()
                if (service != null && service.beginScroll()) {
                    scrollOwner = service
                    return true
                }
                if (reportFailure) message("请将指针移到可滚动区域")
                return false
            }

            override fun scrollBy(dy: Float) {
                scrollOwner?.scrollBy(dy * gain())
            }

            override fun endScroll() {
                scrollOwner?.endScroll(false)
                scrollOwner = null
            }

            override fun interruptScroll() {
                // A completed handset gesture may still be draining its last external stroke.
                (scrollOwner ?: bound)?.interruptScroll()
                scrollOwner = null
            }

            override fun hasPendingScrollMotion() = bound?.hasPendingScrollMotion() == true
        })
        pointerSettings = getSharedPreferences("touchpad", MODE_PRIVATE)
        pad.setPointerAccelerationEnabled(pointerSettings.getBoolean(POINTER_ACCELERATION, true))
        applyPointerTuning()
        applyScrollTuning()
        applyScrollInertia()
        val padHeight = (resources.configuration.screenHeightDp * 42 / 100).coerceIn(160, 360)
        val padSize = LinearLayout.LayoutParams(-1, dp(padHeight), 1f)
        padSize.topMargin = dp(12)
        page.addView(pad, padSize)
        val deskTools = row(page)
        deskTools.setPadding(0, dp(10), 0, 0)
        launch = button("打开外屏桌面") { openDesktop() }
        styleAction(launch, true)
        addButton(deskTools, launch)
        val tuning = button("指针与滚动") {
            pad.resetGesture()
            showPointerSettings()
        }
        styleAction(tuning, false)
        val tuningSize = LinearLayout.LayoutParams(0, -2, 1f)
        tuningSize.leftMargin = dp(8)
        deskTools.addView(tuning, tuningSize)

        // Keep the editor and its actions in one dock above the IME. Only the controls above it scroll.
        val keyboard = column(0)
        keyboard.setPadding(dp(16), dp(8), dp(16), dp(6))
        keyboard.setBackgroundColor(SURFACE)
        keyboard.elevation = dp(3).toFloat()
        val wide = resources.configuration.screenWidthDp >= 560
        if (wide) {
            keyboard.orientation = LinearLayout.HORIZONTAL
            keyboard.gravity = Gravity.CENTER_VERTICAL
        }
        controllerPage.addView(keyboard, full())
        draft = EditText(this).apply {
            hint = "在手机上输入文字"
            setSingleLine(false)
            maxLines = if (wide) 2 else 3
            textSize = 16f
            setTextColor(INK)
            setHintTextColor(MUTED)
            minHeight = dp(48)
            setPadding(dp(14), dp(6), dp(12), dp(6))
            background = background(0xffedf2ef.toInt(), 12)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        // A touch can reach the handset before its window regains IME focus from
        // the external editor. Preserve that request until the handset is ready.
        draft.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP && !imeVisible) {
                keyboardRequested = true
                draft.post(::showRequestedKeyboard)
            }
            false
        }
        draft.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEND) return@setOnEditorActionListener false
            sendText()
            true
        }
        keyboard.addView(draft, if (wide) LinearLayout.LayoutParams(0, -2, 1f) else full())
        val keys = LinearLayout(this)
        keys.isBaselineAligned = false
        keyboard.addView(keys, if (wide) LinearLayout.LayoutParams(-2, -2) else full())
        val hideIme = button("收起") {
            keyboardRequested = false
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(draft.windowToken, 0)
            page.requestFocus()
        }
        hideIme.contentDescription = "收起键盘并返回触控板"
        hideIme.visibility = View.GONE
        erase = button("退格") { editKey(false) }
        enter = button("回车") { editKey(true) }
        send = button("发送") { sendText() }
        styleAction(send, true)
        if (!wide) keys.setPadding(0, dp(4), 0, 0)
        for (key in arrayOf(hideIme, erase, enter, send)) {
            if (wide) keys.addView(key, LinearLayout.LayoutParams(-2, -2))
            else addButton(keys, key)
        }
        if (state != null) {
            draft.setText(state.getCharSequence("draft", ""))
            val end = draft.length()
            val start = state.getInt("selectionStart", end).coerceIn(0, end)
            val stop = state.getInt("selectionEnd", end).coerceIn(0, end)
            draft.setSelection(start, stop)
            if (state.getBoolean("editorFocused")) draft.requestFocus()
            if (state.getBoolean("pointerSettingsOpen")) showPointerSettings()
        }
        controllerPage.viewTreeObserver.addOnGlobalLayoutListener {
            val insets = controllerPage.rootWindowInsets ?: return@addOnGlobalLayoutListener
            val shown = insets.isVisible(WindowInsets.Type.ime())
            if (shown == imeVisible) return@addOnGlobalLayoutListener
            imeVisible = shown
            hideIme.visibility = if (shown) View.VISIBLE else View.GONE
            // Cap multiline drafts when the keyboard takes most of a landscape or split window.
            draft.maxLines = if (shown || wide) 2 else 3
            if (!shown) scroll.post { scroll.scrollTo(0, pad.top) }
        }
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && keyboardRequested && ::draft.isInitialized) draft.post(::showRequestedKeyboard)
    }

    private fun showRequestedKeyboard() {
        if (!keyboardRequested || !hasWindowFocus()) return
        keyboardRequested = false
        if (active && draft.isEnabled && draft.hasFocus()) {
            draft.windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }

    override fun onStart() {
        super.onStart()
        val confirmation = if (::selection.isInitialized) selection.confirmedId else restoredConfirmation
        selection = DisplaySelection(displaySettings.getString("name", null),
            displaySettings.getString("product", null), displaySettings.getBoolean("ambiguous", false))
        if (modeSession?.stillConnectedTo(confirmation) == true) selection.confirmedId = confirmation
        active = true
        displays.registerDisplayListener(this, null)
        DeskService.addStateListener(serviceChanged)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refresh()
    }

    override fun onPause() {
        resumed = false
        if (onHandset()) DesktopRecovery.current.selectedForRestore(null)
        if (onHandset() && DesktopRecovery.current.waiting()) {
            // Removing an external task can pause/resume this still-visible activity for one frame.
            pad.removeCallbacks(checkDesktop)
            recoveryDisplay = Display.INVALID_DISPLAY
            Log.i("FarPad", "Reconnect suspended while controller paused")
        }
        super.onPause()
    }

    override fun onStop() {
        active = false
        if (onHandset() && DesktopRecovery.current.waiting() && !isChangingConfigurations) {
            Log.i("FarPad", "Reconnect cancelled: controller stopped")
            finishDesktopRecovery(false)
        }
        resetCursorBinding()
        keyboardRequested = false
        displays.unregisterDisplayListener(this)
        DeskService.removeStateListener(serviceChanged)
        chooser?.dismiss()
        modeChooser?.dismiss()
        pad.resetGesture()
        bound?.unbindDisplay()
        bound = null
        super.onStop()
    }

    override fun onDestroy() {
        tuningDialog?.dismiss()
        super.onDestroy()
    }

    override fun onRetainNonConfigurationInstance(): Any? = modeSession

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("pointerSettingsOpen", tuningDialog?.isShowing == true)
        state.putInt("display", selected)
        state.putInt("confirmedDisplay", if (::selection.isInitialized) selection.confirmedId else DisplaySelection.NONE)
        state.putBoolean("autoSelect", allowFirstSingle)
        connectionExpanded?.let { state.putBoolean("connectionExpanded", it) }
        state.putCharSequence("draft", draft.text.toString())
        state.putInt("selectionStart", draft.selectionStart)
        state.putInt("selectionEnd", draft.selectionEnd)
        state.putBoolean("editorFocused", draft.hasFocus())
        state.putBoolean("typing", imeVisible && draft.hasFocus())
    }

    override fun onDisplayAdded(id: Int) = refresh()
    override fun onDisplayChanged(id: Int) = refresh()
    override fun onDisplayRemoved(id: Int) {
        if (active && onHandset() && DesktopRecovery.current.lost(id)) {
            DesktopRecoveryWindows.reset()
            Log.i("FarPad", "Desktop visible at disconnect, display " + id)
        }
        chooser?.dismiss()
        if (id == selected) {
            resetCursorBinding()
            selected = Display.INVALID_DISPLAY
            selection.confirmedId = DisplaySelection.NONE
            pad.resetGesture()
            modeChooser?.dismiss()
        }
        refresh()
    }

    private fun candidates(): List<DisplaySelection.Screen> =
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { DeskService.eligible(it) }
            .map { screen(it) }

    private fun rememberSelection() {
        if (selection.name != displaySettings.getString("name", null) ||
            selection.product != displaySettings.getString("product", null) ||
            selection.ambiguous != displaySettings.getBoolean("ambiguous", false)
        ) {
            displaySettings.edit().putString("name", selection.name).putString("product", selection.product)
                .putBoolean("ambiguous", selection.ambiguous).apply()
        }
    }

    private fun onHandset() = display?.displayId == Display.DEFAULT_DISPLAY

    private fun resetCursorBinding() {
        pad.removeCallbacks(retryCursor)
        cursorBinding = null
        bindingService = null
    }

    private fun bindCursor(service: DeskService, displayId: Int): Boolean {
        if (service.getTargetDisplayId() == displayId) return true
        val binding = cursorBinding ?: CursorBinding().also { cursorBinding = it }
        bindingService = service
        if (binding.due(SystemClock.uptimeMillis())) {
            val result = service.bindDisplay(displayId)
            if (result == CursorBinding.Result.READY) {
                resetCursorBinding()
                return true
            }
            val delay = binding.failed(result, SystemClock.uptimeMillis())
            pad.removeCallbacks(retryCursor)
            if (delay > 0) pad.postDelayed(retryCursor, delay.toLong())
        }
        return false
    }

    private fun refresh() {
        if (!active) return
        val handset = onHandset()
        val options = candidates()
        val next = if (handset) selection.resolve(options, allowFirstSingle) else Display.INVALID_DISPLAY
        if (next != selected) pad.resetGesture()
        selected = next
        if (handset) rememberSelection()
        val target = if (next == Display.INVALID_DISPLAY) null else displays.getDisplay(next)
        val service = DeskService.get()
        val session = if (handset) ExternalModes.select(this, target) else null
        if (modeSession !== session || (bindingService != null && bindingService !== service)) resetCursorBinding()
        if (modeSession !== session) modeChooser?.dismiss()
        modeSession = session
        resolution.isEnabled = session != null
        var ready = false
        if (target != null && handset) {
            val size = Point()
            target.getRealSize(size)
            val rotation = target.rotation
            if (bound?.getTargetDisplayId() == selected && (size != remoteSize || rotation != remoteRotation)) {
                // The control under the cursor can move while a tap or long press is pending.
                pad.resetGesture()
            }
            remoteSize.set(size.x, size.y)
            remoteRotation = rotation
            if (service != null) ready = bindCursor(service, selected)
        } else {
            bound?.unbindDisplay()
        }
        if (bound != null && (!ready || service !== bound)) pad.resetGesture()
        bound = if (ready) service else null
        connectionTitle.text = when {
            target != null -> target.name + " · " + selected
            options.isEmpty() -> "等待外部显示器"
            else -> "选择外部显示器"
        }
        device.text = if (target == null) "选择显示器" else "切换显示器"
        device.isEnabled = options.isNotEmpty() && handset
        displayControls.visibility = if (options.isEmpty()) View.GONE else View.VISIBLE
        var detail = when {
            !handset -> "请在手机主屏打开控制台"
            options.isEmpty() -> "连接支持独立显示的外屏，或打开投屏设置"
            target == null && selection.ambiguous -> "请手动确认要操作的外部显示器"
            target == null && selection.name != null -> "等待 " + selection.name + " 重连，也可手动选择其他显示器"
            target == null -> "选择要操作的外部显示器"
            service == null -> getString(R.string.enable_input_service, getString(R.string.service_name))
            !ready -> checkNotNull(cursorBinding).message()
            else -> "已连接"
        }
        if (target != null && handset) {
            val actual = target.mode
            detail += (if (ready) " · " else "\n") + "当前 " + modeLabel(actual)
            val requested = requestedMode(target)
            if (requested != null && actual.modeId != requested.modeId) {
                detail += "\n首选 " + modeLabel(requested)
                if (!ready) detail += "，可打开外屏桌面以应用请求"
            }
        }
        if (!detail.contentEquals(status.text)) status.text = detail
        showConnectionDetails(connectionExpanded ?: !ready)
        access.text = if (service == null) "启用控制" else "无障碍设置"
        launch.isEnabled = target != null && handset
        pad.isEnabled = ready
        pad.alpha = if (ready) 1f else .82f
        draft.isEnabled = ready
        send.isEnabled = ready
        erase.isEnabled = ready
        enter.isEnabled = ready
        if (resumed && handset && hadSavedTarget) {
            val restore = if (!selection.ambiguous && target != null && DeskService.eligible(target)) screen(target) else null
            DesktopRecovery.current.selectedForRestore(restore)
        }
        if (resumed && handset && DesktopRecovery.current.waiting()) scheduleDesktopRecovery(target)
    }

    private fun tuningPercent(key: String, min: Int, max: Int): Int {
        val fallback = if (key == SCROLL_SPEED) ScrollTuning.DEFAULT_PERCENT else PointerAcceleration.DEFAULT_PERCENT
        val value = pointerSettings.getInt(key, fallback).coerceIn(min, max)
        return min + Math.round((value - min) / PointerAcceleration.STEP_PERCENT.toFloat()) * PointerAcceleration.STEP_PERCENT
    }

    private fun applyPointerTuning() {
        pad.setPointerTuning(tuningPercent(POINTER_SPEED, PointerAcceleration.MIN_SPEED_PERCENT, PointerAcceleration.MAX_SPEED_PERCENT),
            tuningPercent(POINTER_STRENGTH, PointerAcceleration.MIN_STRENGTH_PERCENT, PointerAcceleration.MAX_STRENGTH_PERCENT))
    }

    private fun applyScrollTuning() {
        pad.setScrollTuning(tuningPercent(SCROLL_SPEED, ScrollTuning.MIN_PERCENT, ScrollTuning.MAX_PERCENT),
            pointerSettings.getBoolean(NATURAL_SCROLLING, true))
    }

    private fun applyScrollInertia() {
        pad.setScrollInertia(tuningPercent(SCROLL_INERTIA, ScrollMomentum.MIN_PERCENT, ScrollMomentum.MAX_PERCENT))
    }

    private fun showPointerSettings() {
        val scroll = ScrollView(this)
        val form = column(12)
        scroll.addView(form)
        val pointer = tuningGroup(form, "指针")
        val speed = addTuningSlider(pointer, "指针速度", POINTER_SPEED,
            PointerAcceleration.MIN_SPEED_PERCENT, PointerAcceleration.MAX_SPEED_PERCENT, ::applyPointerTuning)
        val acceleration = tuningSwitch(pointer, "指针加速", POINTER_ACCELERATION)
        val strengthControl = column(0)
        pointer.addView(strengthControl, full())
        val strength = addTuningSlider(strengthControl, "加速强度", POINTER_STRENGTH,
            PointerAcceleration.MIN_STRENGTH_PERCENT, PointerAcceleration.MAX_STRENGTH_PERCENT, ::applyPointerTuning)
        val strengthHelp = text("开启指针加速后可调整强度", 14, MUTED, false)
        strengthHelp.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        pointer.addView(strengthHelp)
        fun updateStrength() {
            val enabled = acceleration.isChecked
            strength.isEnabled = enabled
            strengthControl.alpha = if (enabled) 1f else .55f
            strengthHelp.visibility = if (enabled) View.GONE else View.VISIBLE
        }
        updateStrength()
        acceleration.setOnCheckedChangeListener { _, checked ->
            pad.resetGesture()
            pad.setPointerAccelerationEnabled(checked)
            pointerSettings.edit().putBoolean(POINTER_ACCELERATION, checked).apply()
            updateStrength()
        }

        val scrolling = tuningGroup(form, "双指滚动")
        val scrollSpeed = addTuningSlider(scrolling, "滚动速度", SCROLL_SPEED,
            ScrollTuning.MIN_PERCENT, ScrollTuning.MAX_PERCENT, ::applyScrollTuning)
        val inertia = addTuningSlider(scrolling, "惯性强度", SCROLL_INERTIA,
            ScrollMomentum.MIN_PERCENT, ScrollMomentum.MAX_PERCENT, ::applyScrollInertia)
        scrolling.addView(text("快速滑动后松手可继续滚动，0% 时松手即停", 14, MUTED, false))
        val natural = tuningSwitch(scrolling, "自然滚动", NATURAL_SCROLLING)
        val direction = text(scrollDirection(natural.isChecked), 14, MUTED, false)
        direction.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        scrolling.addView(direction)
        natural.setOnCheckedChangeListener { _, checked ->
            direction.text = scrollDirection(checked)
            if (checked != pointerSettings.getBoolean(NATURAL_SCROLLING, true)) {
                pointerSettings.edit().putBoolean(NATURAL_SCROLLING, checked).apply()
                applyScrollTuning()
            }
        }

        val dialog = AlertDialog.Builder(this).setTitle("指针与滚动").setView(scroll)
            .setNeutralButton("恢复默认", null).setPositiveButton("完成", null).create()
        tuningDialog = dialog
        dialog.setOnDismissListener {
            if (tuningDialog === dialog) tuningDialog = null
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ACCENT)
        val reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        reset.setTextColor(MUTED)
        reset.setOnClickListener {
            pointerSettings.edit().putInt(POINTER_SPEED, PointerAcceleration.DEFAULT_PERCENT)
                .putInt(POINTER_STRENGTH, PointerAcceleration.DEFAULT_PERCENT)
                .putInt(SCROLL_SPEED, ScrollTuning.DEFAULT_PERCENT)
                .putInt(SCROLL_INERTIA, ScrollMomentum.DEFAULT_PERCENT)
                .putBoolean(NATURAL_SCROLLING, true).apply()
            speed.progress = (PointerAcceleration.DEFAULT_PERCENT - PointerAcceleration.MIN_SPEED_PERCENT) / PointerAcceleration.STEP_PERCENT
            strength.progress = (PointerAcceleration.DEFAULT_PERCENT - PointerAcceleration.MIN_STRENGTH_PERCENT) / PointerAcceleration.STEP_PERCENT
            scrollSpeed.progress = (ScrollTuning.DEFAULT_PERCENT - ScrollTuning.MIN_PERCENT) / PointerAcceleration.STEP_PERCENT
            inertia.progress = (ScrollMomentum.DEFAULT_PERCENT - ScrollMomentum.MIN_PERCENT) / PointerAcceleration.STEP_PERCENT
            natural.isChecked = true
            applyScrollInertia()
            applyPointerTuning()
            applyScrollTuning()
        }
    }

    private fun scrollDirection(natural: Boolean) =
        if (natural) "双指向上滑动时，外屏内容向上移动" else "双指向上滑动时，外屏内容向下移动"

    private fun tuningGroup(form: LinearLayout, title: String): LinearLayout {
        val group = column(14)
        group.background = background(PAPER, 16)
        val size = full()
        if (form.childCount > 0) size.topMargin = dp(10)
        form.addView(group, size)
        val heading = text(title, 15, ACCENT, true)
        heading.setPadding(0, 0, 0, dp(8))
        heading.isAccessibilityHeading = true
        group.addView(heading)
        return group
    }

    private fun tuningSwitch(group: LinearLayout, name: String, key: String): Switch {
        val toggle = Switch(this)
        toggle.text = name
        toggle.textSize = 16f
        toggle.setTextColor(INK)
        toggle.minimumHeight = dp(48)
        toggle.isChecked = pointerSettings.getBoolean(key, true)
        group.addView(toggle, full())
        return toggle
    }

    private fun addTuningSlider(
        group: LinearLayout, name: String, key: String, min: Int, max: Int, apply: () -> Unit
    ): SeekBar {
        val initial = tuningPercent(key, min, max)
        val labels = row(group)
        labels.gravity = Gravity.CENTER_VERTICAL
        // The seek bar announces both the visible label and the current percentage in one stop.
        labels.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        labels.addView(text(name, 16, INK, false), LinearLayout.LayoutParams(0, -2, 1f))
        val readout = text("$initial%", 15, ACCENT, true)
        readout.fontFeatureSettings = "tnum"
        readout.setPadding(dp(8), dp(2), dp(8), dp(2))
        readout.background = background(SURFACE, 8)
        labels.addView(readout)

        val slider = SeekBar(this)
        slider.minimumHeight = dp(48)
        slider.contentDescription = name
        slider.stateDescription = "$initial%"
        slider.max = (max - min) / PointerAcceleration.STEP_PERCENT
        slider.keyProgressIncrement = 1
        slider.progress = (initial - min) / PointerAcceleration.STEP_PERCENT
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, step: Int, fromUser: Boolean) {
                val value = min + step * PointerAcceleration.STEP_PERCENT
                readout.text = "$value%"
                bar.stateDescription = "$value%"
                if (fromUser) {
                    pointerSettings.edit().putInt(key, value).apply()
                    apply()
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        group.addView(slider, full())
        return slider
    }

    private fun chooseDisplay() {
        if (!active || !onHandset()) return
        val options = candidates()
        if (options.isEmpty()) {
            refresh()
            return
        }
        val names = options.map { it.name + " · 显示器 " + it.id }.toTypedArray()
        val current = options.indexOfLast { it.id == selected }
        chooser = AlertDialog.Builder(this).setTitle("选择外部显示器")
            .setSingleChoiceItems(names, current) { dialog, index ->
                dialog.dismiss()
                val choice = options[index]
                val live = displays.getDisplay(choice.id)
                if (active && onHandset() && live != null && DeskService.eligible(live)) {
                    val actual = screen(live)
                    if (choice.name == actual.name && choice.product == actual.product) {
                        resetCursorBinding()
                        if (actual.id != selected || DesktopRecovery.current.waiting()) finishDesktopRecovery(false)
                        selection.choose(actual)
                    }
                }
                refresh()
            }.setNegativeButton("取消", null).show()
    }

    private fun modeLabel(mode: Display.Mode) = String.format(Locale.ROOT, "%d × %d · %.2f Hz",
        mode.physicalWidth, mode.physicalHeight, mode.refreshRate)

    private fun requestedMode(target: Display): Display.Mode? {
        val requestedId = modeSession?.requestedModeId() ?: 0
        return if (requestedId == 0) null else target.supportedModes.firstOrNull { it.modeId == requestedId }
    }

    private fun chooseResolution() {
        refresh()
        val session = modeSession ?: return
        val target = displays.getDisplay(selected) ?: return
        if (!DeskService.eligible(target) || !onHandset()) return
        val current = target.mode
        val requested = requestedMode(target)
        val choices = target.supportedModes
        val names = Array(choices.size + 2) { "" }
        names[0] = "流畅优先（最高刷新率）"
        names[1] = "系统自动"
        var checked = if (session.isFluid()) 0 else 1
        for ((i, mode) in choices.withIndex()) {
            val applied = mode.modeId == current.modeId
            names[i + 2] = modeLabel(mode)
            if (applied) names[i + 2] += if (choices.size == 1) "（当前，仅此档位）" else "（当前）"
            if (requested != null && mode.modeId == requested.modeId) {
                if (!session.isFluid()) checked = i + 2
                if (!applied) names[i + 2] += "（首选，系统尚未采用）"
            }
        }
        val chooser = AlertDialog.Builder(this).setTitle("外屏分辨率")
            .setSingleChoiceItems(names, checked) { dialog, index ->
                dialog.dismiss()
                if (active && onHandset() && session === modeSession) {
                    val saved = if (index == 0) session.requestFluid()
                                else session.request(if (index == 1) null else choices[index - 2])
                    if (!saved) message("未能保存该档位，请重新选择")
                }
                refresh()
            }.setNegativeButton("取消", null).create()
        modeChooser = chooser
        chooser.setOnDismissListener { dialog ->
            if (modeChooser === dialog) modeChooser = null
        }
        chooser.show()
    }

    private fun controller(): DeskService? {
        val service = bound
        if (active && onHandset() && service != null && service === DeskService.get() &&
            selected != Display.INVALID_DISPLAY && service.getTargetDisplayId() == selected
        ) return service
        refresh()
        return null
    }

    private fun gain() = remoteSize.x.toFloat() / maxOf(1, pad.width)

    private fun sendText() {
        val value = draft.text.toString()
        if (value.isEmpty()) {
            message("请先输入文字")
            return
        }
        when (controller()?.insertText(value) ?: TextReplacement.UNAVAILABLE) {
            TextReplacement.APPLIED -> {
                draft.text.clear()
                getSystemService(InputMethodManager::class.java).restartInput(draft)
            }
            TextReplacement.TOO_LONG -> message("超出外屏输入框的长度限制，草稿已保留")
            else -> message("请先用触控板点选外屏中可编辑的文本框，再发送")
        }
    }

    private fun editKey(submit: Boolean) {
        val service = controller()
        if (service == null || !(if (submit) service.enter() else service.backspace())) {
            message("请先点选外屏中支持该操作的文本框")
        }
    }

    private fun finishDesktopRecovery(displayClear: Boolean): Boolean {
        pad.removeCallbacks(checkDesktop)
        recoveryDisplay = Display.INVALID_DISPLAY
        DesktopRecoveryWindows.reset()
        return DesktopRecovery.current.finish(displayClear)
    }

    private fun scheduleDesktopRecovery(target: Display?) {
        if (selection.ambiguous || (target == null && recoveryDisplay != Display.INVALID_DISPLAY)) {
            Log.i("FarPad", "Reconnect cancelled: ambiguous or target disappeared")
            finishDesktopRecovery(false)
            return
        }
        if (target == null) return
        if (!DesktopRecovery.current.reconnects(screen(target), selection.ambiguous)) {
            // DisplayManager may still return the old ID briefly while delivering its removal.
            return
        }
        if (recoveryDisplay == selected) return
        recoveryDisplay = selected
        recoveryChecks = 0
        Log.i("FarPad", "Reconnect checking windows on display " + selected)
        // Allow Android to restore any existing application windows onto the new display first.
        pad.postDelayed(checkDesktop, 700)
    }

    private fun checkDesktopRecovery() {
        refresh()
        if (!resumed) return
        if (!DesktopRecovery.current.waiting() || !onHandset() ||
            selected == Display.INVALID_DISPLAY || selected != recoveryDisplay ||
            !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked
        ) {
            Log.i("FarPad", "Reconnect cancelled: inactive target or device locked, display " + selected)
            finishDesktopRecovery(false)
            return
        }
        val windows = DesktopRecoveryWindows.inspect(DeskService.get(), selected)
        if (windows == DesktopRecoveryWindows.State.UNKNOWN && ++recoveryChecks < 4) {
            Log.i("FarPad", "Reconnect waiting for window evidence on display " + selected)
            pad.postDelayed(checkDesktop, 400)
            return
        }
        Log.i("FarPad", "Reconnect display " + selected + " window state " + windows)
        if (finishDesktopRecovery(windows == DesktopRecoveryWindows.State.CLEAR)) openDesktop()
    }

    private fun openDesktop() {
        if (!active || !onHandset() || selected == Display.INVALID_DISPLAY) return
        val target = displays.getDisplay(selected) ?: return
        if (!DeskService.eligible(target)) return
        if (DesktopRecovery.current.waiting()) finishDesktopRecovery(false)
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            message("系统未提供外屏应用桌面")
            return
        }
        val desk = Intent(this, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (!getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(this, selected, desk)) {
                message("系统限制了此显示器上的应用启动")
                return
            }
            val placement = ActivityOptions.makeBasic().setLaunchDisplayId(selected)
            startActivity(desk, placement.toBundle())
            DesktopRecovery.current.launched(screen(target))
        } catch (e: RuntimeException) {
            if (e !is SecurityException && e !is IllegalArgumentException && e !is ActivityNotFoundException) throw e
            message("无法在选中的显示器打开桌面")
            refresh()
        }
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (e: RuntimeException) {
            if (e !is ActivityNotFoundException && e !is SecurityException) throw e
            message(if (action == Settings.ACTION_CAST_SETTINGS) "请从系统设置中连接外部显示器" else "请从系统设置打开无障碍服务")
        }
    }

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int) = Math.round(value * resources.displayMetrics.density)

    private fun showConnectionDetails(expanded: Boolean) {
        connectionDetails.visibility = if (expanded) View.VISIBLE else View.GONE
        connectionToggle.text = if (expanded) "收起设置" else "连接设置"
        connectionToggle.stateDescription = if (expanded) "已展开" else "已折叠"
    }

    private fun styleAction(button: Button, primary: Boolean) {
        val normal = background(if (primary) ACCENT else SURFACE, 12)
        if (!primary) normal.setStroke(dp(1), 0xffc7d6d1.toInt())
        val states = StateListDrawable()
        states.addState(intArrayOf(-android.R.attr.state_enabled), background(0xffe5ebe8.toInt(), 12))
        states.addState(intArrayOf(), normal)
        button.background = RippleDrawable(ColorStateList.valueOf(0x28649686), states, null)
        button.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0xff566762.toInt(), if (primary) SURFACE else ACCENT)))
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun column(padding: Int): LinearLayout {
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        val p = dp(padding)
        layout.setPadding(p, p, p, p)
        return layout
    }

    private fun card(page: LinearLayout): LinearLayout {
        val block = column(12)
        block.background = background(SURFACE, 16)
        val size = full()
        size.topMargin = dp(12)
        page.addView(block, size)
        return block
    }

    private fun background(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun full() = LinearLayout.LayoutParams(-1, -2)

    private fun text(value: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        setTextColor(color)
        textSize = size.toFloat()
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun row(parent: LinearLayout): LinearLayout {
        val row = LinearLayout(this)
        row.isBaselineAligned = false
        parent.addView(row, full())
        return row
    }

    private fun button(name: String, action: View.OnClickListener) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = name
            textSize = 15f
            setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(0xff687772.toInt(), ACCENT)))
            minHeight = dp(48)
            minimumWidth = 0
            minWidth = 0
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener(action)
        }

    private fun addButton(row: LinearLayout, b: Button) {
        row.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
    }
}
