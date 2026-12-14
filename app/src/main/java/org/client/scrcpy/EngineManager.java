package org.client.scrcpy;

import android.content.Context;
import android.text.TextUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import java.util.Locale;

/** Installs only KiwaMirror server packages built for the matching wire protocol. */
public final class EngineManager {
    public static final int PROTOCOL = 1;
    private static final String PREFS = "kiwamirror_engine";
    private static final String SELECTED = "selected_tag";
    private static final String API = "https://api.github.com/repos/leaenojqdo/KiwaMirror/releases?per_page=20";
    private static final long MAX_BYTES = 32L * 1024L * 1024L;

    public static final class Release {
        public final String tag, title, assetName, serverUrl, checksumUrl, metadataUrl;
        public final long size;
        Release(String tag, String title, String serverUrl, String checksumUrl, String metadataUrl, long size) {
            this.tag=tag; this.title=title; this.serverUrl=serverUrl; this.checksumUrl=checksumUrl;
            this.metadataUrl=metadataUrl; this.size=size;
        }
    }
    private EngineManager() { }

    public static String selectedTag(Context c) {
        return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(SELECTED,"");
    }
    public static void selectBundled(Context c) {
        c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().remove(SELECTED).apply();
    }
    public static File getSelectedServerJar(Context c) {
        String tag=selectedTag(c);
        if(TextUtils.isEmpty(tag)) return null;
        File dir=new File(new File(c.getFilesDir(),"engines"),safe(tag));
        File jar=new File(dir,"scrcpy-server.jar"), meta=new File(dir,"kiwamirror-engine.json");
        if(!jar.isFile() || !meta.isFile() || jar.length()==0) return null;
        try {
            JSONObject m=new JSONObject(readText(new FileInputStream(meta)));
            return m.optInt("protocol",-1)==PROTOCOL && m.optLong("serverSize",-1)==jar.length()\n                    && sha256(jar).equals(m.optString("verifiedSha256","")) ? jar : null;
        } catch(Exception e) { return null; }
    }
    public static boolean isInstalled(Context c,String tag) {
        File dir=new File(new File(c.getFilesDir(),"engines"),safe(tag));
        return new File(dir,"scrcpy-server.jar").isFile() && new File(dir,"kiwamirror-engine.json").isFile();
    }

    public static List<Release> fetchReleases() throws Exception {
        HttpURLConnection c=open(API);
        try {
            JSONArray list=new JSONArray(readText(c.getInputStream()));
            List<Release> result=new ArrayList<>();
            for(int i=0;i<list.length();i++) {
                JSONObject r=list.optJSONObject(i);
                if(r==null || r.optBoolean("draft",true)) continue;
                JSONArray assets=r.optJSONArray("assets");
                if(assets==null) continue;
                String jar=null, assetName=null, sum=null, meta=null; long size=0;
                for(int j=0;j<assets.length();j++) {
                    JSONObject a=assets.optJSONObject(j); if(a==null) continue;
                    String name=a.optString("name",""), url=a.optString("browser_download_url","");
                    if(name.startsWith("kiwamirror-server-") && name.endsWith(".jar")) { jar=url; assetName=name; size=a.optLong("size",0); }
                    else if(name.endsWith(".jar.sha256")) sum=url;
                    else if(name.equals("kiwamirror-engine.json")) meta=url;
                }
                if(!TextUtils.isEmpty(jar) && !TextUtils.isEmpty(sum) && !TextUtils.isEmpty(meta)
                        && size>0 && size<=MAX_BYTES) {
                    result.add(new Release(r.optString("tag_name"),r.optString("name",r.optString("tag_name")),assetName,jar,sum,meta,size));
                }
            }
            return result;
        } finally { c.disconnect(); }
    }

