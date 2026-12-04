package com.glass.chat;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** Version manifest fetch, APK download and PackageInstaller hand-off. */
public final class Updater {
    public static final String ACTION_INSTALL_RESULT = "com.glass.chat.INSTALL_RESULT";

    private Updater() {}

    public static JSONObject fetch(String endpoint) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "GlassChat-Updater");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            StringBuilder body = new StringBuilder();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    body.append(new String(buffer, 0, read, "UTF-8"));
                }
            }
            JSONObject json = new JSONObject(body.toString());
            String apkUrl = json.optString("apkUrl", "");
            if (apkUrl.length() > 0 && !apkUrl.startsWith("http")) {
                json.put("apkUrl", new URL(new URL(endpoint), apkUrl).toString());
            }
            return json;
        } finally {
            conn.disconnect();
        }
    }

    public static String currentVersionName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception error) {
            return "?";
        }
    }

    public static int currentVersionCode(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (Exception error) {
            return 0;
        }
    }

    public static File download(Context context, JSONObject manifest) throws Exception {
        String url = manifest.getString("apkUrl");
        String expected = manifest.optString("sha256", "").toLowerCase(Locale.ROOT);

        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        File target = new File(dir, "update.apk");
        File temp = new File(dir, "update.apk.part");

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "GlassChat-Updater");

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             OutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
            }
        } finally {
            conn.disconnect();
        }

        String actual = toHex(digest.digest());
        if (expected.length() > 0 && !expected.equals(actual)) {
            temp.delete();
            throw new Exception("校验失败，文件可能被替换");
        }
        if (target.exists()) target.delete();
        if (!temp.renameTo(target)) throw new Exception("无法保存安装包");
        return target;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) builder.append(String.format(Locale.ROOT, "%02x", value));
        return builder.toString();
    }

    public static boolean canInstall(Activity activity) {
        return activity.getPackageManager().canRequestPackageInstalls();
    }

    public static void openInstallPermission(Activity activity) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
        activity.startActivity(intent);
    }

    public static void install(Activity activity, File apk) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(ApkProvider.uriFor(apk), ApkProvider.MIME);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
    }
}
