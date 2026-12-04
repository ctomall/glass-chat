package com.glass.chat;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.net.URL;

public class MainActivity extends Activity {
    private static final String PREFS = "glass";
    private static final String KEY_URL = "server_url";
    private static final String KEY_UPDATE_SOURCE = "update_source";
    private static final int BG = 0xFF08080E;
    private static final int PANEL_BG = 0xFF16162A;
    private static final long LOAD_TIMEOUT_MS = 8_000L;
    private static final int BRIDGE_PORT = 8788;

    private WebView web;
    private LinearLayout panel;
    private LinearLayout actionRow;
    private TextView panelText;
    private String currentUrl;
    private boolean pageFinished;
    private boolean failed;
    private boolean updateBusy;
    private boolean localMode;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_PICK = 1002;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable timeout = new Runnable() {
        @Override
        public void run() {
            if (!pageFinished) {
                failed = true;
                showError("加载超时，服务没有响应");
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        web = new WebView(this);
        web.setBackgroundColor(BG);
        WebView.setWebContentsDebuggingEnabled(true);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageFinished = true;
                handler.removeCallbacks(timeout);
                // A failed load also "finishes"; keep the panel in that case.
                if (!failed) hidePanel();
                if (url != null && url.contains("127.0.0.1")) localMode = true;
                if (localMode) {
                    // Embedded mode has no remote server and no update source,
                    // so the controls implying either would only mislead.
                    view.evaluateJavascript(
                            "['.apk-link','#server-btn'].forEach(function(s){"
                                    + "var e=document.querySelector(s);if(e){e.style.display='none';}});",
                            null);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    handler.removeCallbacks(timeout);
                    failed = true;
                    showError("连不上服务（" + error.getErrorCode() + "）");
                }
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                handler.removeCallbacks(timeout);
                failed = true;
                showError("连不上服务（" + errorCode + "）");
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request != null && request.isForMainFrame() && response != null
                        && response.getStatusCode() >= 400) {
                    handler.removeCallbacks(timeout);
                    failed = true;
                    showError("服务返回 HTTP " + response.getStatusCode());
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                failed = true;
                showError("页面进程被系统回收");
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    view.loadUrl(url);
                    return true;
                }
                return false;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                String type = "*/*";
                String[] accept = params.getAcceptTypes();
                if (accept != null && accept.length > 0 && accept[0] != null && !accept[0].isEmpty()) {
                    String first = accept[0].split(",")[0].trim();
                    if (!first.isEmpty()) {
                        type = first;
                    }
                }
                intent.setType(type);
                try {
                    startActivityForResult(Intent.createChooser(intent, "选择图片"), FILE_PICK);
                    return true;
                } catch (Exception error) {
                    fileCallback = null;
                    return false;
                }
            }
        });
        web.addJavascriptInterface(new Shell(), "AndroidShell");

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        panel = buildPanel();
        panel.setVisibility(View.GONE);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        root.addView(panel, panelParams);

        setContentView(root);
        android.util.Log.i("GlassChat", "native bridge: " + WaNative.version());

        if (WaNative.isLoaded()) {
            unpackWebAssets();
            requestNotificationPermission();
            BridgeService.start(this);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    android.util.Log.i("GlassChat", "bridge status: " + shortStatus(WaNative.status()));
                    handler.postDelayed(this, 5000L);
                }
            }, 5000L);
            // The embedded HTTP server starts before the bot connects, but give
            // it a beat so the first paint is not an error page.
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    load("http://127.0.0.1:" + BRIDGE_PORT + "/");
                }
            }, 700L);
        } else {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedUrl = prefs.getString(KEY_URL, "");
            if (savedUrl == null || savedUrl.length() == 0) savedUrl = getString(R.string.default_url);
            load(savedUrl);
        }

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                checkForUpdate(false);
            }
        }, 4000L);
    }

    private LinearLayout buildPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(PANEL_BG);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);

        panelText = new TextView(this);
        panelText.setTextColor(0xFFF5F5FA);
        panelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        panelText.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        box.addView(panelText);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        actionRow = row;

        row.addView(button("重试", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                load(currentUrl);
            }
        }));
        row.addView(button("改地址", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askUrl(currentUrl, true);
            }
        }));
        row.addView(button("关闭", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePanel();
            }
        }));

        box.addView(row);
        return box;
    }

    private TextView button(String label, View.OnClickListener listener) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(0xFFD2B9FF);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setPadding(dp(14), dp(8), dp(14), dp(8));
        view.setOnClickListener(listener);
        return view;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private void load(String url) {
        if (url == null || url.length() == 0) return;
        currentUrl = url;
        pageFinished = false;
        failed = false;
        showLoading();
        web.loadUrl(url);
        handler.removeCallbacks(timeout);
        handler.postDelayed(timeout, LOAD_TIMEOUT_MS);
    }

    private String hostOf() {
        return currentUrl == null ? "" : currentUrl.replaceAll("\\?.*$", "");
    }

    private void showLoading() {
        panelText.setText("正在连接 " + hostOf() + "…");
        actionRow.setVisibility(View.GONE);
        panel.setVisibility(View.VISIBLE);
    }

    private void showError(String message) {
        panelText.setText(message + "\n" + hostOf() + "\n手机和电脑要在同一个 Wi-Fi 下");
        actionRow.setVisibility(View.VISIBLE);
        panel.setVisibility(View.VISIBLE);
    }

    private void hidePanel() {
        panel.setVisibility(View.GONE);
    }

    private void unpackWebAssets() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int currentVersion = Updater.currentVersionCode(this);
        if (prefs.getInt("web_assets_version", -1) == currentVersion) {
            return;
        }
        java.io.File target = new java.io.File(getFilesDir(), "web");
        if (!target.exists() && !target.mkdirs()) {
            return;
        }
        try {
            String[] names = getAssets().list("web");
            if (names == null || names.length == 0) {
                return;
            }
            for (String name : names) {
                java.io.File out = new java.io.File(target, name);
                try (java.io.InputStream input = getAssets().open("web/" + name);
                     java.io.OutputStream output = new java.io.FileOutputStream(out)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        output.write(buffer, 0, read);
                    }
                }
            }
            prefs.edit().putInt("web_assets_version", currentVersion).apply();
            android.util.Log.i("GlassChat", "unpacked " + names.length + " web assets");
        } catch (Exception error) {
            android.util.Log.w("GlassChat", "web asset unpack failed: " + error.getMessage());
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 1001);
        }
    }

    /** QR payloads are huge; keep logcat readable. */
    private static String shortStatus(String json) {
        if (json == null) return "null";
        return json.length() <= 220 ? json : json.substring(0, 220) + "…";
    }

    // ------------------------------------------------------------ updates

    /**
     * Update manifest: user-configured source wins, then the build-time URL.
     * GitHub is just one kind of URL — `owner/repo` is expanded to the raw
     * update.json on the default branch.
     */
    private String updateEndpoint() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = prefs.getString(KEY_UPDATE_SOURCE, "");
        if (saved != null && saved.trim().length() > 0) return saved.trim();
        String configured = getString(R.string.update_url);
        if (configured != null && configured.trim().length() > 0) return configured.trim();
        return null;
    }

    /** `owner/repo` or a full URL; stored verbatim after normalisation. */
    private void askUpdateSource() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final EditText input = new EditText(this);
        input.setText(prefs.getString(KEY_UPDATE_SOURCE, ""));
        input.setHint("owner/repo 或 https://…/update.json");
        input.setTextColor(0xFFF5F5FA);
        input.setHintTextColor(0x88FFFFFF);

        new AlertDialog.Builder(this)
                .setTitle("更新源")
                .setMessage("填 GitHub 仓库（owner/repo），或直接填 update.json 的完整地址")
                .setView(input)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String value = input.getText().toString().trim();
                        if (value.length() == 0) {
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .remove(KEY_UPDATE_SOURCE).apply();
                            toast("已清空更新源");
                            return;
                        }
                        if (!value.contains("://")) {
                            value = "https://raw.githubusercontent.com/" + value + "/main/update.json";
                        }
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString(KEY_UPDATE_SOURCE, value).apply();
                        toast("更新源已保存");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void checkForUpdate(final boolean manual) {
        if (updateBusy) return;
        final String endpoint = updateEndpoint();
        if (endpoint == null) {
            if (manual) {
                toast("还没有配置更新源");
                askUpdateSource();
            }
            return;
        }
        updateBusy = true;
        if (manual) toast("正在检查更新…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject manifest = Updater.fetch(endpoint);
                    final int remote = manifest.optInt("versionCode", 0);
                    final int local = Updater.currentVersionCode(MainActivity.this);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateBusy = false;
                            if (remote > local) showUpdateDialog(manifest);
                            else if (manual) toast("已是最新版本 v" + Updater.currentVersionName(MainActivity.this));
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateBusy = false;
                            if (manual) toast("检查更新失败：" + error.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void showUpdateDialog(final JSONObject manifest) {
        String version = manifest.optString("versionName", "新版本");
        long size = manifest.optLong("size", 0);
        String notes = manifest.optString("notes", "");
        StringBuilder message = new StringBuilder();
        if (size > 0) message.append("大小 ").append(size / 1024).append(" KB\n");
        message.append(notes.length() > 0 ? notes : "包含若干修复与改进");
        message.append("\n\n当前版本 v").append(Updater.currentVersionName(this));

        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + version)
                .setMessage(message.toString())
                .setPositiveButton("立即更新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startDownload(manifest);
                    }
                })
                .setNegativeButton("稍后", null)
                .show();
    }

    private void startDownload(final JSONObject manifest) {
        if (updateBusy) return;
        updateBusy = true;
        toast("正在下载更新…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final File apk = Updater.download(MainActivity.this, manifest);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateBusy = false;
                            if (!Updater.canInstall(MainActivity.this)) {
                                toast("请允许「安装未知应用」后重试");
                                Updater.openInstallPermission(MainActivity.this);
                                return;
                            }
                            try {
                                Updater.install(MainActivity.this, apk);
                            } catch (Exception error) {
                                android.util.Log.e("GlassChat", "install failed", error);
                                toast("调起安装失败：" + error.getMessage());
                            }
                        }
                    });
                } catch (final Exception error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateBusy = false;
                            toast("下载失败：" + error.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void askUrl(String preset, boolean cancelable) {
        final EditText input = new EditText(this);
        input.setText(preset);
        input.setSelection(input.getText().length());
        input.setHint("http://192.168.1.10:8787/?token=...");
        input.setTextColor(0xFFF5F5FA);
        input.setHintTextColor(0x88FFFFFF);

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("服务地址");
        builder.setMessage("填电脑上 node src/server.mjs 打印的 phone 地址");
        builder.setView(input);
        builder.setCancelable(cancelable);
        builder.setPositiveButton("连接", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String value = input.getText().toString().trim();
                if (value.length() == 0) return;
                if (!value.startsWith("http")) value = "http://" + value;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_URL, value).apply();
                load(value);
            }
        });
        if (cancelable) builder.setNegativeButton("取消", null);
        builder.show();
    }

    private class Shell {
        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    askUrl(currentUrl, true);
                }
            });
        }

        @JavascriptInterface
        public void reload() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    load(currentUrl);
                }
            });
        }

        @JavascriptInterface
        public void checkUpdate() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    checkForUpdate(true);
                }
            });
        }

        @JavascriptInterface
        public String bridgeVersion() {
            return WaNative.version();
        }

        @JavascriptInterface
        public void resetSession() {
            android.util.Log.w("GlassChat", "resetting WhatsApp session store");
            String[] names = { "wa_mobile.db", "wa_mobile.db-wal", "wa_mobile.db-shm", "phone_id" };
            for (String name : names) {
                File file = new File(getFilesDir(), name);
                if (file.exists() && !file.delete()) {
                    android.util.Log.w("GlassChat", "could not delete " + name);
                }
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    Intent relaunch = getPackageManager().getLaunchIntentForPackage(getPackageName());
                    if (relaunch != null) {
                        relaunch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(relaunch);
                    }
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            }, 400L);
        }

        @JavascriptInterface
        public String startVoice() {
            String result = VoiceRecorder.start(MainActivity.this);
            if ("permission".equals(result)) {
                requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, 1003);
            }
            return result;
        }

        @JavascriptInterface
        public String stopVoice(String chat) {
            return VoiceRecorder.stopAndSend(MainActivity.this, chat, BRIDGE_PORT, null);
        }

        @JavascriptInterface
        public String voiceSeconds() {
            return String.valueOf(VoiceRecorder.elapsedSeconds());
        }

        @JavascriptInterface
        public void copyDiagnostics(String text) {
            ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager != null) {
                manager.setPrimaryClip(ClipData.newPlainText("glass-chat", text));
            }
        }

        @JavascriptInterface
        public String appVersion() {
            return Updater.currentVersionName(MainActivity.this)
                    + " (" + Updater.currentVersionCode(MainActivity.this) + ")";
        }

        @JavascriptInterface
        public void configureUpdate() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    askUpdateSource();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_PICK) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[] { data.getData() };
            }
            if (fileCallback != null) {
                fileCallback.onReceiveValue(result);
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        web.evaluateJavascript("(window.__back && window.__back()) ? '1' : '0'",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        boolean handled = value != null && value.contains("1");
                        if (handled) return;
                        if (web.canGoBack()) web.goBack();
                        else moveTaskToBack(true);
                    }
                });
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timeout);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
