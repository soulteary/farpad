package io.github.soulteary.farpad;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Application launcher shown only on the selected secondary display. */
public final class DeskActivity extends Activity {
    private static final int INK = 0xff143a40;
    private final ArrayList<Entry> apps = new ArrayList<>();
    private final ArrayList<Entry> matches = new ArrayList<>();
    private EditText search;
    private AppGrid adapter;
    private int displayId;
    private final Runnable applyMode = () -> setMode(onExternalDisplay()
            ? ExternalModes.preferredMode(getDisplay()) : 0);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Display display = getDisplay();
        displayId = display == null ? Display.INVALID_DISPLAY : display.getDisplayId();
        if (state != null) displayId = state.getInt("display", displayId);
        if (!onExternalDisplay()) {
            finishAndRemoveTask();
            return;
        }

        getWindow().setStatusBarColor(0xff173f45);
        getWindow().setNavigationBarColor(0xff173f45);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(16), dp(24), dp(12));
        page.setBackgroundColor(0xfff0f5f3);
        page.setFocusableInTouchMode(true);
        setContentView(page);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("应用");
        title.setTextColor(INK);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        search = new EditText(this);
        search.setId(android.R.id.input);
        search.setHint("搜索应用");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setShowSoftInputOnFocus(false);
        search.setTextColor(INK);
        search.setBackgroundTintList(ColorStateList.valueOf(0xff43796f));
        header.addView(search, new LinearLayout.LayoutParams(0, -2, 2));
        page.addView(header);

        GridView grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(132));
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setPadding(0, dp(14), 0, dp(14));
        grid.setClipToPadding(false);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        TextView empty = new TextView(this);
        empty.setText("没有匹配的应用");
        empty.setPadding(0, dp(18), 0, 0);
        page.addView(empty);
        page.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        grid.setEmptyView(empty);
        adapter = new AppGrid();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, index, id) -> open(matches.get(index)));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            public void onTextChanged(CharSequence text, int start, int before, int count) { filter(); }
            public void afterTextChanged(Editable text) { }
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("display", displayId);
    }

    private boolean onExternalDisplay() {
        Display d = getDisplay();
        return DeskService.eligible(d) && d.getDisplayId() == displayId;
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        applyMode.run();
        if (!onExternalDisplay()) finishAndRemoveTask();
    }

    private void setMode(int modeId) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (lp.preferredDisplayModeId != modeId) {
            lp.preferredDisplayModeId = modeId;
            getWindow().setAttributes(lp);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        ExternalModes.watch(applyMode);
        applyMode.run();
    }

    @Override protected void onStop() {
        ExternalModes.unwatch(applyMode);
        if (DeskService.eligible(getSystemService(DisplayManager.class).getDisplay(displayId))) {
            DesktopRecovery.current.hidden(displayId);
        }
        super.onStop();
    }

    @Override public void onBackPressed() {
        DesktopRecovery.current.closed(displayId);
        super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!onExternalDisplay()) {
            finishAndRemoveTask();
            return;
        }
        DesktopRecovery.current.shown(MainActivity.screen(getDisplay()));
        PackageManager pm = getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(query, 0);
        Collections.sort(infos, new ResolveInfo.DisplayNameComparator(pm));
        apps.clear();
        for (ResolveInfo info : infos) {
            if (info.activityInfo.exported && !getPackageName().equals(info.activityInfo.packageName)) {
                apps.add(new Entry(info, info.loadLabel(pm).toString()));
            }
        }
        filter();
    }

    private void filter() {
        String term = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        matches.clear();
        for (Entry app : apps) {
            if (app.label.toLowerCase(Locale.ROOT).contains(term)
                    || app.info.activityInfo.packageName.toLowerCase(Locale.ROOT).contains(term)) {
                matches.add(app);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void open(Entry app) {
        if (!onExternalDisplay()) return;
        Intent intent = Intent.makeMainActivity(new ComponentName(app.info.activityInfo.packageName,
                app.info.activityInfo.name));
        try {
            if (getSystemService(ActivityManager.class).isActivityStartAllowedOnDisplay(this, displayId, intent)) {
                startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle());
                DesktopRecovery.current.hidden(displayId);
                return;
            }
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException ignored) {
            // The package or display can disappear between resolving and starting.
        }
        Toast.makeText(this, "无法在此外屏打开「" + app.label + "」", Toast.LENGTH_LONG).show();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class Entry {
        final ResolveInfo info;
        final String label;
        Entry(ResolveInfo info, String label) {
            this.info = info;
            this.label = label;
        }
    }

    private final class AppGrid extends BaseAdapter {
        public int getCount() { return matches.size(); }
        public Entry getItem(int i) { return matches.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int index, View recycled, ViewGroup parent) {
            LinearLayout tile = (LinearLayout) recycled;
            if (tile == null) {
                tile = new LinearLayout(DeskActivity.this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(6), dp(10), dp(6), dp(8));
                tile.setMinimumHeight(dp(90));
                GradientDrawable background = new GradientDrawable();
                background.setColor(0xffffffff);
                background.setCornerRadius(dp(12));
                tile.setBackground(background);
                tile.addView(new ImageView(DeskActivity.this), dp(36), dp(36));
                TextView name = new TextView(DeskActivity.this);
                name.setGravity(Gravity.CENTER);
                name.setTextColor(INK);
                name.setTextSize(15);
                name.setMaxLines(2);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tile.addView(name);
            }
            Entry app = getItem(index);
            ((ImageView) tile.getChildAt(0)).setImageDrawable(app.info.loadIcon(getPackageManager()));
            ((TextView) tile.getChildAt(1)).setText(app.label);
            return tile;
        }
    }
}
