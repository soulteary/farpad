package io.github.soulteary.farpad;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.display.DeviceProductInfo;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static io.github.soulteary.farpad.PointerAcceleration.DEFAULT_PERCENT;
import static io.github.soulteary.farpad.PointerAcceleration.MAX_SPEED_PERCENT;
import static io.github.soulteary.farpad.PointerAcceleration.MAX_STRENGTH_PERCENT;
import static io.github.soulteary.farpad.PointerAcceleration.MIN_SPEED_PERCENT;
import static io.github.soulteary.farpad.PointerAcceleration.MIN_STRENGTH_PERCENT;
import static io.github.soulteary.farpad.PointerAcceleration.STEP_PERCENT;

public final class MainActivity extends Activity implements DisplayManager.DisplayListener {
    private static final int INK = 0xff162f32, MUTED = 0xff4c6465, ACCENT = 0xff176659;
    private static final int PAPER = 0xfff3f6f4, SURFACE = 0xffffffff;
    private static final String POINTER_ACCELERATION = "pointer_acceleration";
    private static final String POINTER_SPEED = "pointer_speed_percent";
    private static final String POINTER_STRENGTH = "pointer_strength_percent";
    private static final String SCROLL_SPEED = "scroll_speed_percent";
    private static final String NATURAL_SCROLLING = "natural_scrolling";
    private static final String SCROLL_INERTIA = "scroll_inertia_percent";
    private DisplayManager displays;
    private int selected = Display.INVALID_DISPLAY;
    private SharedPreferences displaySettings;
    private boolean hadSavedTarget;
    private DisplaySelection selection;
    private boolean allowFirstSingle = true;
    private int restoredConfirmation = DisplaySelection.NONE;
    private final Point remoteSize = new Point();
    private int remoteRotation;
    private boolean active;
    private boolean resumed;
    private int recoveryDisplay = Display.INVALID_DISPLAY;
    private int recoveryChecks;
    private final Runnable checkDesktop = this::checkDesktopRecovery;
    private DeskService bound;
    private DeskService bindingService;
    private CursorBinding cursorBinding;
    private final Runnable retryCursor = this::refresh;
    private TouchpadView pad;
    private Button device, launch, resolution, access, send, erase, enter;
    private TextView status, connectionTitle;
    private LinearLayout connectionDetails, displayControls;
    private Button connectionToggle;
    private Boolean connectionExpanded;
    private EditText draft;
    private boolean imeVisible;
    private boolean keyboardRequested;
    private SharedPreferences pointerSettings;
    private AlertDialog chooser, modeChooser, tuningDialog;
    private ExternalModes.Session modeSession;

