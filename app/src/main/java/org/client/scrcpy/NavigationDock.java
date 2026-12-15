package org.client.scrcpy;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Shared bottom navigation for KiwaMirror's three top-level screens. */
public final class NavigationDock {
    private NavigationDock() { }
    private static int dp(Activity a, float v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }
    public static void attach(Activity a, LinearLayout root, String selected) {
        LinearLayout dock = new LinearLayout(a);
        dock.setGravity(android.view.Gravity.CENTER);
        dock.setPadding(dp(a, 7), dp(a, 6), dp(a, 7), dp(a, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(20, 34, 48));
        bg.setCornerRadius(dp(a, 22));
        bg.setStroke(dp(a, 1), Color.rgb(43, 64, 83));
        dock.setBackground(bg);
        item(a, dock, "home", "⌂", a.getString(R.string.nav_home), selected);
        item(a, dock, "devices", "▣", a.getString(R.string.nav_devices), selected);
        item(a, dock, "settings", "⚙", a.getString(R.string.nav_settings), selected);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(a, 66));
        p.topMargin = dp(a, 8);
        p.bottomMargin = dp(a, 4);
        root.addView(dock, p);
    }
    private static void item(Activity a, LinearLayout dock, String target, String glyph,
                             String label, String selected) {
        boolean active = target.equals(selected);
        LinearLayout item = new LinearLayout(a);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(android.view.Gravity.CENTER);
        item.setPadding(dp(a, 8), dp(a, 4), dp(a, 8), dp(a, 4));
        if (active) {
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(Color.rgb(31, 67, 91));
            pill.setCornerRadius(dp(a, 16));
            item.setBackground(pill);
        }
        int color = active ? Color.rgb(66, 183, 244) : Color.rgb(153, 174, 193);
        ImageView icon = new ImageView(a);
        int iconResource = "home".equals(target) ? R.drawable.ic_nav_home
                : "devices".equals(target) ? R.drawable.ic_nav_devices : R.drawable.ic_nav_settings;
        icon.setImageResource(iconResource);
        icon.setColorFilter(color);
        item.addView(icon, new LinearLayout.LayoutParams(dp(a, 23), dp(a, 23)));
        TextView title = new TextView(a);
        title.setText(label);
        title.setTextSize(11);
        title.setTextColor(color);
        title.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        item.addView(title);
        item.setContentDescription(label);
        item.setClickable(true);
        item.setFocusable(true);
        item.setOnClickListener(v -> {
            if (target.equals(selected)) return;
            Class<?> screen = "home".equals(target) ? MainActivity.class
                    : "devices".equals(target) ? DeviceManagerActivity.class : SettingActivity.class;
            Intent intent = new Intent(a, screen);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            a.startActivity(intent);
            a.finish();
        });
        dock.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
    }
}