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
import java.io.File;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

public class DeviceManagerActivity extends Activity {
    public static final String EXTRA_DEVICE_ID = "kiwa_device_id";
    public static final String EXTRA_AUTO_CONNECT = "kiwa_auto_connect";
    private int dp(float v) { return (int)(v*getResources().getDisplayMetrics().density+0.5f); }
    @Override public void onCreate(Bundle state) { super.onCreate(state); getWindow().setStatusBarColor(Color.rgb(17,28,39)); render(); }
    @Override protected void onResume() { super.onResume(); render(); }
    private GradientDrawable panel() {
        GradientDrawable d=new GradientDrawable(); d.setColor(Color.rgb(28,43,57)); d.setCornerRadius(dp(16)); d.setStroke(dp(1),Color.rgb(54,75,91)); return d;
    }
    private TextView text(String value,int size,int color) { TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);return t; }
    private void render() {
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.rgb(17,28,39));root.setPadding(dp(16),dp(18),dp(16),dp(16));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text(getString(R.string.devices_title),24,Color.WHITE);title.setTypeface(null,Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        Button close=new Button(this);close.setText(getString(R.string.close));close.setOnClickListener(v->finish());header.addView(close);root.addView(header);
        TextView subtitle=text(getString(R.string.devices_subtitle),14,Color.LTGRAY);subtitle.setPadding(0,dp(6),0,dp(16));root.addView(subtitle);
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        List<JSONObject> devices=SavedDeviceStore.all(this);
        if(devices.isEmpty()){TextView empty=text(getString(R.string.devices_empty),15,Color.LTGRAY);empty.setGravity(Gravity.CENTER);empty.setPadding(dp(20),dp(36),dp(20),dp(36));empty.setBackground(panel());list.addView(empty);}
        for(JSONObject d:devices)list.addView(card(d));
        scroll.addView(list);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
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
        details.addView(n);details.addView(m);details.addView(addr);details.addView(last);card.addView(details,new LinearLayout.LayoutParams(0,-2,1));
        Button menu=new Button(this);menu.setText("⋮");menu.setTextSize(22);menu.setMinWidth(dp(40));menu.setOnClickListener(v->showMenu(v,d));card.addView(menu);
        card.setOnClickListener(v->connect(id,true));return card;
    }
    private void showMenu(View anchor,JSONObject d) {
        String id=d.optString("id");PopupMenu menu=new PopupMenu(this,anchor);
        menu.getMenu().add(0,1,0,R.string.devices_connect);menu.getMenu().add(0,2,1,R.string.devices_settings);menu.getMenu().add(0,3,2,R.string.devices_rename);menu.getMenu().add(0,4,3,R.string.devices_remove);
        menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 1:connect(id,true);break;case 2:connect(id,false);break;case 3:rename(id,d.optString("name",id));break;case 4:confirmRemove(id,d.optString("name",id));break;}return true;});menu.show();
    }
    private void connect(String id,boolean auto) {
        Intent i=new Intent(this,MainActivity.class);i.putExtra(EXTRA_DEVICE_ID,id);i.putExtra(EXTRA_AUTO_CONNECT,auto);startActivity(i);finish();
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