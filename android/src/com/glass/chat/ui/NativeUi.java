package com.glass.chat.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.glass.chat.MainActivity;
import com.glass.chat.Updater;
import com.glass.chat.VoiceRecorder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Native shell: pairing, chat list, thread and settings, all framework Views.
 * Talks to the embedded bridge over loopback HTTP.
 */
public final class NativeUi {
    private static final int BG = Color.parseColor("#08080E");
    private static final int TEXT = Color.parseColor("#F2F2F7");
    private static final int MUTED = Color.parseColor("#9A9AA8");
    private static final int ACCENT = Color.parseColor("#9B7BFF");
    private static final int CARD = Color.parseColor("#16161F");

    private final Activity host;
    private final FrameLayout content;
    private final TextView title;
    private final TextView subtitle;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private String screen = "boot";
    private String activeChat;
    private String activeName;
    private boolean booted;
    private ImageView qrImage;
    private TextView pairState;
    private TextView pairNet;
    private TextView pairStore;
    private Message pendingQuote;
    private final java.util.Map<String, Switch> toggles = new java.util.HashMap<>();
    private boolean syncingToggles;

    public NativeUi(Activity host) {
        this.host = host;

        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(18), dp(14), dp(10), dp(10));

        LinearLayout titles = new LinearLayout(host);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        title = new TextView(host);
        title.setText("Glass Chat");
        title.setTextColor(TEXT);
        title.setTextSize(20f);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        subtitle = new TextView(host);
        subtitle.setTextColor(MUTED);
        subtitle.setTextSize(12f);

        titles.setOnClickListener(v -> onHeaderClick());
        titles.addView(title);
        titles.addView(subtitle);
        bar.addView(titles);

        TextView settings = iconButton("⚙");
        settings.setOnClickListener(v -> showSettings());
        bar.addView(settings);

        root.addView(bar);