    public static File downloadAndInstall(Context context,Release release) throws Exception {
        JSONObject meta=new JSONObject(readUrl(release.metadataUrl));
        if(meta.optInt("protocol",-1)!=PROTOCOL) throw new IllegalStateException("Incompatible KiwaMirror protocol.");\n        if(!release.assetName.equals(meta.optString("asset",""))) throw new IllegalStateException("Release metadata does not match its server asset.");
        if(meta.optInt("appVersionCode",0)<=0 || TextUtils.isEmpty(meta.optString("asset","")))
            throw new IllegalStateException("Invalid engine metadata.");
        String expected=readUrl(release.checksumUrl).trim().split("\\s+")[0].toLowerCase(Locale.US);
        if(!expected.matches("[0-9a-f]{64}")) throw new IllegalStateException("Invalid SHA-256 file.");
        File dir=new File(new File(context.getFilesDir(),"engines"),safe(release.tag));
        if(!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create engine directory.");
        File tmp=new File(dir,"server.download");
        HttpURLConnection c=open(release.serverUrl);
        try(InputStream in=new BufferedInputStream(c.getInputStream()); OutputStream out=new BufferedOutputStream(new FileOutputStream(tmp))) {
            byte[] b=new byte[32768]; int n; long total=0;
            while((n=in.read(b))!=-1) {
                total+=n;
                if(total>MAX_BYTES || (release.size>0 && total>release.size)) throw new IOException("Server package too large.");
                out.write(b,0,n);
            }
            out.flush();
            if(release.size>0 && total!=release.size) throw new IOException("Downloaded size mismatch.");
        } catch(Exception e) { tmp.delete(); throw e; }
        finally { c.disconnect(); }
        String actual=sha256(tmp);
        if(!expected.equals(actual)) { tmp.delete(); throw new SecurityException("SHA-256 verification failed."); }
        try(InputStream in=new FileInputStream(tmp)) {
            if(in.read()!=0x50 || in.read()!=0x4b) { tmp.delete(); throw new IOException("Invalid server package."); }
        }
        File jar=new File(dir,"scrcpy-server.jar"), metaFile=new File(dir,"kiwamirror-engine.json");
        meta.put("serverSize",tmp.length()); meta.put("verifiedSha256",actual);
        File metaTmp=new File(dir,"engine.tmp");
        try(OutputStream out=new FileOutputStream(metaTmp)) { out.write(meta.toString().getBytes("UTF-8")); out.flush(); }
        if(jar.exists() && !jar.delete()) throw new IOException("Cannot replace existing engine.");
        if(!tmp.renameTo(jar)) throw new IOException("Cannot install server package.");
        if(metaFile.exists()) metaFile.delete();
        if(!metaTmp.renameTo(metaFile)) { jar.delete(); throw new IOException("Cannot store engine metadata."); }
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString(SELECTED,release.tag).apply();
        return jar;
    }

    private static String safe(String tag) { return tag==null?"":tag.replaceAll("[^A-Za-z0-9._-]","_"); }
    private static HttpURLConnection open(String address) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        c.setConnectTimeout(12000); c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent","KiwaMirror-EngineManager");
        c.setRequestProperty("Accept","application/vnd.github+json");
        int code=c.getResponseCode();
        if(code<200 || code>=300) { c.disconnect(); throw new IOException("GitHub HTTP "+code); }
        return c;
    }
    private static String readUrl(String url) throws Exception {
        HttpURLConnection c=open(url); try{return readText(c.getInputStream());}finally{c.disconnect();}
    }
    private static String readText(InputStream in) throws Exception {
        try(InputStream input=in; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192]; int n; while((n=input.read(b))!=-1) out.write(b,0,n);
            return out.toString("UTF-8");
        }
    }
    private static String sha256(File file) throws Exception {
        MessageDigest d=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(file)) { byte[] b=new byte[32768]; int n; while((n=in.read(b))!=-1)d.update(b,0,n); }
        StringBuilder s=new StringBuilder(); for(byte b:d.digest())s.append(String.format(Locale.US,"%02x",b&255)); return s.toString();
    }
}