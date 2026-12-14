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

/** General application preferences, separate from per-device streaming profiles. */
public class SettingActivity extends Activity {
    private int dp(float v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
    private GradientDrawable panel(){GradientDrawable d=new GradientDrawable();d.setColor(Color.rgb(23,36,50));d.setCornerRadius(dp(16));d.setStroke(dp(1),Color.rgb(43,63,82));return d;}
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(PreUtils.get(this,"keep_screen_on",false))
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        render();
    }
    private void render(){
        getWindow().setStatusBarColor(Color.rgb(12,20,30));getWindow().setNavigationBarColor(Color.rgb(12,20,30));
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.rgb(12,20,30));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(18),dp(14),dp(18),dp(10));
        TextView back=text("‹",32,Color.WHITE);back.setGravity(Gravity.CENTER);back.setContentDescription(getString(R.string.close));
        header.addView(back,new LinearLayout.LayoutParams(dp(42),dp(48)));back.setOnClickListener(v->finish());
        LinearLayout titles=new LinearLayout(this);titles.setOrientation(LinearLayout.VERTICAL);titles.setPadding(dp(10),0,0,0);
        TextView title=text(getString(R.string.settings_title),22,Color.WHITE);title.setTypeface(null,Typeface.BOLD);titles.addView(title);
        titles.addView(text(getString(R.string.settings_subtitle),12,Color.rgb(163,184,203)));header.addView(titles);root.addView(header);
        ScrollView scroll=new ScrollView(this);LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(16),dp(4),dp(16),dp(20));
        section(content,getString(R.string.settings_section_stream));
        addSpinner(content,getString(R.string.settings_default_resolution),R.array.options_resolution_keys,
                Constant.PREFERENCE_SPINNER_RESOLUTION);
        addSpinner(content,getString(R.string.settings_default_bitrate),R.array.options_bitrate_keys,
                Constant.PREFERENCE_SPINNER_BITRATE);
        addSpinner(content,getString(R.string.settings_default_codec),R.array.options_codec_keys,
                Constant.PREFERENCE_SPINNER_CODEC);
        addSpinner(content,getString(R.string.settings_default_fps),R.array.options_fps_keys,
                Constant.PREFERENCE_SPINNER_FPS);
        addSpinner(content,getString(R.string.settings_default_delay),R.array.options_delay_keys,
                Constant.PREFERENCE_SPINNER_DELAY);
        section(content,getString(R.string.settings_section_connection));
        addSwitch(content,getString(R.string.settings_default_audio),getString(R.string.settings_default_audio_desc),Constant.AUDIO_FORWARD,true,
                (button,checked)->PreUtils.put(this,Constant.AUDIO_FORWARD,checked));
        addSwitch(content,getString(R.string.settings_keep_screen_on),getString(R.string.settings_keep_screen_on_desc),
                "keep_screen_on",false,(button,checked)->{
                    PreUtils.put(this,"keep_screen_on",checked);
                    if(checked)getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                });
        section(content,getString(R.string.settings_section_devices));
        addAction(content,getString(R.string.settings_devices),getString(R.string.settings_devices_desc),
                v->startActivity(new Intent(this,DeviceManagerActivity.class)));
        section(content,getString(R.string.settings_section_engine));
        addAction(content,getString(R.string.settings_engine_manager),getString(R.string.settings_engine_manager_desc),
                v->startActivity(new Intent(this,EngineManagerActivity.class)));
        section(content,getString(R.string.settings_section_diagnostics));
        addAction(content,getString(R.string.settings_diagnostics_title),getString(R.string.settings_diagnostics_desc),
                v->{Intent i=new Intent(this,MainActivity.class);i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);startActivity(i);finish();});
        section(content,getString(R.string.settings_section_about));
        TextView version=text("KiwaMirror "+BuildConfig.VERSION_NAME+" · build "+BuildConfig.VERSION_CODE+" · Android 7.0+",12,Color.rgb(163,184,203));
        version.setPadding(dp(4),dp(6),dp(4),dp(14));content.addView(version);
        scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        NavigationDock.attach(this,root,"settings");setContentView(root);
    }
    private void addSpinner(LinearLayout parent,String title,int entries,String preferenceKey){
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16),dp(10),dp(16),dp(10));
        card.setBackground(panel());
        TextView heading=text(title,14,Color.WHITE);
        heading.setTypeface(null,Typeface.BOLD);
        card.addView(heading);
        android.widget.Spinner spinner=new android.widget.Spinner(this);
        android.widget.ArrayAdapter<CharSequence> adapter=android.widget.ArrayAdapter.createFromResource(
                this,entries,android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        int selected=PreUtils.get(this,preferenceKey,0);
        spinner.setSelection(selected>=0&&selected<adapter.getCount()?selected:0);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(android.widget.AdapterView<?> parent,View view,int position,long id){
                PreUtils.put(SettingActivity.this,preferenceKey,position);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent){}
        });
        card.addView(spinner);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.bottomMargin=dp(10);
        parent.addView(card,p);
    }
    private void section(LinearLayout parent,String label){TextView t=text(label,12,Color.rgb(73,185,245));t.setTypeface(null,Typeface.BOLD);t.setPadding(dp(4),dp(18),dp(4),dp(8));parent.addView(t);}
    private void addSwitch(LinearLayout parent,String title,String detail,String key,boolean fallback,CompoundButton.OnCheckedChangeListener listener){
        LinearLayout card=new LinearLayout(this);card.setGravity(Gravity.CENTER_VERTICAL);card.setPadding(dp(16),dp(12),dp(12),dp(12));card.setBackground(panel());
        LinearLayout copy=new LinearLayout(this);copy.setOrientation(LinearLayout.VERTICAL);copy.addView(text(title,15,Color.WHITE));
        TextView description=text(detail,12,Color.rgb(163,184,203));description.setPadding(0,dp(4),dp(8),0);copy.addView(description);
        card.addView(copy,new LinearLayout.LayoutParams(0,-2,1));Switch control=new Switch(this);
        control.setChecked(PreUtils.get(this,key,fallback));control.setOnCheckedChangeListener(listener);card.addView(control);
        card.setOnClickListener(v->control.setChecked(!control.isChecked()));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(10);parent.addView(card,p);
    }
    private void addAction(LinearLayout parent,String title,String detail,View.OnClickListener listener){
        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(16),dp(14),dp(16),dp(14));card.setBackground(panel());
        TextView heading=text(title,15,Color.WHITE);heading.setTypeface(null,Typeface.BOLD);card.addView(heading);
        TextView description=text(detail,12,Color.rgb(163,184,203));description.setPadding(0,dp(4),0,0);card.addView(description);
        card.setClickable(true);card.setFocusable(true);card.setOnClickListener(listener);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(10);parent.addView(card,p);
    }
}