package org.client.scrcpy;

import android.content.Context;
import android.text.TextUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

public final class SavedDeviceStore {
    private static final String PREFS = "kiwamirror_saved_devices";
    private static final String LIST = "devices";
    private SavedDeviceStore() {}
    private static JSONArray read(Context c) {
        try { return new JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LIST, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public static synchronized List<JSONObject> all(Context c) {
        JSONArray a = read(c); List<JSONObject> out = new ArrayList<>();
        for (int i=0;i<a.length();i++) { JSONObject o=a.optJSONObject(i); if(o!=null) out.add(o); }
        return out;
    }
    public static synchronized JSONObject find(Context c, String id) {
        if (TextUtils.isEmpty(id)) return null;
        for (JSONObject o: all(c)) if (id.equals(o.optString("id"))) return o;
        return null;
    }
    private static void write(Context c, JSONArray a) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LIST,a.toString()).apply();
    }
    public static synchronized void saveConnected(Context c,String id,String model,String manufacturer,JSONObject settings) {
        if(TextUtils.isEmpty(id)) return;
        JSONArray old=read(c), next=new JSONArray(); JSONObject item=null;
        for(int i=0;i<old.length();i++){JSONObject o=old.optJSONObject(i);if(o==null)continue;if(id.equals(o.optString("id")))item=o;else next.put(o);}
        if(item==null)item=new JSONObject();
        try {
            item.put("id",id);
            if(TextUtils.isEmpty(item.optString("name")))item.put("name",!TextUtils.isEmpty(model)?model:id);
            if(!TextUtils.isEmpty(model))item.put("model",model);
            if(!TextUtils.isEmpty(manufacturer))item.put("manufacturer",manufacturer);
            item.put("last_connected",System.currentTimeMillis());
            if(settings!=null)item.put("settings",settings);
            next.put(0,item);
        }catch(JSONException ignored){}
        write(c,next);
    }
    public static synchronized void updateSettings(Context c,String id,JSONObject settings) {
        JSONArray a=read(c);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id"))){try{o.put("settings",settings);}catch(JSONException ignored){}write(c,a);return;}}
    }
    public static synchronized void updateThumbnail(Context c,String id,String path) {
        JSONArray a=read(c);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id"))){try{o.put("thumbnail",path);}catch(JSONException ignored){}write(c,a);return;}}
    }
    public static synchronized void rename(Context c,String id,String name) {
        JSONArray a=read(c);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id"))){try{o.put("name",name.trim());}catch(JSONException ignored){}write(c,a);return;}}
    }
    public static synchronized void remove(Context c,String id) {
        JSONArray a=read(c),next=new JSONArray();for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&!id.equals(o.optString("id")))next.put(o);}write(c,next);
    }
}