        content = new FrameLayout(host);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        host.setContentView(root);
    }

    /* ------------------------------------------------------------ session */

    public void start() {
        refreshSession();
    }

    private void refreshSession() {
        new Thread(() -> {
            JSONObject payload = null;
            try {
                payload = BridgeApi.get("/api/session");
            } catch (Exception ignored) {
                // bridge still starting
            }
            final JSONObject snapshot = payload;
            handler.post(() -> {
                applySession(snapshot);
                handler.postDelayed(this::refreshSession, 2500);
            });
        }).start();
    }

    private void applySession(JSONObject payload) {
        JSONObject session = payload == null ? null : payload.optJSONObject("session");
        String status = session == null ? "idle" : session.optString("status", "idle");
        boolean linked = session != null && session.optBoolean("linked");
        long storeBytes = session == null ? 0 : session.optLong("storeBytes");

        int chatCount = payload == null ? 0 : payload.optInt("chats");
        if ("open".equals(status) || chatCount > 0) {
            // Only auto-navigate on first entry; never yank the user out of a
            // screen they opened themselves.
            if ("pair".equals(screen) || "boot".equals(screen)) {
                showChats();
            }
            return;
        }
        if (!"pair".equals(screen) || !booted) {
            showPairing(status, linked, storeBytes, session == null ? "" : session.optString("net"));
            booted = true;
        } else {
            showPairing(status, linked, storeBytes, session == null ? "" : session.optString("net"));
        }
    }

    /** Returns true when the back press was consumed by an inner screen. */
    public boolean handleBack() {
        if ("thread".equals(screen) || "settings".equals(screen)) {
            showChats();
            return true;
        }
        return false;
    }

    /* ------------------------------------------------------------ pairing */

    private void showPairing(String status, boolean linked, long storeBytes, String net) {
        if ("pair".equals(screen) && pairState != null) {
            pairState.setText(label(status, linked));
            if (pairNet != null) pairNet.setText(netText(net));
            if (pairStore != null) pairStore.setText(storeText(storeBytes));
            return;
        }
        screen = "pair";
        setHeader("Glass Chat", "");

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(24), dp(24), dp(24), dp(24));

        TextView state = new TextView(host);
        pairState = state;
        state.setText(label(status, linked));
        state.setTextColor(ACCENT);
        state.setTextSize(18f);
        state.setGravity(Gravity.CENTER);

        TextView netView = new TextView(host);
        pairNet = netView;
        netView.setText(netText(net));
        netView.setTextColor(MUTED);
        netView.setTextSize(12f);
        netView.setGravity(Gravity.CENTER);
        netView.setPadding(0, dp(8), 0, 0);

        TextView storeView = new TextView(host);
        pairStore = storeView;
        storeView.setText(storeText(storeBytes));
        storeView.setTextColor(MUTED);
        storeView.setTextSize(12f);
        storeView.setGravity(Gravity.CENTER);
        storeView.setPadding(0, dp(4), 0, dp(20));

        qrImage = new ImageView(host);
        qrImage.setBackground(roundBg(Color.WHITE, dp(16)));
        qrImage.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(dp(220), dp(220));
        qrParams.bottomMargin = dp(18);

        Button web = pill("打开网页界面");
        web.setOnClickListener(v -> host.startActivity(new Intent(host, MainActivity.class)));

        Button reset = pill("删除本机登录记录");
        reset.setOnClickListener(v -> resetSession());

        box.addView(qrImage, qrParams);
        box.addView(state);
        box.addView(netView);
        box.addView(storeView);
        box.addView(web);
        box.addView(reset);

        content.removeAllViews();
        content.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refreshQr();
    }

    private void refreshQr() {
        if (!"pair".equals(screen)) {
            return;
        }
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                byte[] bytes = BridgeApi.getBytes("/api/qr.png");
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (Exception ignored) {
                // no QR yet (or bridge just restarted)
            }
            final Bitmap image = bitmap;
            handler.post(() -> {
                if (image != null && qrImage != null) {
                    qrImage.setImageBitmap(image);
                }
                handler.postDelayed(this::refreshQr, 2500);
            });
        }).start();
    }

    private String label(String status, boolean linked) {
        switch (status) {
            case "open":
                return "已连接";
            case "qr":
            case "pairing":
                return "等待扫码";
            case "connecting":
                return linked ? "正在重连…" : "正在连接 WhatsApp…";
            default:
                return status.startsWith("error") || status.startsWith("failed")
                        ? "连接失败"
                        : "准备中…";
        }
    }

    private String netText(String net) {
        return net == null || net.isEmpty() ? "" : "网络：" + net;
    }

    private String storeText(long bytes) {
        return bytes > 0
                ? "登录记录 " + Math.max(1, Math.round(bytes / 1024f)) + " KB"
                : "尚无登录记录";
    }

    private void resetSession() {
        String[] names = {"wa_mobile.db", "wa_mobile.db-wal", "wa_mobile.db-shm", "phone_id", "linked"};
        for (String name : names) {
            java.io.File file = new java.io.File(host.getFilesDir(), name);
            if (file.exists()) {
                file.delete();
            }
        }
        Toast.makeText(host, "已清空，正在重启", Toast.LENGTH_SHORT).show();
        handler.postDelayed(() -> {
            Intent relaunch = host.getPackageManager().getLaunchIntentForPackage(host.getPackageName());
            if (relaunch != null) {
                relaunch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                host.startActivity(relaunch);
            }
            android.os.Process.killProcess(android.os.Process.myPid());
        }, 350L);
    }

    /* -------------------------------------------------------------- chats */

    private void showChats() {
        screen = "chats";
        activeChat = null;
        setHeader("会话", "");

        ListView list = new ListView(host);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setBackgroundColor(BG);
        ChatAdapter adapter = new ChatAdapter(new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Chat row = adapter.rows.get(position);
            showThread(row.jid, row.name);
        });

        content.removeAllViews();
        content.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadChats(adapter, list);
    }

    private void loadChats(ChatAdapter adapter, ListView list) {
        new Thread(() -> {
            List<Chat> rows = new ArrayList<>();
            try {
                JSONObject result = BridgeApi.get("/api/chats");
                JSONArray chats = result.optJSONArray("chats");
                if (chats != null) {
                    for (int index = 0; index < chats.length(); index += 1) {
                        JSONObject chat = chats.optJSONObject(index);
                        if (chat == null) continue;
                        rows.add(new Chat(
                                chat.optString("jid"),
                                chat.optString("name", ""),
                                chat.optString("lastText", ""),
                                chat.optLong("lastAt")));
                    }
                }
            } catch (Exception ignored) {
                // keep whatever is on screen
            }
            final List<Chat> loaded = rows;
            handler.post(() -> {
                adapter.rows.clear();
                adapter.rows.addAll(loaded);
                adapter.notifyDataSetChanged();
                list.setVisibility(loaded.isEmpty() ? View.GONE : View.VISIBLE);
                if (loaded.isEmpty() && content.getChildCount() == 1) {
                    showEmptyChats();
                }
            });
        }).start();
    }

    private void newChatByNumber() {
        final EditText input = new EditText(host);
        input.setHint("8613800138000");
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        new android.app.AlertDialog.Builder(host)
                .setTitle("输入手机号（含国家码）")
                .setView(input)
                .setPositiveButton("开始", (dialog, which) -> {
                    String digits = input.getText().toString().replaceAll("[^0-9]", "");
                    if (digits.length() < 6) {
                        Toast.makeText(host, "号码看起来不对", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    showThread(digits + "@s.whatsapp.net", digits);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showEmptyChats() {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(28), dp(24), dp(28), dp(24));

        TextView titleView = new TextView(host);
        titleView.setText("还没有会话");
        titleView.setTextColor(TEXT);
        titleView.setTextSize(17f);
        titleView.setGravity(Gravity.CENTER);

        TextView hint = new TextView(host);
        hint.setText("扫码登录后历史会自动同步；也可以直接用号码开始");
        hint.setTextColor(MUTED);
        hint.setTextSize(12.5f);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(8), 0, dp(18));

        Button byNumber = pill("用号码新建会话");
        byNumber.setOnClickListener(v -> newChatByNumber());

        Button refresh = pill("刷新");
        refresh.setOnClickListener(v -> showChats());

        box.addView(titleView);
        box.addView(hint);
        box.addView(byNumber);
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        refreshParams.topMargin = dp(10);
        box.addView(refresh, refreshParams);

        content.removeAllViews();
        content.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /* ------------------------------------------------------------- thread */

    private void showThread(String jid, String name) {
        screen = "thread";
        activeChat = jid;
        activeName = name;
        setHeader(name == null || name.isEmpty() ? jid.split("@")[0] : name,
                jid.endsWith("@g.us") ? "群聊" : jid.split("@")[0]);

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(host);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        TextView back = iconButton("‹");
        back.setOnClickListener(v -> showChats());
        bar.addView(back);
        box.addView(bar);

        ListView messages = new ListView(host);
        messages.setDivider(null);
        messages.setDividerHeight(dp(2));
        messages.setBackgroundColor(BG);
        MessageAdapter adapter = new MessageAdapter(new ArrayList<>());
        messages.setAdapter(adapter);
        TextView noMessages = new TextView(host);
        noMessages.setText("还没有消息");
        noMessages.setTextColor(MUTED);
        noMessages.setTextSize(13f);
        noMessages.setGravity(Gravity.CENTER);
        messages.setEmptyView(noMessages);
        box.addView(noMessages, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        messages.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < adapter.rows.size()) {
                showMessageActions(adapter.rows.get(position));
            }
            return true;
        });
        box.addView(messages, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout composer = new LinearLayout(host);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(10), dp(8), dp(10), dp(12));

        EditText input = new EditText(host);
        input.setHint("写点什么…");
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setBackground(roundBg(CARD, dp(22)));
        input.setPadding(dp(16), dp(10), dp(16), dp(10));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setTextSize(14f);
        composer.addView(input, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(android.text.Editable editable) {
                String value = editable.toString();
                if (value.endsWith("@") && jid.endsWith("@g.us")) {
                    showMentionPicker(jid, input);
                }
            }
        });

        TextView attach = iconButton("＋");
        LinearLayout.LayoutParams attachParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        attachParams.leftMargin = dp(8);
        attach.setOnClickListener(v -> pickFile());
        composer.addView(attach, attachParams);

        if (jid.endsWith("@g.us")) {
            TextView mention = iconButton("@");
            LinearLayout.LayoutParams mentionParams = new LinearLayout.LayoutParams(dp(38), dp(38));
            mentionParams.leftMargin = dp(6);
            mention.setOnClickListener(v -> showMentionPicker(jid, input));
            composer.addView(mention, mentionParams);
        }

        final TextView mic = iconButton("🎤");
        LinearLayout.LayoutParams micParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        micParams.leftMargin = dp(6);
        mic.setOnClickListener(v -> toggleVoice(jid, mic));
        composer.addView(mic, micParams);

        Button send = pill("发送");
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.leftMargin = dp(8);
        composer.addView(send, sendParams);

        box.addView(composer);
        content.removeAllViews();
        content.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Runnable reload = () -> loadMessages(jid, adapter);
        send.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return;
            input.setText("");
            final Message quoted = pendingQuote;
            pendingQuote = null;
            new Thread(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("chat", jid);
                    body.put("text", text);
                    java.util.regex.Matcher mentionMatcher = java.util.regex.Pattern
                            .compile("@(\\d{6,20})")
                            .matcher(text);
                    org.json.JSONArray mentions = new org.json.JSONArray();
                    while (mentionMatcher.find()) {
                        mentions.put(mentionMatcher.group(1));
                    }
                    if (mentions.length() > 0) {
                        body.put("mentions", mentions);
                    }
                    if (quoted != null) {
                        body.put("quotedId", quoted.id);
                        body.put("quotedText", quoted.text);
                        body.put("quotedSender", quoted.from);
                        BridgeApi.post("/api/quote", body);
                    } else {
                        body.put("to", jid);
                        BridgeApi.post("/api/send", body);
                    }
                } catch (Exception error) {
                    handler.post(() -> Toast.makeText(host, "发送失败：" + error.getMessage(), Toast.LENGTH_SHORT).show());
                }
                reload.run();
            }).start();
        });
        reload.run();
    }

    private void loadMessages(String jid, MessageAdapter adapter) {
        new Thread(() -> {
            List<Message> rows = new ArrayList<>();
            try {
                JSONObject result = BridgeApi.get("/api/messages?chat=" + android.net.Uri.encode(jid));
                JSONArray messages = result.optJSONArray("messages");
                if (messages != null) {
                    for (int index = 0; index < messages.length(); index += 1) {
                        JSONObject message = messages.optJSONObject(index);
                        if (message == null) continue;
                        rows.add(new Message(
                                clean(message.optString("id", "")),
                                clean(message.optString("from", "")),
                                clean(message.optString("text", "")),
                                message.optBoolean("fromMe"),
                                message.optLong("ts"),
                                clean(message.optString("mediaUrl", "")),
                                clean(message.optString("status", ""))));
                    }
                }
            } catch (Exception ignored) {
                // leave the thread empty rather than crashing
            }
            final List<Message> loaded = rows;
            handler.post(() -> {
                adapter.rows.clear();
                adapter.rows.addAll(loaded);
                adapter.notifyDataSetChanged();
            });
        }).start();
    }

    private void loadThumbnail(ImageView view, String url) {
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                byte[] bytes = BridgeApi.getBytes(url);
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (Exception ignored) {
                // media not downloaded yet
            }
            final Bitmap image = bitmap;
            if (image == null) {
                return;
            }
            handler.post(() -> {
                if (url.equals(view.getTag())) {
                    view.setImageBitmap(image);
                }
            });
        }).start();
    }

    /* ------------------------------------------------------- media input */

    private boolean recording;

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            host.startActivityForResult(Intent.createChooser(intent, "选择文件"), 2001);
        } catch (Exception error) {
            Toast.makeText(host, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** Called by the activity with the picked document. */
    public void onFilePicked(android.net.Uri uri) {
        if (uri == null || activeChat == null) {
            return;
        }
        final String chat = activeChat;
        new Thread(() -> {
            try {
                java.io.InputStream input = host.getContentResolver().openInputStream(uri);
                if (input == null) {
                    return;
                }
                java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) {
                    sink.write(buffer, 0, read);
                }
                input.close();
                byte[] bytes = sink.toByteArray();
                String mime = host.getContentResolver().getType(uri);
                if (mime == null) {
                    mime = "application/octet-stream";
                }
                String kind = mime.startsWith("image/") ? "image" : mime.startsWith("video/") ? "video" : "document";
                JSONObject body = new JSONObject();
                body.put("chat", chat);
                body.put("kind", kind);
                body.put("mimetype", mime);
                body.put("name", "file");
                body.put("base64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
                BridgeApi.post("/api/upload", body);
                handler.post(() -> Toast.makeText(host, "已发送", Toast.LENGTH_SHORT).show());
            } catch (Exception error) {
                handler.post(() -> Toast.makeText(host, "发送失败：" + error.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void toggleVoice(String chat, TextView button) {
        if (!VoiceRecorder.supported()) {
            Toast.makeText(host, "系统版本需要 Android 10 及以上", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!VoiceRecorder.hasPermission(host)) {
            host.requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, 2002);
            Toast.makeText(host, "请允许录音权限后再点一次", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!recording) {
            String started = VoiceRecorder.start(host);
            if (!"ok".equals(started)) {
                Toast.makeText(host, "无法录音：" + started, Toast.LENGTH_SHORT).show();
                return;
            }
            recording = true;
            button.setText("■");
            Toast.makeText(host, "录音中，点 ■ 发送", Toast.LENGTH_SHORT).show();
            return;
        }
        recording = false;
        button.setText("🎤");
        String result = VoiceRecorder.stopAndSend(host, chat, BridgeApi.PORT, null);
        Toast.makeText(host,
                result != null && result.startsWith("sent") ? "语音已发送" : "发送失败：" + result,
                Toast.LENGTH_SHORT).show();
    }

    private java.util.Map<String, java.util.List<String>> mentionCache = new java.util.HashMap<>();

    private void showMentionPicker(String jid, EditText input) {
        new Thread(() -> {
            java.util.List<String> numbers = mentionCache.get(jid);
            if (numbers == null) {
                numbers = new java.util.ArrayList<>();
                try {
                    JSONObject data = BridgeApi.get("/api/group?jid=" + android.net.Uri.encode(jid));
                    JSONArray members = data.optJSONArray("participants");
                    if (members != null) {
                        for (int index = 0; index < members.length(); index += 1) {
                            JSONObject member = members.optJSONObject(index);
                            if (member == null) continue;
                            String phone = member.optString("phone", "");
                            if (phone.isEmpty() || "null".equals(phone)) {
                                phone = member.optString("jid", "").split("@")[0];
                            } else {
                                phone = phone.split("@")[0];
                            }
                            if (!phone.isEmpty()) {
                                numbers.add(phone);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // no member list available
                }
                mentionCache.put(jid, numbers);
            }
            if (numbers.isEmpty()) {
                return;
            }
            final String[] labels = numbers.toArray(new String[0]);
            handler.post(() -> new android.app.AlertDialog.Builder(host)
                    .setTitle("提到谁")
                    .setItems(labels, (dialog, which) -> {
                        String value = input.getText().toString();
                        String next = value.substring(0, value.length() - 1) + "@" + labels[which] + " ";
                        input.setText(next);
                        input.setSelection(next.length());
                    })
                    .show());
        }).start();
    }

    private void onHeaderClick() {
        if ("thread".equals(screen) && activeChat != null && activeChat.endsWith("@g.us")) {
            openGroupInfo(activeChat);
        }
    }

    private void openGroupInfo(String jid) {
        Toast.makeText(host, "加载群信息…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String message;
            try {
                JSONObject data = BridgeApi.get("/api/group?jid=" + android.net.Uri.encode(jid));
                if (!data.optBoolean("ok")) {
                    message = "群信息不可用：" + data.optString("error");
                } else {
                    StringBuilder builder = new StringBuilder();
                    String description = data.optString("description", "");
                    if (!description.isEmpty()) {
                        builder.append(description).append("\n\n");
                    }
                    JSONArray members = data.optJSONArray("participants");
                    int total = members == null ? 0 : members.length();
                    builder.append("成员 ").append(total).append(" 人\n");
                    for (int index = 0; index < Math.min(total, 40); index += 1) {
                        JSONObject member = members.optJSONObject(index);
                        if (member == null) continue;
                        String phone = member.optString("phone", "");
                        if (phone.isEmpty() || "null".equals(phone)) {
                            phone = member.optString("jid", "").split("@")[0];
                        } else {
                            phone = phone.split("@")[0];
                        }
                        String role = member.optString("role", "");
                        builder.append("\n• ").append(phone);
                        if (role.toLowerCase().contains("admin")) {
                            builder.append("（管理员）");
                        }
                    }
                    message = builder.toString();
                }
            } catch (Exception error) {
                message = "群信息加载失败：" + error.getMessage();
            }
            final String body = message;
            handler.post(() -> new android.app.AlertDialog.Builder(host)
                    .setTitle("群信息")
                    .setMessage(body)
                    .setPositiveButton("关闭", null)
                    .show());
        }).start();
    }

    private void showMessageActions(Message message) {
        final String[] options = { "引用回复", "👍", "❤️", "😂", "😮" };
        String title = message.text == null || message.text.isEmpty() ? "[媒体]" : message.text;
        new android.app.AlertDialog.Builder(host)
                .setTitle(title)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        pendingQuote = message;
                        Toast.makeText(host, "已引用，输入内容后发送", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final String emoji = options[which];
                    new Thread(() -> {
                        try {
                            JSONObject body = new JSONObject();
                            body.put("chat", activeChat);
                            body.put("id", message.id);
                            body.put("emoji", emoji);
                            body.put("sender", message.from);
                            BridgeApi.post("/api/react", body);
                        } catch (Exception ignored) {
                            // reaction is best effort
                        }
                    }).start();
                })
                .show();
    }

    /* ----------------------------------------------------------- settings */

    private void showSettings() {
        screen = "settings";
        setHeader("设置", "");

        ScrollView scroll = new ScrollView(host);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(24));

        box.addView(toggle("幽灵模式", "不显示在线状态", "ghost"));
        box.addView(toggle("隐藏已读", "对方看不到已读勾", "hideTicks"));
        box.addView(toggle("隐藏输入状态", "不显示「正在输入」", "hideTyping"));
        loadSettingsState();

        TextView version = new TextView(host);
        version.setText("版本与状态");
        version.setTextColor(MUTED);
        version.setTextSize(12f);
        version.setPadding(0, dp(18), 0, dp(6));
        box.addView(version);

        TextView details = new TextView(host);
        details.setText("读取中…");
        details.setTextColor(TEXT);
        details.setTextSize(13f);
        box.addView(details);
        new Thread(() -> {
            String text;
            try {
                JSONObject session = BridgeApi.get("/api/session").optJSONObject("session");
                JSONObject chats = BridgeApi.get("/api/chats");
                text = "状态 " + session.optString("status")
                        + " · 会话 " + chats.optJSONArray("chats").length()
                        + " · " + storeText(session.optLong("storeBytes"));
            } catch (Exception error) {
                text = "桥未就绪";
            }
            final String value = text;
            handler.post(() -> details.setText(value));
        }).start();

        Button logs = pill("诊断日志");
        logs.setOnClickListener(v -> showLogsDialog());
        LinearLayout.LayoutParams logsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logsParams.topMargin = dp(16);
        box.addView(logs, logsParams);

        Button update = pill("检查更新");
        update.setOnClickListener(v -> checkUpdate());
        LinearLayout.LayoutParams updateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        updateParams.topMargin = dp(16);
        box.addView(update, updateParams);

        Button back = pill("返回会话");
        back.setOnClickListener(v -> showChats());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        backParams.topMargin = dp(20);
        box.addView(back, backParams);

        scroll.addView(box);
        content.removeAllViews();
        content.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void loadSettingsState() {
        new Thread(() -> {
            try {
                JSONObject settings = BridgeApi.get("/api/settings").optJSONObject("settings");
                handler.post(() -> {
                    syncingToggles = true;
                    setToggle("ghost", settings.optBoolean("ghost"));
                    setToggle("hideTicks", settings.optBoolean("hideTicks"));
                    setToggle("hideTyping", settings.optBoolean("hideTyping"));
                    syncingToggles = false;
                });
            } catch (Exception ignored) {
                // bridge not ready yet
            }
        }).start();
    }

    private void setToggle(String key, boolean value) {
        Switch view = toggles.get(key);
        if (view != null) {
            view.setChecked(value);
        }
    }

    private String updateEndpoint() {
        String saved = host.getSharedPreferences("shell", android.content.Context.MODE_PRIVATE)
                .getString("update_source", null);
        if (saved != null && !saved.isEmpty()) {
            return saved;
        }
        String baked = host.getString(com.glass.chat.R.string.update_url);
        return baked == null || baked.isEmpty() ? null : baked;
    }

    private void checkUpdate() {
        final String endpoint = updateEndpoint();
        if (endpoint == null) {
            Toast.makeText(host, "未配置更新源", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(host, "正在检查更新…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject manifest = Updater.fetch(endpoint);
                int latest = manifest.optInt("versionCode");
                int current = Updater.currentVersionCode(host);
                if (latest <= current) {
                    handler.post(() -> Toast.makeText(host, "已是最新版本", Toast.LENGTH_SHORT).show());
                    return;
                }
                handler.post(() -> new android.app.AlertDialog.Builder(host)
                        .setTitle("发现新版本 " + manifest.optString("versionName"))
                        .setMessage(manifest.optString("notes", ""))
                        .setPositiveButton("下载更新", (dialog, which) -> downloadUpdate(manifest))
                        .setNegativeButton("稍后", null)
                        .show());
            } catch (Exception error) {
                handler.post(() -> Toast.makeText(host, "检查失败：" + error.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void downloadUpdate(JSONObject manifest) {
        Toast.makeText(host, "正在下载更新…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                java.io.File apk = Updater.download(host, manifest);
                handler.post(() -> {
                    if (!Updater.canInstall(host)) {
                        Toast.makeText(host, "请允许安装未知应用后重试", Toast.LENGTH_LONG).show();
                        Updater.openInstallPermission(host);
                        return;
                    }
                    Updater.install(host, apk);
                });
            } catch (Exception error) {
                handler.post(() -> Toast.makeText(host, "下载失败：" + error.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void showLogsDialog() {
        final TextView body = new TextView(host);
        body.setTextSize(11.5f);
        body.setTextColor(TEXT);
        body.setPadding(dp(16), dp(12), dp(16), dp(12));
        body.setText("加载中…");
        ScrollView scroll = new ScrollView(host);
        scroll.addView(body);
        new android.app.AlertDialog.Builder(host)
                .setTitle("诊断日志")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
        new Thread(() -> {
            String text;
            try {
                JSONArray lines = BridgeApi.get("/api/logs").optJSONArray("lines");
                StringBuilder builder = new StringBuilder();
                int start = Math.max(0, lines.length() - 40);
                for (int index = start; index < lines.length(); index += 1) {
                    builder.append(lines.optString(index)).append('\n');
                }
                text = builder.toString();
            } catch (Exception error) {
                text = "读取失败：" + error.getMessage();
            }
            final String value = text;
            handler.post(() -> body.setText(value));
        }).start();
    }

    private View toggle(String label, String hint, String key) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout texts = new LinearLayout(host);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(host);
        name.setText(label);
        name.setTextColor(TEXT);
        name.setTextSize(15f);
        TextView sub = new TextView(host);
        sub.setText(hint);
        sub.setTextColor(MUTED);
        sub.setTextSize(12f);
        texts.addView(name);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(host);
        row.addView(toggle);
        toggles.put(key, toggle);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (syncingToggles) {
                return;
            }
            postSetting(key, checked);
        });
        return row;
    }

    private void postSetting(String key, boolean value) {
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put(key, value);
                BridgeApi.post("/api/settings", body);
            } catch (Exception ignored) {
                // next toggle retries
            }
        }).start();
    }

    /* -------------------------------------------------------------- parts */

    private void setHeader(String left, String right) {
        title.setText(left);
        subtitle.setText(right == null ? "" : right);
    }

    private TextView iconButton(String glyph) {
        TextView view = new TextView(host);
        view.setText(glyph);
        view.setTextColor(TEXT);
        view.setTextSize(18f);
        view.setGravity(Gravity.CENTER);
        view.setBackground(roundBg(CARD, dp(20)));
        int size = dp(38);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        view.setClickable(true);
        return view;
    }

    private Button pill(String text) {
        Button button = new Button(host);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(13f);
        button.setTextColor(TEXT);
        button.setPadding(dp(18), dp(8), dp(18), dp(8));
        button.setBackground(roundBg(ACCENT, dp(20)));
        button.setStateListAnimator(null);
        return button;
    }

    private GradientDrawable roundBg(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(host.getResources().getDisplayMetrics().density * value);
    }

    private String timeText(long millis) {
        if (millis <= 0) return "";
        SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.getDefault());
        return format.format(new Date(millis));
    }

    /* ------------------------------------------------------------- models */

    private static final class Chat {
        final String jid;
        final String name;
        final String last;
        final long at;

        Chat(String jid, String name, String last, long at) {
            this.jid = jid;
            this.name = name;
            this.last = last;
            this.at = at;
        }
    }

    private static final class Message {
        final String id;
        final String from;
        final String text;
        final boolean mine;
        final long at;
        final String mediaUrl;
        final String status;

        Message(String id, String from, String text, boolean mine, long at, String mediaUrl, String status) {
            this.id = id;
            this.from = from;
            this.text = text;
            this.mine = mine;
            this.at = at;
            this.mediaUrl = mediaUrl;
            this.status = status;
        }
    }

    /* ----------------------------------------------------------- adapters */

    private final class ChatAdapter extends BaseAdapter {
        final List<Chat> rows;

        ChatAdapter(List<Chat> rows) {
            this.rows = rows;
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            Chat chat = rows.get(position);
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(12), dp(18), dp(12));
            row.setBackgroundColor(BG);

            TextView avatar = new TextView(host);
            avatar.setText(initial(chat.name.isEmpty() ? chat.jid : chat.name));
            avatar.setTextColor(TEXT);
            avatar.setTextSize(14f);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(roundBg(Color.parseColor("#2A2A3A"), dp(22)));
            row.addView(avatar, new LinearLayout.LayoutParams(dp(44), dp(44)));

            LinearLayout texts = new LinearLayout(host);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(12), 0, 0, 0);

            TextView name = new TextView(host);
            name.setText(chat.name.isEmpty() ? chat.jid.split("@")[0] : chat.name);
            name.setTextColor(TEXT);
            name.setTextSize(15f);

            TextView last = new TextView(host);
            last.setText(chat.last);
            last.setTextColor(MUTED);
            last.setTextSize(12.5f);
            last.setSingleLine(true);

            texts.addView(name);
            texts.addView(last);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView time = new TextView(host);
            time.setText(timeText(chat.at));
            time.setTextColor(MUTED);
            time.setTextSize(11f);
            row.addView(time);

            return row;
        }
    }

    private final class MessageAdapter extends BaseAdapter {
        final List<Message> rows;

        MessageAdapter(List<Message> rows) {
            this.rows = rows;
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            Message message = rows.get(position);
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(14), dp(3), dp(14), dp(3));
            row.setGravity(message.mine ? Gravity.END : Gravity.START);

            LinearLayout bubble = new LinearLayout(host);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(dp(14), dp(9), dp(14), dp(7));
            bubble.setBackground(roundBg(
                    message.mine ? Color.parseColor("#5B3FD1") : Color.parseColor("#22222E"),
                    dp(18)));

            if (!message.mediaUrl.isEmpty()) {
                ImageView photo = new ImageView(host);
                int side = dp(190);
                photo.setLayoutParams(new LinearLayout.LayoutParams(side, side));
                photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
                photo.setTag(message.mediaUrl);
                photo.setBackground(roundBg(Color.parseColor("#1B1B26"), dp(14)));
                bubble.addView(photo);
                loadThumbnail(photo, message.mediaUrl);
            }

            String body = message.text.isEmpty()
                    ? (message.mediaUrl.isEmpty() ? "[媒体]" : "")
                    : message.text;
            TextView text = new TextView(host);
            text.setText(body);
            text.setTextColor(TEXT);
            text.setTextSize(14.5f);
            bubble.addView(text);

            TextView meta = new TextView(host);
            String tick = message.mine ? (message.status.isEmpty() ? " ✓" : " ✓✓") : "";
            meta.setText(timeText(message.at) + tick);
            meta.setTextColor(Color.parseColor("#B9B9C8"));
            meta.setTextSize(10.5f);
            meta.setGravity(Gravity.END);
            bubble.addView(meta);

            row.addView(bubble, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return row;
        }
    }

    private String clean(String value) {
        return value == null || "null".equals(value) ? "" : value;
    }

    private String initial(String text) {
        if (text == null || text.isEmpty()) return "?";
        return text.substring(text.length() - 1);
    }
}
