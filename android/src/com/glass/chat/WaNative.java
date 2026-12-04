package com.glass.chat;

/** JNI surface for the embedded WhatsApp bridge (Rust). */
public final class WaNative {
    private static boolean loaded;

    static {
        try {
            System.loadLibrary("glassbridge");
            loaded = true;
        } catch (UnsatisfiedLinkError error) {
            android.util.Log.e("GlassChat", "glassbridge not loadable", error);
        }
    }

    private WaNative() {}

    public static boolean isLoaded() {
        return loaded;
    }

    /** Build info of the native bridge, or a marker when it is missing. */
    public static String version() {
        if (!loaded) return "native bridge missing";
        try {
            return nativeVersion();
        } catch (Throwable error) {
            return "native bridge error: " + error.getMessage();
        }
    }

    public static String echo(String input) {
        if (!loaded) return "native bridge missing";
        try {
            return nativeEcho(input);
        } catch (Throwable error) {
            return "native bridge error: " + error.getMessage();
        }
    }

    /** Starts the embedded bridge: SQLite store + WhatsApp session + local API. */
    public static String start(String dataDir, int port) {
        if (!loaded) return "native bridge missing";
        try {
            return nativeStart(dataDir, port);
        } catch (Throwable error) {
            return "start failed: " + error.getMessage();
        }
    }

    /** JSON snapshot: {"status":"...","hasQr":true,"qr":"..."} */
    public static String status() {
        if (!loaded) return "{\"status\":\"missing\"}";
        try {
            return nativeStatus();
        } catch (Throwable error) {
            return "{\"status\":\"error\",\"message\":\"" + error.getMessage() + "\"}";
        }
    }

    /** Hands the Keystore-wrapped data key to the bridge before it starts. */
    public static void setStoreKey(String hex) {
        if (!loaded || hex == null || hex.isEmpty()) return;
        try {
            nativeSetKey(hex);
        } catch (Throwable error) {
            android.util.Log.w("GlassChat", "setStoreKey failed: " + error.getMessage());
        }
    }

    private static native String nativeVersion();

    private static native String nativeEcho(String input);

    private static native String nativeStart(String dataDir, int port);

    private static native String nativeStatus();

    private static native boolean nativeSetKey(String hex);
}
