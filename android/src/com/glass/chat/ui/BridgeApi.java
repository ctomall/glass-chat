package com.glass.chat.ui;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Thin HTTP client for the on-device bridge (127.0.0.1:8788). */
public final class BridgeApi {
    public static final int PORT = 8788;
    private static final String BASE = "http://127.0.0.1:" + PORT;

    private BridgeApi() {}

    public static JSONObject get(String path) throws Exception {
        return request("GET", path, null);
    }

    public static byte[] getBytes(String path) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(BASE + path).openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(6000);
        int status = connection.getResponseCode();
        if (status != 200) {
            connection.disconnect();
            throw new IllegalStateException("HTTP " + status);
        }
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                sink.write(buffer, 0, read);
            }
            return sink.toByteArray();
        } finally {
            connection.disconnect();
        }
    }

    public static JSONObject post(String path, JSONObject body) throws Exception {
        return request("POST", path, body);
    }

    private static JSONObject request(String method, String path, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(BASE + path).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(12000);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = connection.getResponseCode();
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = stream == null ? "{}" : readAll(stream);
        connection.disconnect();
        if (status >= 400) {
            throw new IllegalStateException("HTTP " + status + ": " + text);
        }
        return text.isEmpty() ? new JSONObject() : new JSONObject(text);
    }

    private static String readAll(InputStream stream) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) > 0) {
            sink.write(buffer, 0, read);
        }
        return sink.toString("UTF-8");
    }
}
