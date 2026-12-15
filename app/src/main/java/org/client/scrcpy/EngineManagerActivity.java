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
    private volatile boolean downloadInProgress = false;
    private int dp(float v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
    private GradientDrawable panel(){GradientDrawable d=new GradientDrawable();d.setColor(Color.rgb(23,36,50));d.setCornerRadius(dp(16));d.setStroke(dp(1),Color.rgb(43,63,82));return d;}
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(Color.rgb(12,20,30));getWindow().setNavigationBarColor(Color.rgb(12,20,30));
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.rgb(12,20,30));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(18),dp(14),dp(18),dp(10));
        TextView back=text("‹",32,Color.WHITE);back.setGravity(Gravity.CENTER);header.addView(back,new LinearLayout.LayoutParams(dp(42),dp(48)));back.setOnClickListener(v->finish());
        LinearLayout titles=new LinearLayout(this);titles.setOrientation(LinearLayout.VERTICAL);titles.setPadding(dp(10),0,0,0);
        TextView title=text(getString(R.string.engine_title),22,Color.WHITE);title.setTypeface(null,Typeface.BOLD);titles.addView(title);
        titles.addView(text(getString(R.string.engine_subtitle),12,Color.rgb(163,184,203)));header.addView(titles);root.addView(header);
        ScrollView scroll=new ScrollView(this);content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(16),dp(4),dp(16),dp(18));scroll.addView(content);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));NavigationDock.attach(this,root,"settings");setContentView(root);load();
    }
    private void load(){
        content.removeAllViews();section(getString(R.string.engine_active_section));
        String selected=EngineManager.selectedTag(this);
        String officialSelected=EngineManager.selectedOfficialTag(this);
        boolean officialActive=EngineManager.isOfficialSelected(this);
        boolean valid=!selected.isEmpty() && EngineManager.isInstalled(this,selected);
        if(officialActive){
            card("Genymobile scrcpy · "+officialSelected,getString(R.string.engine_official_active_desc),
                    v->{EngineManager.selectBundled(this);Toast.makeText(this,R.string.engine_selected_toast,Toast.LENGTH_SHORT).show();load();},
                    getString(R.string.engine_use_builtin));
        }else if(!officialSelected.isEmpty()){
            card(getString(R.string.engine_invalid_title),getString(R.string.engine_invalid_desc),
                    v->{EngineManager.selectBundled(this);load();},getString(R.string.engine_use_builtin));
        }else if(selected.isEmpty()){
            card(getString(R.string.engine_builtin_title),getString(R.string.engine_builtin_desc),null,null);
        }else if(valid){
            card("KiwaMirror · "+selected,getString(R.string.engine_selected_desc),
                    v->{EngineManager.selectBundled(this);Toast.makeText(this,R.string.engine_selected_toast,Toast.LENGTH_SHORT).show();load();},
                    getString(R.string.engine_use_builtin));
        }else{
            card(getString(R.string.engine_invalid_title),getString(R.string.engine_invalid_desc),
                    v->{EngineManager.selectBundled(this);load();},getString(R.string.engine_use_builtin));
        }
        section(getString(R.string.engine_compatible_section));
        loading=text(getString(R.string.engine_loading),13,Color.rgb(163,184,203));content.addView(loading);
        new Thread(()->{try{List<EngineManager.Release> releases=EngineManager.fetchReleases();runOnUiThread(()->showReleases(releases));}
            catch(Exception e){runOnUiThread(()->{if(loading!=null)loading.setText(getString(R.string.engine_load_failed,e.getMessage()));});}
        },"KiwaMirror-EngineCatalog").start();
        section(getString(R.string.engine_official_section));
        TextView officialNote = text(getString(R.string.engine_official_staging_note),12,Color.rgb(163,184,203));
        officialNote.setPadding(dp(4),0,dp(4),dp(8));
        content.addView(officialNote);
        TextView officialLoading = text(getString(R.string.engine_official_loading),13,Color.rgb(163,184,203));
        content.addView(officialLoading);
        new Thread(()->{
            try {
                List<EngineManager.OfficialRelease> releases = EngineManager.fetchOfficialReleases();
                runOnUiThread(()->showOfficialReleases(officialLoading,releases));
            } catch(Exception e) {
                runOnUiThread(()->officialLoading.setText(getString(R.string.engine_official_unavailable)));
            }
        },"KiwaMirror-OfficialReleaseCatalog").start();
        card(getString(R.string.engine_official_title),getString(R.string.engine_official_desc),
                v->{try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://github.com/Genymobile/scrcpy/releases")));}catch(Exception ignored){}},
                getString(R.string.engine_view_official));
    }
    private void showOfficialReleases(TextView loadingView, List<EngineManager.OfficialRelease> releases) {
        if (loadingView == null) return;
        loadingView.setVisibility(View.GONE);
        if (releases.isEmpty()) {
            card(getString(R.string.engine_official_empty),getString(R.string.engine_official_unavailable),null,null);
            return;
        }
        for (EngineManager.OfficialRelease release : releases) {
            boolean installed = EngineManager.isOfficialInstalled(this, release.tag);
            boolean compatible = EngineManager.isOfficialCompatible(release.tag);
            boolean active = compatible && EngineManager.isOfficialSelected(this)
                    && release.tag.equals(EngineManager.selectedOfficialTag(this));
            String detail;
            if (!compatible && installed) {
                detail = getString(R.string.engine_official_unsupported, (int)(release.size / 1024));
            } else {
                detail = getString(installed ? R.string.engine_official_staged : R.string.engine_official_available,
                        (int)(release.size / 1024));
            }
            if (active) detail += " · " + getString(R.string.engine_active);

            View.OnClickListener action = null;
            String actionLabel = null;
            if (!installed) {
                action = v -> downloadOfficialRelease(release);
                actionLabel = getString(R.string.engine_official_download);
            } else if (compatible && !active) {
                action = v -> {
                    try {
                        EngineManager.selectOfficial(this, release.tag);
                        Toast.makeText(this,R.string.engine_official_selected,Toast.LENGTH_SHORT).show();
                        load();
                    } catch (Exception e) {
                        Toast.makeText(this,getString(R.string.engine_install_failed,e.getMessage()),Toast.LENGTH_LONG).show();
                    }
                };
                actionLabel = getString(R.string.engine_official_activate);
            }
            card("scrcpy " + release.tag, detail, active ? null : action, actionLabel);
        }
    }

    private void downloadOfficialRelease(EngineManager.OfficialRelease release) {
        if (downloadInProgress) return;
        downloadInProgress = true;
        Toast.makeText(this,R.string.engine_download_started,Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                EngineManager.downloadOfficialServer(this, release);
                runOnUiThread(() -> { Toast.makeText(this,R.string.engine_official_verified,Toast.LENGTH_LONG).show(); load(); });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this,getString(R.string.engine_install_failed,e.getMessage()),Toast.LENGTH_LONG).show());
            } finally {
                downloadInProgress = false;
            }
        },"Genymobile-ServerDownload").start();
    }

    private void showReleases(List<EngineManager.Release> releases){
        if(loading!=null)loading.setVisibility(View.GONE);
        if(releases.isEmpty()){card(getString(R.string.engine_no_releases_title),getString(R.string.engine_no_releases_desc),null,null);return;}
        for(EngineManager.Release r:releases){
            boolean installed=EngineManager.isInstalled(this,r.tag),active=r.tag.equals(EngineManager.selectedTag(this));
            String detail=getString(installed?R.string.engine_installed:R.string.engine_available);
            if(active)detail+=" · "+getString(R.string.engine_active);
            detail+=" · "+getString(R.string.engine_size_kb,(int)(r.size/1024));
            card(r.title,detail,v->{
                if(installed){
                    EngineManager.selectKiwaMirror(this,r.tag);
                    Toast.makeText(this,R.string.engine_selected_toast,Toast.LENGTH_SHORT).show();load();
                }else{
                    if(downloadInProgress)return;
                    downloadInProgress=true;
                    Toast.makeText(this,R.string.engine_download_started,Toast.LENGTH_SHORT).show();
                    new Thread(()->{
                        try {
                            EngineManager.downloadAndInstall(this,r);
                            runOnUiThread(()->{Toast.makeText(this,R.string.engine_installed_toast,Toast.LENGTH_LONG).show();load();});
                        } catch(Exception e) {
                            runOnUiThread(()->Toast.makeText(this,getString(R.string.engine_install_failed,e.getMessage()),Toast.LENGTH_LONG).show());
                        } finally {
                            downloadInProgress=false;
                        }
                    },"KiwaMirror-EngineDownload").start();
                }
            },installed?(active?getString(R.string.engine_active):getString(R.string.engine_select)):getString(R.string.engine_download));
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