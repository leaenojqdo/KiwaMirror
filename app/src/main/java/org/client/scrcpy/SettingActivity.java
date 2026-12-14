package org.client.scrcpy;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.client.scrcpy.utils.PreUtils;

/** General application preferences, kept separate from per-device scrcpy profiles. */
public class SettingActivity extends Activity {
    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        render();
    }

    private void render() {
        getWindow().setStatusBarColor(Color.rgb(12, 20, 30));
        getWindow().setNavigationBarColor(Color.rgb(12, 20, 30));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(12, 20, 30));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(14));
        TextView back = text("‹", 32, Color.WHITE);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription(getString(R.string.close));
        header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(48)));
        back.setOnClickListener(v -> finish());
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, 0, 0);
        TextView title = text(getString(R.string.settings_title), 21, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        titles.addView(title);
        titles.addView(text(getString(R.string.settings_subtitle), 12, Color.rgb(163, 184, 203)));
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(24));

        addSection(content, getString(R.string.settings_section_connection));
        addSwitch(content, getString(R.string.settings_default_audio),
                getString(R.string.settings_default_audio_desc), Constant.AUDIO_FORWARD, true,
                (button, checked) -> PreUtils.put(this, Constant.AUDIO_FORWARD, checked));
        addSwitch(content, getString(R.string.settings_keep_screen_on),
                getString(R.string.settings_keep_screen_on_desc), "keep_screen_on", false,
                (button, checked) -> {
                    PreUtils.put(this, "keep_screen_on", checked);
                    if (checked) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                });

        addSection(content, getString(R.string.settings_section_engine));
        addAction(content, getString(R.string.settings_engine_manager),
                getString(R.string.settings_engine_manager_desc), v ->
                        startActivity(new Intent(this, EngineManagerActivity.class)));

        addSection(content, getString(R.string.settings_section_devices));
        addAction(content, getString(R.string.settings_devices),
                getString(R.string.settings_devices_desc), v ->
                        startActivity(new Intent(this, DeviceManagerActivity.class)));

        addSection(content, "ENGINE");
        addAction(content, "Engine manager",
                "Review compatible KiwaMirror server releases, verify downloads, switch versions or return to the built-in engine.",
                v -> startActivity(new Intent(this, EngineManagerActivity.class)));
        addSection(content, "DIAGNOSTICS");
        addAction(content, "Connection logs",
                "Export the latest session log from the home screen when diagnosing a connection.",
                v -> {
                    Intent intent = new Intent(this, MainActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(intent);
                    finish();
                });
        addSection(content, getString(R.string.settings_section_about));
        TextView version = text("KiwaMirror " + BuildConfig.VERSION_NAME + " · build " + BuildConfig.VERSION_CODE + " · Android 7.0+", 13, Color.rgb(163, 184, 203));
        version.setPadding(dp(4), dp(8), dp(4), dp(16));
        content.addView(version);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(createBottomDock());
        setContentView(root);
    }

    private View createBottomDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setBackgroundColor(Color.rgb(17, 28, 39));
        dock.setPadding(dp(8), dp(5), dp(8), dp(5));
        addDockItem(dock, "⌂", getString(R.string.nav_home), false, MainActivity.class);
        addDockItem(dock, "▣", getString(R.string.nav_devices), false, DeviceManagerActivity.class);
        addDockItem(dock, "⚙", getString(R.string.nav_settings), true, SettingActivity.class);
        return dock;
    }

    private void addDockItem(LinearLayout dock, String icon, String label,
                             boolean selected, Class<?> target) {
        LinearLayout item = new LinearLayout(this);
        item.setGravity(Gravity.CENTER);
        item.setOrientation(LinearLayout.VERTICAL);
        int color = selected ? Color.rgb(73, 185, 245) : Color.rgb(163, 184, 203);
        TextView glyph = text(icon, 22, color);
        TextView caption = text(label, 11, color);
        item.addView(glyph);
        item.addView(caption);
        item.setClickable(true);
        item.setFocusable(true);
        item.setOnClickListener(v -> {
            if (selected) return;
            Intent intent = new Intent(this, target);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(intent);
        });
        dock.addView(item, new LinearLayout.LayoutParams(0, dp(60), 1));
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable cardBackground() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(Color.rgb(23, 36, 50));
        drawable.setCornerRadius(dp(16));
        drawable.setStroke(dp(1), Color.rgb(41, 59, 78));
        return drawable;
    }

    private void addSection(LinearLayout parent, String label) {
        TextView heading = text(label, 13, Color.rgb(73, 185, 245));
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(dp(4), dp(18), dp(4), dp(8));
        parent.addView(heading);
    }

    private void addSwitch(LinearLayout parent, String title, String description,
                           String key, boolean defaultValue,
                           CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(12), dp(12), dp(12));
        card.setBackground(cardBackground());
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.addView(text(title, 15, Color.WHITE));
        TextView detail = text(description, 12, Color.rgb(163, 184, 203));
        detail.setPadding(0, dp(4), dp(8), 0);
        copy.addView(detail);
        card.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        Switch control = new Switch(this);
        control.setChecked(PreUtils.get(this, key, defaultValue));
        control.setOnCheckedChangeListener(listener);
        card.addView(control);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(10);
        parent.addView(card, params);
        card.setOnClickListener(v -> control.setChecked(!control.isChecked()));
    }

    private void addAction(LinearLayout parent, String title, String description,
                           View.OnClickListener listener) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(cardBackground());
        card.addView(text(title, 15, Color.WHITE));
        TextView detail = text(description, 12, Color.rgb(163, 184, 203));
        detail.setPadding(0, dp(4), 0, 0);
        card.addView(detail);
        card.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(10);
        parent.addView(card, params);
    }
}
