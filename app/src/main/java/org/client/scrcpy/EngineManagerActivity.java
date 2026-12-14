package org.client.scrcpy;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fetches official Genymobile release metadata and stages verified server artifacts.
 * Staging is intentionally separate from activation: a matching client protocol adapter
 * is required before an upstream server can replace the embedded KiwaMirror engine.
 */
public class EngineManagerActivity extends Activity {
    private static final String RELEASES_URL =
            "https://api.github.com/repos/Genymobile/scrcpy/releases?per_page=12";
    private static final String OFFICIAL_DOWNLOAD_PREFIX =
            "https://github.com/Genymobile/scrcpy/releases/download/";
    private static final int MAX_DOWNLOAD_BYTES = 10 * 1024 * 1024;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout releaseList;
    private TextView status;
    private Button refresh;

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        render();
        loadReleases();
    }

    private void render() {
        getWindow().setStatusBarColor(Color.rgb(12, 20, 30));
        getWindow().setNavigationBarColor(Color.rgb(12, 20, 30));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(12, 20, 30));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView back = text("‹", 32, Color.WHITE);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(48)));
        TextView title = text("Engines and versions", 20, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        header.addView(title);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(6), dp(16), dp(20));

        LinearLayout active = card();
        TextView activeTitle = text("Active engine · KiwaMirror", 16, Color.WHITE);
        activeTitle.setTypeface(null, Typeface.BOLD);
        active.addView(activeTitle);
        active.addView(text("The embedded KiwaMirror client/server pair remains active and is kept as the safe fallback.",
                13, Color.rgb(163, 184, 203)));
        content.addView(active);

        LinearLayout notice = card();
        notice.setBackground(background(Color.rgb(39, 47, 57), Color.rgb(92, 110, 128)));
        notice.addView(text("Compatibility notice", 14, Color.rgb(255, 218, 145)));
        notice.addView(text("Official scrcpy downloads contain the Android server component. They cannot be activated on their own: each release needs a matching client and protocol adapter. Downloaded files are staged and SHA-256 verified; the active engine is not changed.",
                12, Color.rgb(218, 224, 231)));
        LinearLayout.LayoutParams noticeParams = new LinearLayout.LayoutParams(-1, -2);
        noticeParams.topMargin = dp(10);
        content.addView(notice, noticeParams);

        LinearLayout releaseHeader = new LinearLayout(this);
        releaseHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView releaseTitle = text("Official Genymobile releases", 16, Color.WHITE);
        releaseTitle.setTypeface(null, Typeface.BOLD);
        releaseHeader.addView(releaseTitle, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = new Button(this);
        refresh.setText("Refresh");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(v -> loadReleases());
        releaseHeader.addView(refresh);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, -2);
        headerParams.topMargin = dp(20);
        headerParams.bottomMargin = dp(6);
        content.addView(releaseHeader, headerParams);

        status = text("Loading official release list…", 13, Color.rgb(163, 184, 203));
        status.setPadding(dp(2), dp(4), dp(2), dp(10));
        content.addView(status);
        releaseList = new LinearLayout(this);
        releaseList.setOrientation(LinearLayout.VERTICAL);
        content.addView(releaseList);

        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private LinearLayout card() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(14), dp(13), dp(14), dp(13));
        view.setBackground(background(Color.rgb(23, 36, 50), Color.rgb(41, 59, 78)));
        return view;
    }

    private GradientDrawable background(int fill, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(15));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void loadReleases() {
        if (refresh != null) refresh.setEnabled(false);
        if (status != null) status.setText("Contacting GitHub…");
        io.execute(() -> {
            try {
                JSONArray releases = new JSONArray(readUrl(RELEASES_URL, "application/vnd.github+json"));
                List<ReleaseAsset> assets = new ArrayList<>();
                for (int i = 0; i < releases.length(); i++) {
                    JSONObject release = releases.optJSONObject(i);
                    if (release == null || release.optBoolean("draft", false)) continue;
                    String tag = release.optString("tag_name", "");
                    JSONArray list = release.optJSONArray("assets");
                    if (tag.isEmpty() || list == null) continue;
                    String expectedName = "scrcpy-server-" + tag;
                    for (int j = 0; j < list.length(); j++) {
                        JSONObject asset = list.optJSONObject(j);
                        if (asset == null || !expectedName.equals(asset.optString("name"))) continue;
                        assets.add(new ReleaseAsset(tag,
                                asset.optString("browser_download_url", ""),
                                asset.optString("digest", ""),
                                asset.optLong("size", 0),
                                release.optBoolean("prerelease", false)));
                        break;
                    }
                }
                main.post(() -> showReleases(assets));
            } catch (Exception e) {
                main.post(() -> {
                    if (status != null) status.setText("Could not load releases: " + e.getMessage());
                    if (refresh != null) refresh.setEnabled(true);
                });
            }
        });
    }

    private void showReleases(List<ReleaseAsset> assets) {
        if (isFinishing()) return;
        releaseList.removeAllViews();
        if (assets.isEmpty()) {
            status.setText("No compatible server assets were found in the official release feed.");
        } else {
            status.setText(assets.size() + " official server releases found.");
            for (ReleaseAsset asset : assets) releaseList.addView(releaseCard(asset));
        }
        if (refresh != null) refresh.setEnabled(true);
    }

    private View releaseCard(ReleaseAsset asset) {
        LinearLayout item = card();
        TextView title = text("scrcpy " + asset.tag + (asset.prerelease ? " · prerelease" : ""),
                15, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        item.addView(title);
        String size = asset.size > 0
                ? String.format(Locale.US, "%.0f KB", asset.size / 1024.0)
                : "size unknown";
        item.addView(text("Android server component · " + size, 12,
                Color.rgb(163, 184, 203)));
        File existing = stagedFile(asset.tag);
        boolean verified = isVerified(existing, asset.sha256);
        Button download = new Button(this);
        download.setAllCaps(false);
        download.setText(verified ? "Verified and staged" : "Download and verify SHA-256");
        download.setEnabled(!verified && validAsset(asset));
        download.setOnClickListener(v -> download(asset, download));
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, -2);
        buttonParams.topMargin = dp(8);
        item.addView(download, buttonParams);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(10);
        item.setLayoutParams(params);
        return item;
    }

    private boolean validAsset(ReleaseAsset asset) {
        return asset.url.startsWith(OFFICIAL_DOWNLOAD_PREFIX)
                && asset.sha256.matches("(?i)[0-9a-f]{64}")
                && asset.size > 0 && asset.size <= MAX_DOWNLOAD_BYTES;
    }

    private void download(ReleaseAsset asset, Button button) {
        button.setEnabled(false);
        button.setText("Downloading…");
        status.setText("Downloading " + asset.tag + " from official GitHub release assets…");
        io.execute(() -> {
            try {
                File target = stagedFile(asset.tag);
                File parent = target.getParentFile();
                if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
                    throw new IOException("Could not create private engine storage");
                }
                File temporary = new File(parent, "scrcpy-server.jar.part");
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                HttpURLConnection connection = (HttpURLConnection) new URL(asset.url).openConnection();
                connection.setInstanceFollowRedirects(true);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("User-Agent", "KiwaMirror-Android");
                connection.setRequestProperty("Accept", "application/octet-stream");
                try {
                    int code = connection.getResponseCode();
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw new IOException("GitHub download returned HTTP " + code);
                    }
                    long total = 0;
                    try (InputStream input = connection.getInputStream();
                         FileOutputStream output = new FileOutputStream(temporary)) {
                        byte[] buffer = new byte[16384];
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            total += count;
                            if (total > MAX_DOWNLOAD_BYTES || total > asset.size) {
                                throw new IOException("Downloaded asset exceeded its declared size");
                            }
                            digest.update(buffer, 0, count);
                            output.write(buffer, 0, count);
                        }
                        output.flush();
                        output.getFD().sync();
                    }
                } finally {
                    connection.disconnect();
                }
                String actual = toHex(digest.digest());
                if (!actual.equalsIgnoreCase(asset.sha256)) {
                    temporary.delete();
                    throw new IOException("SHA-256 mismatch; staged file was discarded");
                }
                if (target.exists() && !target.delete()) {
                    temporary.delete();
                    throw new IOException("Could not replace previous staged file");
                }
                if (!temporary.renameTo(target)) {
                    temporary.delete();
                    throw new IOException("Could not finalize verified server file");
                }
                main.post(() -> {
                    if (isFinishing()) return;
                    status.setText("Verified " + asset.tag + " and saved it in private app storage. It is staged, not activated.");
                    button.setText("Verified and staged");
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isFinishing()) return;
                    status.setText("Download failed: " + e.getMessage());
                    button.setText("Retry download");
                    button.setEnabled(true);
                });
            }
        });
    }

    private String readUrl(String address, String accept) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "KiwaMirror-Android");
        connection.setRequestProperty("Accept", accept);
        try {
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("GitHub API returned HTTP " + code);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    if (output.size() > 4 * 1024 * 1024) throw new IOException("Release feed is too large");
                }
                return output.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private File stagedFile(String tag) {
        String safeTag = tag.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(new File(new File(getFilesDir(), "engine-staging"),
                "genymobile"), safeTag + "/scrcpy-server.jar");
    }

    private boolean isVerified(File file, String expected) {
        if (!file.isFile() || !expected.matches("(?i)[0-9a-f]{64}")) return false;
        try (InputStream input = new java.io.FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            return toHex(digest.digest()).equalsIgnoreCase(expected);
        } catch (Exception ignored) {
            return false;
        }
    }

    private String toHex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format(Locale.US, "%02x", value & 0xff));
        return out.toString();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private static final class ReleaseAsset {
        final String tag;
        final String url;
        final String sha256;
        final long size;
        final boolean prerelease;

        ReleaseAsset(String tag, String url, String digest, long size, boolean prerelease) {
            this.tag = tag;
            this.url = url;
            this.sha256 = digest.startsWith("sha256:") ? digest.substring(7) : "";
            this.size = size;
            this.prerelease = prerelease;
        }
    }
}
