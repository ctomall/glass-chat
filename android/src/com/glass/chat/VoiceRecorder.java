package com.glass.chat;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Records a voice note with the platform encoder (OGG/Opus) and hands the
 * bytes to the local bridge. The WebView cannot produce OGG/Opus itself, so
 * recording lives on the native side.
 */
public final class VoiceRecorder {
    public static final String MIME = "audio/ogg; codecs=opus";

    private static MediaRecorder recorder;
    private static File output;
    private static long startedAt;

    private VoiceRecorder() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
    }

    public static boolean hasPermission(Activity activity) {
        return activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static String start(Activity activity) {
        if (!supported()) return "unsupported";
        if (!hasPermission(activity)) return "permission";
        if (recorder != null) return "busy";
        try {
            output = new File(activity.getCacheDir(), "voice-" + System.currentTimeMillis() + ".ogg");
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(activity)
                    : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS);
            recorder.setAudioSamplingRate(48000);
            recorder.setAudioChannels(1);
            recorder.setAudioEncodingBitRate(32000);
            recorder.setOutputFile(output.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            startedAt = System.currentTimeMillis();
            return "ok";
        } catch (Exception error) {
            release();
            return "error:" + error.getMessage();
        }
    }

    public static long elapsedSeconds() {
        return startedAt == 0 ? 0 : Math.max(1, (System.currentTimeMillis() - startedAt) / 1000);
    }

    /** Stops recording and uploads to the bridge. Returns a short status string. */
    public static String stopAndSend(Activity activity, String chat, int port, String tokenIgnored) {
        if (recorder == null) return "idle";
        long seconds = elapsedSeconds();
        try {
            recorder.stop();
        } catch (Exception error) {
            release();
            return "too-short";
        }
        release();

        if (output == null || !output.exists() || output.length() == 0) return "empty";
        try {
            byte[] data = readAll(output);
            String payload = new JSONObject()
                    .put("chat", chat)
                    .put("kind", "audio")
                    .put("mimetype", MIME)
                    .put("seconds", seconds)
                    .put("base64", Base64.getEncoder().encodeToString(data))
                    .toString();
            int status = post(port, "/api/upload", payload);
            return status == 200 ? "sent:" + seconds : "http-" + status;
        } catch (Exception error) {
            return "error:" + error.getMessage();
        } finally {
            if (output != null) output.delete();
            output = null;
            startedAt = 0;
        }
    }

    public static void cancel() {
        try {
            if (recorder != null) recorder.stop();
        } catch (Exception ignored) {
            // Recorder never started; nothing to flush.
        }
        release();
        if (output != null) output.delete();
        output = null;
        startedAt = 0;
    }

    private static void release() {
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception ignored) {
                // Best effort.
            }
            recorder = null;
        }
    }

    private static byte[] readAll(File file) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) > 0) {
                sink.write(buffer, 0, read);
            }
        }
        return sink.toByteArray();
    }

    private static int post(int port, String path, String body) throws Exception {
        URL url = new URL("http://127.0.0.1:" + port + path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Content-Type", "application/json");
        try (OutputStream output = connection.getOutputStream()) {
            output.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int status = connection.getResponseCode();
        connection.disconnect();
        return status;
    }
}
