package org.client.scrcpy;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/** Offline editor for the scrcpy profile belonging to one saved device. */
public class DeviceSettingsActivity extends Activity {
    private String deviceId;
    private Spinner resolution, bitrate, codec, fps, delay;
    private EditText encoder;
    private Switch viewOnly, navButton, audio;

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(17, 28, 39));
        deviceId = getIntent() == null ? null
                : getIntent().getStringExtra(DeviceManagerActivity.EXTRA_DEVICE_ID);
        JSONObject device = SavedDeviceStore.find(this, deviceId);
        if (device == null) {
            Toast.makeText(this, R.string.devices_empty, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        JSONObject saved = device.optJSONObject("settings");
        if (saved == null) saved = new JSONObject();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(17, 28, 39));
        root.setPadding(dp(16), dp(16), dp(16), dp(12));

        TextView title = text(getString(R.string.devices_settings_title), 22, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);
        TextView subtitle = text(device.optString("name", deviceId) + "\n"
                + getString(R.string.devices_settings_description), 13, Color.LTGRAY);
        subtitle.setPadding(0, dp(8), 0, dp(12));
        root.addView(subtitle);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(8));
        resolution = addSpinner(content, R.string.label_video_resolution, R.array.options_resolution_keys, saved.optInt("resolution", 0));
        bitrate = addSpinner(content, R.string.label_video_bitrate, R.array.options_bitrate_keys, saved.optInt("bitrate", 0));
        delay = addSpinner(content, R.string.delay_control, R.array.options_delay_keys, saved.optInt("delay", 0));
        codec = addSpinner(content, R.string.label_video_codec, R.array.options_codec_keys, saved.optInt("codec", 0));
        fps = addSpinner(content, R.string.label_video_fps, R.array.options_fps_keys, saved.optInt("fps", 0));

        TextView encoderLabel = text(getString(R.string.label_video_encoder), 14, Color.WHITE);
        encoderLabel.setPadding(0, dp(12), 0, dp(5));
        content.addView(encoderLabel);
        encoder = new EditText(this);
        encoder.setSingleLine(true);
        encoder.setInputType(InputType.TYPE_CLASS_TEXT);
        encoder.setHint(R.string.hint_video_encoder);
        encoder.setText(saved.optString("encoder", ""));
        encoder.setTextColor(Color.WHITE);
        encoder.setHintTextColor(Color.LTGRAY);
        encoder.setPadding(dp(12), dp(8), dp(12), dp(8));
        encoder.setBackground(panel());
        content.addView(encoder, new LinearLayout.LayoutParams(-1, -2));

        viewOnly = addSwitch(content, R.string.switch0, saved.optBoolean("view_only", false));
        navButton = addSwitch(content, R.string.switch1, saved.optBoolean("nav_button", false));
        audio = addSwitch(content, R.string.switch_audio, saved.optBoolean("audio", true));

        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(10), 0, 0);
        Button cancel = new Button(this);
        cancel.setText(R.string.cancel);
        cancel.setOnClickListener(v -> finish());
        Button save = new Button(this);
        save.setText(R.string.save);
        save.setOnClickListener(this::saveSettings);
        actions.addView(cancel);
        actions.addView(save);
        root.addView(actions);
        setContentView(root);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable panel() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(Color.rgb(28, 43, 57));
        drawable.setCornerRadius(dp(10));
        drawable.setStroke(dp(1), Color.rgb(54, 75, 91));
        return drawable;
    }

    private Spinner addSpinner(LinearLayout parent, int labelId, int arrayId, int selected) {
        TextView label = text(getString(labelId), 14, Color.WHITE);
        label.setPadding(0, dp(10), 0, dp(4));
        parent.addView(label);
        Spinner spinner = new Spinner(this);
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(
                this, arrayId, android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, Math.min(selected, Math.max(0, adapter.getCount() - 1))));
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, dp(48)));
        return spinner;
    }

    private Switch addSwitch(LinearLayout parent, int labelId, boolean checked) {
        Switch control = new Switch(this);
        control.setText(labelId);
        control.setTextColor(Color.WHITE);
        control.setChecked(checked);
        control.setPadding(0, dp(8), 0, dp(8));
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private void saveSettings(View ignored) {
        JSONObject settings = new JSONObject();
        try {
            settings.put("resolution", resolution.getSelectedItemPosition());
            settings.put("bitrate", bitrate.getSelectedItemPosition());
            settings.put("codec", codec.getSelectedItemPosition());
            settings.put("fps", fps.getSelectedItemPosition());
            settings.put("delay", delay.getSelectedItemPosition());
            settings.put("encoder", encoder.getText().toString().trim());
            settings.put("view_only", viewOnly.isChecked());
            settings.put("nav_button", navButton.isChecked());
            settings.put("audio", audio.isChecked());
            SavedDeviceStore.updateSettings(this, deviceId, settings);
            Toast.makeText(this, R.string.devices_settings_saved, Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        } catch (Exception e) {
            Toast.makeText(this, R.string.connect_faild, Toast.LENGTH_SHORT).show();
        }
    }
}