    private final Runnable serviceChanged = this::refresh;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        displays = getSystemService(DisplayManager.class);
        displaySettings = getSharedPreferences("display_selection", MODE_PRIVATE);
        hadSavedTarget = displaySettings.contains("name");
        if (state != null) {
            // Older versions saved only a runtime display ID, which may now refer to another screen.
            allowFirstSingle = state.getBoolean("autoSelect", true)
                    && state.getInt("display", Display.INVALID_DISPLAY) == Display.INVALID_DISPLAY;
            restoredConfirmation = state.getInt("confirmedDisplay", DisplaySelection.NONE);
            modeSession = (ExternalModes.Session) getLastNonConfigurationInstance();
            if (state.containsKey("connectionExpanded")) connectionExpanded = state.getBoolean("connectionExpanded");
        }
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        boolean resumeTyping = state != null && state.getBoolean("typing");
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (resumeTyping ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN));

        LinearLayout controllerPage = column(0);
        controllerPage.setBackgroundColor(PAPER);
        setContentView(controllerPage);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        controllerPage.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout page = column(0);
        page.setPadding(dp(16), dp(12), dp(16), dp(16));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        LinearLayout heading = row(page);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(getApplicationInfo().icon);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(34), dp(34));
        iconSize.rightMargin = dp(8);
        heading.addView(icon, iconSize);
        TextView headingText = text(getString(R.string.app_name), 26, INK, true);
        headingText.setAccessibilityHeading(true);
        heading.addView(headingText);
        LinearLayout connection = card(page);
        LinearLayout summary = row(connection);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout info = column(0);
        summary.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        connectionTitle = text("", 16, INK, true);
        info.addView(connectionTitle);
        status = text("", 14, MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(status);
        connectionToggle = button("连接设置", v -> {
            connectionExpanded = connectionDetails.getVisibility() != View.VISIBLE;
            showConnectionDetails(connectionExpanded);
        });
        summary.addView(connectionToggle);
        connectionDetails = column(0);
        connection.addView(connectionDetails, full());
        displayControls = row(connectionDetails);
        device = button("选择显示器", v -> chooseDisplay());
        addButton(displayControls, device);
        resolution = button("外屏分辨率", v -> chooseResolution());
        addButton(displayControls, resolution);
        LinearLayout setup = row(connectionDetails);
        addButton(setup, button("投屏设置", v -> openSettings(Settings.ACTION_CAST_SETTINGS)));
        access = button("启用控制", v -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        addButton(setup, access);

        pad = new TouchpadView(this, new TouchpadView.Listener() {
            private DeskService dragOwner;
            private DeskService scrollOwner;

            @Override public void move(float dx, float dy) {
                DeskService service = controller();
                if (service != null) service.move(dx * gain(), dy * gain());
            }
            @Override public void click() {
                DeskService service = controller();
                if (service != null && !service.click()) message("外屏未接收点击，请重试");
            }
            @Override public boolean beginDrag() {
                DeskService service = controller();
                if (service != null && service.beginDrag()) {
                    dragOwner = service;
                    return true;
                }
                message("外屏未接收长按，请重试");
                return false;
            }
            @Override public void dragBy(float dx, float dy) {
                if (dragOwner != null) dragOwner.dragBy(dx * gain(), dy * gain());
            }
            @Override public void endDrag(boolean cancelled) {
                if (dragOwner != null) dragOwner.endDrag(cancelled);
                dragOwner = null;
            }
            @Override public boolean beginScroll(boolean reportFailure) {
                DeskService service = controller();
                if (service != null && service.beginScroll()) {
                    scrollOwner = service;
                    return true;
                }
                if (reportFailure) message("请将指针移到可滚动区域");
                return false;
            }
            @Override public void scrollBy(float dy) {
                if (scrollOwner != null) scrollOwner.scrollBy(dy * gain());
            }
            @Override public void endScroll() {
                if (scrollOwner != null) scrollOwner.endScroll(false);
                scrollOwner = null;
            }
            @Override public void interruptScroll() {
                // A completed handset gesture may still be draining its last external stroke.
                DeskService service = scrollOwner != null ? scrollOwner : bound;
                if (service != null) service.interruptScroll();
                scrollOwner = null;
            }
            @Override public boolean hasPendingScrollMotion() {
                return bound != null && bound.hasPendingScrollMotion();
            }
        });
        pointerSettings = getSharedPreferences("touchpad", MODE_PRIVATE);
        pad.setPointerAccelerationEnabled(pointerSettings.getBoolean(POINTER_ACCELERATION, true));
        applyPointerTuning();
        applyScrollTuning();
        applyScrollInertia();
        int padHeight = Math.max(160, Math.min(360, getResources().getConfiguration().screenHeightDp * 42 / 100));
        LinearLayout.LayoutParams padSize = new LinearLayout.LayoutParams(-1, dp(padHeight), 1f);
        padSize.topMargin = dp(12);
        page.addView(pad, padSize);
        LinearLayout deskTools = row(page);
        deskTools.setPadding(0, dp(10), 0, 0);
        launch = button("打开外屏桌面", v -> openDesktop());
        styleAction(launch, true);
        addButton(deskTools, launch);
        Button tuning = button("指针与滚动", v -> {
            pad.resetGesture();
            showPointerSettings();
        });
        styleAction(tuning, false);
        LinearLayout.LayoutParams tuningSize = new LinearLayout.LayoutParams(0, -2, 1f);
        tuningSize.leftMargin = dp(8);
        deskTools.addView(tuning, tuningSize);

        // Keep the editor and its actions in one dock above the IME. Only the controls above it scroll.
        LinearLayout keyboard = column(0);
        keyboard.setPadding(dp(16), dp(8), dp(16), dp(6));
        keyboard.setBackgroundColor(SURFACE);
        keyboard.setElevation(dp(3));
        boolean wide = getResources().getConfiguration().screenWidthDp >= 560;
        if (wide) {
            keyboard.setOrientation(LinearLayout.HORIZONTAL);
            keyboard.setGravity(Gravity.CENTER_VERTICAL);
        }
        controllerPage.addView(keyboard, full());
        draft = new EditText(this);
        draft.setHint("在手机上输入文字");
        draft.setSingleLine(false);
        draft.setMaxLines(wide ? 2 : 3);
        draft.setTextSize(16);
        draft.setTextColor(INK);
        draft.setHintTextColor(MUTED);
        draft.setMinHeight(dp(48));
        draft.setPadding(dp(14), dp(6), dp(12), dp(6));
        draft.setBackground(background(0xffedf2ef, 12));
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        draft.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        draft.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        // A touch can reach the handset before its window regains IME focus from
        // the external editor. Preserve that request until the handset is ready.
        draft.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP && !imeVisible) {
                keyboardRequested = true;
                draft.post(this::showRequestedKeyboard);
            }
            return false;
        });
        draft.setOnEditorActionListener((field, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEND) return false;
            sendText();
            return true;
        });
        keyboard.addView(draft, wide ? new LinearLayout.LayoutParams(0, -2, 1f) : full());
        LinearLayout keys = new LinearLayout(this);
        keys.setBaselineAligned(false);
        keyboard.addView(keys, wide ? new LinearLayout.LayoutParams(-2, -2) : full());
        Button hideIme = button("收起", v -> {
            keyboardRequested = false;
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(draft.getWindowToken(), 0);
            page.requestFocus();
        });
        hideIme.setContentDescription("收起键盘并返回触控板");
        hideIme.setVisibility(View.GONE);
        erase = button("退格", v -> editKey(false));
        enter = button("回车", v -> editKey(true));
        send = button("发送", v -> sendText());
        styleAction(send, true);
        if (!wide) keys.setPadding(0, dp(4), 0, 0);
        for (Button key : new Button[]{hideIme, erase, enter, send}) {
            if (wide) keys.addView(key, new LinearLayout.LayoutParams(-2, -2));
            else addButton(keys, key);
        }
        if (state != null) {
            draft.setText(state.getCharSequence("draft", ""));
            int end = draft.length();
            int start = Math.max(0, Math.min(end, state.getInt("selectionStart", end)));
            int stop = Math.max(0, Math.min(end, state.getInt("selectionEnd", end)));
            draft.setSelection(start, stop);
            if (state.getBoolean("editorFocused")) draft.requestFocus();
            if (state.getBoolean("pointerSettingsOpen")) showPointerSettings();
        }
        controllerPage.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            WindowInsets insets = controllerPage.getRootWindowInsets();
            if (insets == null) return;
            boolean shown = insets.isVisible(WindowInsets.Type.ime());
            if (shown == imeVisible) return;
            imeVisible = shown;
            hideIme.setVisibility(shown ? View.VISIBLE : View.GONE);
            // Cap multiline drafts when the keyboard takes most of a landscape or split window.
            draft.setMaxLines(shown ? 2 : (wide ? 2 : 3));
            if (!shown) scroll.post(() -> scroll.scrollTo(0, pad.getTop()));
        });
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && keyboardRequested && draft != null) draft.post(this::showRequestedKeyboard);
    }

    private void showRequestedKeyboard() {
        if (!keyboardRequested || !hasWindowFocus()) return;
        keyboardRequested = false;
        if (active && draft.isEnabled() && draft.hasFocus() && draft.getWindowInsetsController() != null) {
            draft.getWindowInsetsController().show(WindowInsets.Type.ime());
        }
    }

    @Override protected void onStart() {
        super.onStart();
        int confirmation = selection == null ? restoredConfirmation : selection.confirmedId;
        selection = new DisplaySelection(displaySettings.getString("name", null),
                displaySettings.getString("product", null), displaySettings.getBoolean("ambiguous", false));
        if (modeSession != null && modeSession.stillConnectedTo(confirmation)) selection.confirmedId = confirmation;
        active = true;
        displays.registerDisplayListener(this, null);
        DeskService.addStateListener(serviceChanged);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        if (onHandset()) DesktopRecovery.current.selectedForRestore(null);
        if (onHandset() && DesktopRecovery.current.waiting()) {
            // Removing an external task can pause/resume this still-visible activity for one frame.
            pad.removeCallbacks(checkDesktop);
            recoveryDisplay = Display.INVALID_DISPLAY;
            Log.i("FarPad", "Reconnect suspended while controller paused");
        }
        super.onPause();
    }

    @Override protected void onStop() {
        active = false;
        if (onHandset() && DesktopRecovery.current.waiting() && !isChangingConfigurations()) {
            Log.i("FarPad", "Reconnect cancelled: controller stopped");
            finishDesktopRecovery(false);
        }
        resetCursorBinding();
        keyboardRequested = false;
        displays.unregisterDisplayListener(this);
        DeskService.removeStateListener(serviceChanged);
        if (chooser != null) chooser.dismiss();
        if (modeChooser != null) modeChooser.dismiss();
        pad.resetGesture();
        if (bound != null) bound.unbindDisplay();
        bound = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (tuningDialog != null) tuningDialog.dismiss();
        super.onDestroy();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        return modeSession;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("pointerSettingsOpen", tuningDialog != null && tuningDialog.isShowing());
        state.putInt("display", selected);
        state.putInt("confirmedDisplay", selection == null ? DisplaySelection.NONE : selection.confirmedId);
        state.putBoolean("autoSelect", allowFirstSingle);
        if (connectionExpanded != null) state.putBoolean("connectionExpanded", connectionExpanded);
        state.putCharSequence("draft", draft.getText().toString());
        state.putInt("selectionStart", draft.getSelectionStart());
        state.putInt("selectionEnd", draft.getSelectionEnd());
        state.putBoolean("editorFocused", draft.hasFocus());
        state.putBoolean("typing", imeVisible && draft.hasFocus());
    }

    @Override public void onDisplayAdded(int id) { refresh(); }
    @Override public void onDisplayChanged(int id) { refresh(); }
    @Override public void onDisplayRemoved(int id) {
        if (active && onHandset() && DesktopRecovery.current.lost(id)) {
            DesktopRecoveryWindows.reset();
            Log.i("FarPad", "Desktop visible at disconnect, display " + id);
        }
        if (chooser != null) chooser.dismiss();
        if (id == selected) {
            resetCursorBinding();
            selected = Display.INVALID_DISPLAY;
            selection.confirmedId = DisplaySelection.NONE;
            pad.resetGesture();
            if (modeChooser != null) modeChooser.dismiss();
        }
        refresh();
    }

    static DisplaySelection.Screen screen(Display display) {
        String product = null;
        if (Build.VERSION.SDK_INT >= 31) {
            DeviceProductInfo info = display.getDeviceProductInfo();
            if (info != null && info.getManufacturerPnpId() != null && info.getProductId() != null) {
                product = info.getManufacturerPnpId() + "/" + info.getProductId();
            }
        }
        return new DisplaySelection.Screen(display.getDisplayId(), display.getName(), product);
    }

    private List<DisplaySelection.Screen> candidates() {
        List<DisplaySelection.Screen> result = new ArrayList<>();
        for (Display display : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (DeskService.eligible(display)) result.add(screen(display));
        }
        return result;
    }

    private void rememberSelection() {
        if (!Objects.equals(selection.name, displaySettings.getString("name", null))
                || !Objects.equals(selection.product, displaySettings.getString("product", null))
                || selection.ambiguous != displaySettings.getBoolean("ambiguous", false)) {
            displaySettings.edit().putString("name", selection.name).putString("product", selection.product)
                    .putBoolean("ambiguous", selection.ambiguous).apply();
        }
    }

    private boolean onHandset() {
        Display host = getDisplay();
        return host != null && host.getDisplayId() == Display.DEFAULT_DISPLAY;
    }

    private void resetCursorBinding() {
        pad.removeCallbacks(retryCursor);
        cursorBinding = null;
        bindingService = null;
    }

    private boolean bindCursor(DeskService service, int displayId) {
        if (service.getTargetDisplayId() == displayId) return true;
        if (cursorBinding == null) cursorBinding = new CursorBinding();
        bindingService = service;
        if (cursorBinding.due(SystemClock.uptimeMillis())) {
            CursorBinding.Result result = service.bindDisplay(displayId);
            if (result == CursorBinding.Result.READY) {
                resetCursorBinding();
                return true;
            }
            int delay = cursorBinding.failed(result, SystemClock.uptimeMillis());
            pad.removeCallbacks(retryCursor);
            if (delay > 0) pad.postDelayed(retryCursor, delay);
        }
        return false;
    }

    private void refresh() {
        if (!active) return;
        boolean handset = onHandset();
        List<DisplaySelection.Screen> options = candidates();
        int next = handset ? selection.resolve(options, allowFirstSingle) : Display.INVALID_DISPLAY;
        if (next != selected) pad.resetGesture();
        selected = next;
        if (handset) rememberSelection();
        Display target = next == Display.INVALID_DISPLAY ? null : displays.getDisplay(next);
        DeskService service = DeskService.get();
        ExternalModes.Session session = handset ? ExternalModes.select(this, target) : null;
        if (modeSession != session || (bindingService != null && bindingService != service)) resetCursorBinding();
        if (modeSession != session && modeChooser != null) modeChooser.dismiss();
        modeSession = session;
        resolution.setEnabled(modeSession != null);
        boolean ready = false;
        if (target != null && handset) {
            Point size = new Point();
            target.getRealSize(size);
            int rotation = target.getRotation();
            if (bound != null && bound.getTargetDisplayId() == selected
                    && (!size.equals(remoteSize) || rotation != remoteRotation)) {
                // The control under the cursor can move while a tap or long press is pending.
                pad.resetGesture();
            }
            remoteSize.set(size.x, size.y);
            remoteRotation = rotation;
            if (service != null) {
                ready = bindCursor(service, selected);
            }
        } else if (bound != null) {
            bound.unbindDisplay();
        }
        if (bound != null && (!ready || service != bound)) pad.resetGesture();
        bound = ready ? service : null;
        connectionTitle.setText(target == null ? (options.isEmpty() ? "等待外部显示器" : "选择外部显示器")
                : target.getName() + " · " + selected);
        device.setText(target == null ? "选择显示器" : "切换显示器");
        device.setEnabled(!options.isEmpty() && handset);
        displayControls.setVisibility(options.isEmpty() ? View.GONE : View.VISIBLE);
        String detail;
        if (!handset) detail = "请在手机主屏打开控制台";
        else if (options.isEmpty()) detail = "连接支持独立显示的外屏，或打开投屏设置";
        else if (target == null && selection.ambiguous) detail = "请手动确认要操作的外部显示器";
        else if (target == null && selection.name != null) detail = "等待 " + selection.name + " 重连，也可手动选择其他显示器";
        else if (target == null) detail = "选择要操作的外部显示器";
        else if (service == null) detail = getString(R.string.enable_input_service, getString(R.string.service_name));
        else if (!ready) detail = cursorBinding.message();
        else detail = "已连接";
        if (target != null && handset) {
            Display.Mode actual = target.getMode();
            detail += (ready ? " · " : "\n") + "当前 " + modeLabel(actual);
            Display.Mode requested = requestedMode(target);
            if (requested != null && actual.getModeId() != requested.getModeId()) {
                detail += "\n首选 " + modeLabel(requested);
                if (!ready) detail += "，可打开外屏桌面以应用请求";
            }
        }
        if (!detail.contentEquals(status.getText())) status.setText(detail);
        showConnectionDetails(connectionExpanded != null ? connectionExpanded : !ready);
        access.setText(service == null ? "启用控制" : "无障碍设置");
        launch.setEnabled(target != null && handset);
        pad.setEnabled(ready);
        pad.setAlpha(ready ? 1f : .82f);
        draft.setEnabled(ready);
        send.setEnabled(ready);
        erase.setEnabled(ready);
        enter.setEnabled(ready);
        if (resumed && handset && hadSavedTarget) {
            DesktopRecovery.current.selectedForRestore(!selection.ambiguous && DeskService.eligible(target)
                    ? screen(target) : null);
        }
        if (resumed && handset && DesktopRecovery.current.waiting()) scheduleDesktopRecovery(target);
    }

    private int tuningPercent(String key, int min, int max) {
        int fallback = key.equals(SCROLL_SPEED) ? ScrollTuning.DEFAULT_PERCENT : DEFAULT_PERCENT;
        int value = Math.max(min, Math.min(max, pointerSettings.getInt(key, fallback)));
        return min + Math.round((value - min) / (float) STEP_PERCENT) * STEP_PERCENT;
    }

    private void applyPointerTuning() {
        pad.setPointerTuning(tuningPercent(POINTER_SPEED, MIN_SPEED_PERCENT, MAX_SPEED_PERCENT),
                tuningPercent(POINTER_STRENGTH, MIN_STRENGTH_PERCENT, MAX_STRENGTH_PERCENT));
    }

    private void applyScrollTuning() {
        pad.setScrollTuning(tuningPercent(SCROLL_SPEED, ScrollTuning.MIN_PERCENT, ScrollTuning.MAX_PERCENT),
                pointerSettings.getBoolean(NATURAL_SCROLLING, true));
    }

    private void applyScrollInertia() {
        pad.setScrollInertia(tuningPercent(SCROLL_INERTIA, ScrollMomentum.MIN_PERCENT, ScrollMomentum.MAX_PERCENT));
    }

    private void showPointerSettings() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = column(12);
        scroll.addView(form);
        LinearLayout pointer = tuningGroup(form, "指针");
        SeekBar speed = addTuningSlider(pointer, "指针速度", POINTER_SPEED,
                MIN_SPEED_PERCENT, MAX_SPEED_PERCENT, this::applyPointerTuning);
        Switch acceleration = tuningSwitch(pointer, "指针加速", POINTER_ACCELERATION);
        LinearLayout strengthControl = column(0);
        pointer.addView(strengthControl, full());
        SeekBar strength = addTuningSlider(strengthControl, "加速强度", POINTER_STRENGTH,
                MIN_STRENGTH_PERCENT, MAX_STRENGTH_PERCENT, this::applyPointerTuning);
        TextView strengthHelp = text("开启指针加速后可调整强度", 14, MUTED, false);
        strengthHelp.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pointer.addView(strengthHelp);
        Runnable updateStrength = () -> {
            boolean enabled = acceleration.isChecked();
            strength.setEnabled(enabled);
            strengthControl.setAlpha(enabled ? 1f : .55f);
            strengthHelp.setVisibility(enabled ? View.GONE : View.VISIBLE);
        };
        updateStrength.run();
        acceleration.setOnCheckedChangeListener((button, checked) -> {
            pad.resetGesture();
            pad.setPointerAccelerationEnabled(checked);
            pointerSettings.edit().putBoolean(POINTER_ACCELERATION, checked).apply();
            updateStrength.run();
        });

        LinearLayout scrolling = tuningGroup(form, "双指滚动");
        SeekBar scrollSpeed = addTuningSlider(scrolling, "滚动速度", SCROLL_SPEED,
                ScrollTuning.MIN_PERCENT, ScrollTuning.MAX_PERCENT, this::applyScrollTuning);
        SeekBar inertia = addTuningSlider(scrolling, "惯性强度", SCROLL_INERTIA,
                ScrollMomentum.MIN_PERCENT, ScrollMomentum.MAX_PERCENT, this::applyScrollInertia);
        scrolling.addView(text("快速滑动后松手可继续滚动，0% 时松手即停", 14, MUTED, false));
        Switch natural = tuningSwitch(scrolling, "自然滚动", NATURAL_SCROLLING);
        TextView direction = text(scrollDirection(natural.isChecked()), 14, MUTED, false);
        direction.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        scrolling.addView(direction);
        natural.setOnCheckedChangeListener((button, checked) -> {
            direction.setText(scrollDirection(checked));
            if (checked != pointerSettings.getBoolean(NATURAL_SCROLLING, true)) {
                pointerSettings.edit().putBoolean(NATURAL_SCROLLING, checked).apply();
                applyScrollTuning();
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("指针与滚动").setView(scroll)
                .setNeutralButton("恢复默认", null).setPositiveButton("完成", null).create();
        tuningDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (tuningDialog == dialog) tuningDialog = null;
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ACCENT);
        Button reset = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        reset.setTextColor(MUTED);
        reset.setOnClickListener(v -> {
            pointerSettings.edit().putInt(POINTER_SPEED, DEFAULT_PERCENT)
                    .putInt(POINTER_STRENGTH, DEFAULT_PERCENT)
                    .putInt(SCROLL_SPEED, ScrollTuning.DEFAULT_PERCENT)
                    .putInt(SCROLL_INERTIA, ScrollMomentum.DEFAULT_PERCENT)
                    .putBoolean(NATURAL_SCROLLING, true).apply();
            speed.setProgress((DEFAULT_PERCENT - MIN_SPEED_PERCENT) / STEP_PERCENT);
            strength.setProgress((DEFAULT_PERCENT - MIN_STRENGTH_PERCENT) / STEP_PERCENT);
            scrollSpeed.setProgress((ScrollTuning.DEFAULT_PERCENT - ScrollTuning.MIN_PERCENT) / STEP_PERCENT);
            inertia.setProgress((ScrollMomentum.DEFAULT_PERCENT - ScrollMomentum.MIN_PERCENT) / STEP_PERCENT);
            natural.setChecked(true);
            applyScrollInertia();
            applyPointerTuning();
            applyScrollTuning();
        });
    }

    private String scrollDirection(boolean natural) {
        return natural ? "双指向上滑动时，外屏内容向上移动" : "双指向上滑动时，外屏内容向下移动";
    }

    private LinearLayout tuningGroup(LinearLayout form, String title) {
        LinearLayout group = column(14);
        group.setBackground(background(PAPER, 16));
        LinearLayout.LayoutParams size = full();
        if (form.getChildCount() > 0) size.topMargin = dp(10);
        form.addView(group, size);
        TextView heading = text(title, 15, ACCENT, true);
        heading.setPadding(0, 0, 0, dp(8));
        heading.setAccessibilityHeading(true);
        group.addView(heading);
        return group;
    }

    private Switch tuningSwitch(LinearLayout group, String name, String key) {
        Switch toggle = new Switch(this);
        toggle.setText(name);
        toggle.setTextSize(16);
        toggle.setTextColor(INK);
        toggle.setMinimumHeight(dp(48));
        toggle.setChecked(pointerSettings.getBoolean(key, true));
        group.addView(toggle, full());
        return toggle;
    }

    private SeekBar addTuningSlider(LinearLayout group, String name, String key,
                                    int min, int max, Runnable apply) {
        int initial = tuningPercent(key, min, max);
        LinearLayout labels = row(group);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        // The seek bar announces both the visible label and the current percentage in one stop.
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        labels.addView(text(name, 16, INK, false),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView readout = text(initial + "%", 15, ACCENT, true);
        readout.setFontFeatureSettings("tnum");
        readout.setPadding(dp(8), dp(2), dp(8), dp(2));
        readout.setBackground(background(SURFACE, 8));
        labels.addView(readout);

        SeekBar slider = new SeekBar(this);
        slider.setMinimumHeight(dp(48));
        slider.setContentDescription(name);
        slider.setStateDescription(initial + "%");
        slider.setMax((max - min) / STEP_PERCENT);
        slider.setKeyProgressIncrement(1);
        slider.setProgress((initial - min) / STEP_PERCENT);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int step, boolean fromUser) {
                int value = min + step * STEP_PERCENT;
                readout.setText(value + "%");
                bar.setStateDescription(value + "%");
                if (fromUser) {
                    pointerSettings.edit().putInt(key, value).apply();
                    apply.run();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        group.addView(slider, full());
        return slider;
    }

    private void chooseDisplay() {
        if (!active || !onHandset()) return;
        List<DisplaySelection.Screen> options = candidates();
        if (options.isEmpty()) { refresh(); return; }
        String[] names = new String[options.size()];
        int current = -1;
        for (int i = 0; i < names.length; i++) {
            DisplaySelection.Screen display = options.get(i);
            names[i] = display.name + " · 显示器 " + display.id;
            if (display.id == selected) current = i;
        }
        chooser = new AlertDialog.Builder(this).setTitle("选择外部显示器")
                .setSingleChoiceItems(names, current, (dialog, index) -> {
                    dialog.dismiss();
                    DisplaySelection.Screen choice = options.get(index);
                    Display live = displays.getDisplay(choice.id);
                    if (active && onHandset() && DeskService.eligible(live)) {
                        DisplaySelection.Screen actual = screen(live);
                        if (Objects.equals(choice.name, actual.name) && Objects.equals(choice.product, actual.product)) {
                            resetCursorBinding();
                            if (actual.id != selected || DesktopRecovery.current.waiting()) finishDesktopRecovery(false);
                            selection.choose(actual);
                        }
                    }
                    refresh();
                }).setNegativeButton("取消", null).show();
    }

    private static String modeLabel(Display.Mode mode) {
        return String.format(Locale.ROOT, "%d × %d · %.2f Hz",
                mode.getPhysicalWidth(), mode.getPhysicalHeight(), mode.getRefreshRate());
    }

    private Display.Mode requestedMode(Display target) {
        int requestedId = modeSession == null ? 0 : modeSession.requestedModeId();
        if (requestedId != 0) {
            for (Display.Mode mode : target.getSupportedModes()) {
                if (mode.getModeId() == requestedId) return mode;
            }
        }
        return null;
    }

    private void chooseResolution() {
        refresh();
        final ExternalModes.Session session = modeSession;
        Display target = displays.getDisplay(selected);
        if (session == null || !DeskService.eligible(target) || !onHandset()) return;
        Display.Mode current = target.getMode();
        Display.Mode requested = requestedMode(target);
        Display.Mode[] choices = target.getSupportedModes();
        String[] names = new String[choices.length + 2];
        names[0] = "流畅优先（最高刷新率）";
        names[1] = "系统自动";
        int checked = session.isFluid() ? 0 : 1;
        for (int i = 0; i < choices.length; i++) {
            Display.Mode mode = choices[i];
            boolean applied = mode.getModeId() == current.getModeId();
            names[i + 2] = modeLabel(mode);
            if (applied) names[i + 2] += choices.length == 1 ? "（当前，仅此档位）" : "（当前）";
            if (requested != null && mode.getModeId() == requested.getModeId()) {
                if (!session.isFluid()) checked = i + 2;
                if (!applied) names[i + 2] += "（首选，系统尚未采用）";
            }
        }
        modeChooser = new AlertDialog.Builder(this).setTitle("外屏分辨率")
                .setSingleChoiceItems(names, checked, (dialog, index) -> {
                    dialog.dismiss();
                    if (active && onHandset() && session == modeSession) {
                        boolean saved = index == 0 ? session.requestFluid()
                                : session.request(index == 1 ? null : choices[index - 2]);
                        if (!saved) {
                            message("未能保存该档位，请重新选择");
                        }
                    }
                    refresh();
                }).setNegativeButton("取消", null).create();
        modeChooser.setOnDismissListener(dialog -> {
            if (modeChooser == dialog) modeChooser = null;
        });
        modeChooser.show();
    }

    private DeskService controller() {
        if (active && onHandset() && bound != null && bound == DeskService.get()
                && selected != Display.INVALID_DISPLAY && bound.getTargetDisplayId() == selected) return bound;
        refresh();
        return null;
    }

    private float gain() { return (float) remoteSize.x / Math.max(1, pad.getWidth()); }

    private void sendText() {
        String value = draft.getText().toString();
        if (value.isEmpty()) { message("请先输入文字"); return; }
        DeskService service = controller();
        TextReplacement result = service == null ? TextReplacement.UNAVAILABLE : service.insertText(value);
        if (result == TextReplacement.APPLIED) {
            draft.getText().clear();
            getSystemService(InputMethodManager.class).restartInput(draft);
        } else if (result == TextReplacement.TOO_LONG) {
            message("超出外屏输入框的长度限制，草稿已保留");
        } else {
            message("请先用触控板点选外屏中可编辑的文本框，再发送");
        }
    }

    private void editKey(boolean submit) {
        DeskService service = controller();
        if (service == null || !(submit ? service.enter() : service.backspace())) {
            message("请先点选外屏中支持该操作的文本框");
        }
    }

    private boolean finishDesktopRecovery(boolean displayClear) {
        pad.removeCallbacks(checkDesktop);
        recoveryDisplay = Display.INVALID_DISPLAY;
        DesktopRecoveryWindows.reset();
        return DesktopRecovery.current.finish(displayClear);
    }

    private void scheduleDesktopRecovery(Display target) {
        if (selection.ambiguous || (target == null && recoveryDisplay != Display.INVALID_DISPLAY)) {
            Log.i("FarPad", "Reconnect cancelled: ambiguous or target disappeared");
            finishDesktopRecovery(false);
            return;
        }
        if (target == null) return;
        if (!DesktopRecovery.current.reconnects(screen(target), selection.ambiguous)) {
            // DisplayManager may still return the old ID briefly while delivering its removal.
            return;
        }
        if (recoveryDisplay == selected) return;
        recoveryDisplay = selected;
        recoveryChecks = 0;
        Log.i("FarPad", "Reconnect checking windows on display " + selected);
        // Allow Android to restore any existing application windows onto the new display first.
        pad.postDelayed(checkDesktop, 700);
    }

    private void checkDesktopRecovery() {
        refresh();
        if (!resumed) return;
        if (!DesktopRecovery.current.waiting() || !onHandset()
                || selected == Display.INVALID_DISPLAY || selected != recoveryDisplay
                || !getSystemService(PowerManager.class).isInteractive()
                || getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            Log.i("FarPad", "Reconnect cancelled: inactive target or device locked, display " + selected);
            finishDesktopRecovery(false);
            return;
        }
        DesktopRecoveryWindows.State windows = DesktopRecoveryWindows.inspect(DeskService.get(), selected);
        if (windows == DesktopRecoveryWindows.State.UNKNOWN && ++recoveryChecks < 4) {
            Log.i("FarPad", "Reconnect waiting for window evidence on display " + selected);
            pad.postDelayed(checkDesktop, 400);
            return;
        }
        Log.i("FarPad", "Reconnect display " + selected + " window state " + windows);
        if (finishDesktopRecovery(windows == DesktopRecoveryWindows.State.CLEAR)) openDesktop();
    }

    private void openDesktop() {
        if (!active || !onHandset() || selected == Display.INVALID_DISPLAY) return;
        Display target = displays.getDisplay(selected);
        if (!DeskService.eligible(target)) return;
        if (DesktopRecovery.current.waiting()) finishDesktopRecovery(false);
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            message("系统未提供外屏应用桌面"); return;
        }
        Intent desk = new Intent(this, DeskActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (!getSystemService(ActivityManager.class).isActivityStartAllowedOnDisplay(this, selected, desk)) {
                message("系统限制了此显示器上的应用启动"); return;
            }
            ActivityOptions placement = ActivityOptions.makeBasic().setLaunchDisplayId(selected);
            startActivity(desk, placement.toBundle());
            DesktopRecovery.current.launched(screen(target));
        } catch (SecurityException | IllegalArgumentException | android.content.ActivityNotFoundException e) {
            message("无法在选中的显示器打开桌面");
            refresh();
        }
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            message(Settings.ACTION_CAST_SETTINGS.equals(action)
                    ? "请从系统设置中连接外部显示器" : "请从系统设置打开无障碍服务");
        }
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private void showConnectionDetails(boolean expanded) {
        connectionDetails.setVisibility(expanded ? View.VISIBLE : View.GONE);
        connectionToggle.setText(expanded ? "收起设置" : "连接设置");
        connectionToggle.setStateDescription(expanded ? "已展开" : "已折叠");
    }

    private void styleAction(Button button, boolean primary) {
        GradientDrawable normal = background(primary ? ACCENT : SURFACE, 12);
        if (!primary) normal.setStroke(dp(1), 0xffc7d6d1);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, background(0xffe5ebe8, 12));
        states.addState(new int[]{}, normal);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28649686), states, null));
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{0xff566762, primary ? SURFACE : ACCENT}));
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    }

    private LinearLayout column(int padding) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(padding);
        layout.setPadding(p, p, p, p);
        return layout;
    }

    private LinearLayout card(LinearLayout page) {
        LinearLayout block = column(12);
        block.setBackground(background(SURFACE, 16));
        LinearLayout.LayoutParams size = full();
        size.topMargin = dp(12);
        page.addView(block, size);
        return block;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private LinearLayout.LayoutParams full() { return new LinearLayout.LayoutParams(-1, -2); }

    private TextView text(String value, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setBaselineAligned(false);
        parent.addView(row, full());
        return row;
    }

    private Button button(String name, View.OnClickListener action) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(name);
        b.setTextSize(15);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{0xff687772, ACCENT}));
        b.setMinHeight(dp(48));
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setOnClickListener(action);
        return b;
    }

    private void addButton(LinearLayout row, Button b) {
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
    }
}
