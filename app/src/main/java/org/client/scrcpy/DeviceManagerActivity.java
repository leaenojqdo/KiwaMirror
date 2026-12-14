package org.client.scrcpy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import org.client.scrcpy.utils.AdbHelper;
import java.io.File;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class DeviceManagerActivity extends Activity {
    public static final String EXTRA_DEVICE_ID = "kiwa_device_id";
    public static final String EXTRA_AUTO_CONNECT = "kiwa_auto_connect";
    private final Map<String, Boolean> deviceStatus = new ConcurrentHashMap<>();
    private volatile boolean statusLoaded = false;
    private volatile boolean statusCheckRunning = false;
    private int dp(float v) { return (int)(v*getResources().getDisplayMetrics().density+0.5f); }
    @Override public void onCreate(Bundle state) { super.onCreate(state); getWindow().setStatusBarColor(Color.rgb(17,28,39)); render(); }
    @Override protected void onResume() {
        super.onResume();
        render();
        refreshStatuses();
    }
    private GradientDrawable panel() {
        GradientDrawable d=new GradientDrawable(); d.setColor(Color.rgb(28,43,57)); d.setCornerRadius(dp(16)); d.setStroke(dp(1),Color.rgb(54,75,91)); return d;
    }
    private TextView text(String value,int size,int color) { TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);return t; }
    private void render() {
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.rgb(17,28,39));root.setPadding(dp(16),dp(18),dp(16),dp(16));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text(getString(R.string.devices_title),24,Color.WHITE);title.setTypeface(null,Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView count=text(String.valueOf(SavedDeviceStore.all(this).size()),13,Color.rgb(73,185,245));count.setPadding(dp(10),dp(6),dp(10),dp(6));header.addView(count);root.addView(header);
        TextView subtitle=text(getString(R.string.devices_subtitle),14,Color.LTGRAY);subtitle.setPadding(0,dp(6),0,dp(16));root.addView(subtitle);
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        List<JSONObject> devices=SavedDeviceStore.all(this);
        if(devices.isEmpty()){TextView empty=text(getString(R.string.devices_empty),15,Color.LTGRAY);empty.setGravity(Gravity.CENTER);empty.setPadding(dp(20),dp(36),dp(20),dp(36));empty.setBackground(panel());list.addView(empty);}
        for(JSONObject d:devices)list.addView(card(d));
        scroll.addView(list);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));root.addView(createBottomDock());setContentView(root);
    }
    private View createBottomDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setBackgroundColor(Color.rgb(17, 28, 39));
        dock.setPadding(dp(8), dp(5), dp(8), dp(5));
        addDockItem(dock, "⌂", getString(R.string.nav_home), false, MainActivity.class);
        addDockItem(dock, "▣", getString(R.string.nav_devices), true, DeviceManagerActivity.class);
        addDockItem(dock, "⚙", getString(R.string.nav_settings), false, SettingActivity.class);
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
    private View card(JSONObject d) {
        String id=d.optString("id"),name=d.optString("name",id),model=d.optString("model",getString(R.string.devices_unknown_model));
        LinearLayout card=new LinearLayout(this);card.setGravity(Gravity.CENTER_VERTICAL);card.setPadding(dp(12),dp(12),dp(8),dp(12));card.setBackground(panel());
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.bottomMargin=dp(10);card.setLayoutParams(cp);
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setBackground(panel());
        String path=d.optString("thumbnail","");if(!path.isEmpty()&&new File(path).isFile())image.setImageBitmap(BitmapFactory.decodeFile(path));else image.setImageResource(R.mipmap.ic_launcher);
        card.addView(image,new LinearLayout.LayoutParams(dp(88),dp(88)));
        LinearLayout details=new LinearLayout(this);details.setOrientation(LinearLayout.VERTICAL);details.setPadding(dp(12),0,dp(4),0);
        TextView n=text(name,16,Color.WHITE);n.setTypeface(null,Typeface.BOLD);
        TextView m=text(model,13,Color.LTGRAY);m.setPadding(0,dp(3),0,dp(3));
        TextView addr=text(id,11,Color.rgb(160,190,207));
        long time=d.optLong("last_connected",0);
        TextView last=text(time>0?getString(R.string.devices_last_connected,DateFormat.getDateTimeInstance().format(new Date(time))):"",11,Color.LTGRAY);
        String state = !statusLoaded
                ? getString(R.string.devices_status_checking)
                : (Boolean.TRUE.equals(deviceStatus.get(id))
                    ? getString(R.string.devices_status_online)
                    : getString(R.string.devices_status_offline));
        int stateColor = Boolean.TRUE.equals(deviceStatus.get(id))
                ? Color.rgb(91,213,145) : (statusLoaded ? Color.rgb(235,130,130) : Color.LTGRAY);
        TextView status=text(state,12,stateColor);
        status.setPadding(0,dp(4),0,0);
        details.addView(n);details.addView(m);details.addView(addr);details.addView(last);details.addView(status);
        card.addView(details,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout actions=new LinearLayout(this);actions.setOrientation(LinearLayout.VERTICAL);actions.setGravity(Gravity.CENTER);Button connect=new Button(this);connect.setText(R.string.devices_connect);connect.setOnClickListener(v->connect(id,true));actions.addView(connect);TextView menu=new TextView(this);menu.setText("⋮");menu.setTextSize(24);menu.setTextColor(Color.WHITE);menu.setGravity(Gravity.CENTER);menu.setContentDescription(getString(R.string.devices_settings));menu.setOnClickListener(v->showMenu(v,d));actions.addView(menu,new LinearLayout.LayoutParams(dp(48),dp(38)));card.addView(actions);
        card.setContentDescription(name+" · "+model+" · "+state);return card;
    }
    private void refreshStatuses() {
        if (statusCheckRunning) return;
        statusCheckRunning = true;
        new Thread(() -> {
            Set<String> onlineSerials = new HashSet<>();
            try {
                String output = AdbHelper.adbCmd(getApplicationContext(), "devices");
                for (String line : output.split("\\r?\\n")) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("List of devices")) continue;
                    String[] fields = trimmed.split("\\s+");
                    if (fields.length >= 2 && "device".equals(fields[1])) {
                        onlineSerials.add(fields[0]);
                    }
                }
            } catch (Exception ignored) {
                // Keep the cards visible even if the local ADB server is unavailable.
            }
            List<JSONObject> saved = SavedDeviceStore.all(getApplicationContext());
            Map<String, Boolean> next = new HashMap<>();
            for (JSONObject device : saved) {
                String id = device.optString("id", "");
                if (!id.isEmpty()) next.put(id, onlineSerials.contains(toAdbSerial(id)));
            }
            runOnUiThread(() -> {
                deviceStatus.clear();
                deviceStatus.putAll(next);
                statusLoaded = true;
                statusCheckRunning = false;
                if (!isFinishing()) render();
            });
        }, "KiwaMirror-DeviceStatus").start();
    }

    private String toAdbSerial(String id) {
        if (id.startsWith("[")) return id.contains("]:") ? id : id + ":5555";
        int colon = id.lastIndexOf(':');
        if (colon > 0 && id.indexOf(':') == colon
                && id.substring(colon + 1).matches("[0-9]+")) return id;
        if (id.contains(":")) return "[" + id + "]:5555";
        return id + ":5555";
    }

    private void showMenu(View anchor,JSONObject d) {
        String id=d.optString("id");PopupMenu menu=new PopupMenu(this,anchor);
        menu.getMenu().add(0,1,0,R.string.devices_connect);menu.getMenu().add(0,2,1,R.string.devices_settings);menu.getMenu().add(0,3,2,R.string.devices_rename);menu.getMenu().add(0,4,3,R.string.devices_remove);
        menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 1:connect(id,true);break;case 2:editSettings(id);break;case 3:rename(id,d.optString("name",id));break;case 4:confirmRemove(id,d.optString("name",id));break;}return true;});menu.show();
    }
    private void connect(String id,boolean auto) {
        Intent i=new Intent(this,MainActivity.class);i.putExtra(EXTRA_DEVICE_ID,id);i.putExtra(EXTRA_AUTO_CONNECT,auto);startActivity(i);finish();
    }
    private void editSettings(String id) {
        Intent intent = new Intent(this, DeviceSettingsActivity.class);
        intent.putExtra(EXTRA_DEVICE_ID, id);
        startActivity(intent);
    }

    private void rename(String id,String current) {
        EditText input=new EditText(this);input.setSingleLine(true);input.setText(current);input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        new AlertDialog.Builder(this).setTitle(R.string.devices_rename).setView(input).setNegativeButton(R.string.cancel,null)
                .setPositiveButton(R.string.save,(d,w)->{String value=input.getText().toString().trim();if(!value.isEmpty()){SavedDeviceStore.rename(this,id,value);render();}}).show();
    }
    private void confirmRemove(String id,String name) {
        new AlertDialog.Builder(this).setTitle(R.string.devices_remove).setMessage(getString(R.string.devices_remove_confirm,name))
                .setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.devices_remove,(d,w)->{SavedDeviceStore.remove(this,id);render();}).show();
    }
}