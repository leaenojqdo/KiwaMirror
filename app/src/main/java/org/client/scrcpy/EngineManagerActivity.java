package org.client.scrcpy;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;

/** Browse, verify, select and roll back versioned KiwaMirror server packages. */
public class EngineManagerActivity extends Activity {
    private LinearLayout content;
    private TextView loading;
    private int dp(float v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
    private GradientDrawable panel(){GradientDrawable d=new GradientDrawable();d.setColor(Color.rgb(23,36,50));d.setCornerRadius(dp(16));d.setStroke(dp(1),Color.rgb(43,63,82));return d;}
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(Color.rgb(12,20,30));getWindow().setNavigationBarColor(Color.rgb(12,20,30));
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.rgb(12,20,30));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(18),dp(14),dp(18),dp(10));
        TextView back=text("‹",32,Color.WHITE);back.setGravity(Gravity.CENTER);header.addView(back,new LinearLayout.LayoutParams(dp(42),dp(48)));back.setOnClickListener(v->finish());
        LinearLayout titles=new LinearLayout(this);titles.setOrientation(LinearLayout.VERTICAL);titles.setPadding(dp(10),0,0,0);
        TextView title=text("Engine manager",22,Color.WHITE);title.setTypeface(null,Typeface.BOLD);titles.addView(title);
        titles.addView(text("Versioned KiwaMirror server packages",12,Color.rgb(163,184,203)));header.addView(titles);root.addView(header);
        ScrollView scroll=new ScrollView(this);content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(16),dp(4),dp(16),dp(18));scroll.addView(content);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));NavigationDock.attach(this,root,"settings");setContentView(root);load();
    }
    private void load(){
        content.removeAllViews();section("ACTIVE ENGINE");
        String selected=EngineManager.selectedTag(this);
        card(selected.isEmpty()?"Built-in KiwaMirror engine":"KiwaMirror · "+selected,
                selected.isEmpty()?"Bundled with this app. Kept as a safe recovery option.":"Downloaded privately and verified against its SHA-256 checksum.",
                selected.isEmpty()?null:v->{EngineManager.selectBundled(this);Toast.makeText(this,"Built-in engine selected",Toast.LENGTH_SHORT).show();load();},
                selected.isEmpty()?null:"Use built-in");
        section("COMPATIBLE RELEASES");
        loading=text("Loading public GitHub releases…",13,Color.rgb(163,184,203));content.addView(loading);
        new Thread(()->{try{List<EngineManager.Release> releases=EngineManager.fetchReleases();runOnUiThread(()->showReleases(releases));}
            catch(Exception e){runOnUiThread(()->{if(loading!=null)loading.setText("Could not load releases: "+e.getMessage());});}
        },"KiwaMirror-EngineCatalog").start();
        section("OFFICIAL GENYMOBILE SCRCPY");
        card("Official scrcpy releases",
                "Genymobile server binaries speak a different client/server protocol. They are shown as a reference, not offered for activation until KiwaMirror has a compatible protocol adapter.",
                v->{try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://github.com/Genymobile/scrcpy/releases")));}catch(Exception ignored){}},
                "View official releases");
    }
    private void showReleases(List<EngineManager.Release> releases){
        if(loading!=null)loading.setVisibility(View.GONE);
        if(releases.isEmpty()){card("No compatible packages published yet","A KiwaMirror release must include its server package, checksum and protocol metadata before it can be installed.",null,null);return;}
        for(EngineManager.Release r:releases){
            boolean installed=EngineManager.isInstalled(this,r.tag),active=r.tag.equals(EngineManager.selectedTag(this));
            String detail=(installed?"Installed":"Available")+(active?" · Active":"")+" · "+(r.size/1024)+" KB";
            card(r.title,detail,v->{
                if(installed){getSharedPreferences("kiwamirror_engine",MODE_PRIVATE).edit().putString("selected_tag",r.tag).apply();Toast.makeText(this,"Engine selected",Toast.LENGTH_SHORT).show();load();}
                else{Toast.makeText(this,"Downloading and verifying…",Toast.LENGTH_SHORT).show();new Thread(()->{
                    try{EngineManager.downloadAndInstall(this,r);runOnUiThread(()->{Toast.makeText(this,"Verified engine installed and activated",Toast.LENGTH_LONG).show();load();});}
                    catch(Exception e){runOnUiThread(()->Toast.makeText(this,"Install failed: "+e.getMessage(),Toast.LENGTH_LONG).show());}
                },"KiwaMirror-EngineDownload").start();}
            },installed?(active?"Active":"Select"):"Download");
        }
    }
    private void section(String label){TextView t=text(label,12,Color.rgb(73,185,245));t.setTypeface(null,Typeface.BOLD);t.setPadding(dp(4),dp(18),dp(4),dp(8));content.addView(t);}
    private void card(String title,String detail,View.OnClickListener action,String actionLabel){
        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(16),dp(14),dp(16),dp(14));card.setBackground(panel());
        TextView heading=text(title,16,Color.WHITE);heading.setTypeface(null,Typeface.BOLD);card.addView(heading);
        TextView body=text(detail,12,Color.rgb(163,184,203));body.setPadding(0,dp(6),0,dp(8));card.addView(body);
        if(action!=null&&actionLabel!=null){Button button=new Button(this);button.setText(actionLabel);button.setOnClickListener(action);card.addView(button,new LinearLayout.LayoutParams(-1,-2));}
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(10);content.addView(card,p);
    }
}