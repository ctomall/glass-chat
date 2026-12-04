package com.glass.chat;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Data key for the local snapshot, wrapped by a non-exportable Android Keystore
 * AES-GCM key. The plaintext key only exists in memory and is handed to the
 * native bridge at startup.
 */
public final class StoreKey {
    private static final String ALIAS = "glass_store_key";
    private static final String PREFS = "shell";
    private static final String SLOT = "store_key_blob";
    private static final int IV = 12;

    private StoreKey() {}

    public static String hex(Context context) {
        try {
            byte[] dataKey = unwrap(context);
            if (dataKey == null || dataKey.length != 32) {
                dataKey = new byte[32];
                new SecureRandom().nextBytes(dataKey);
                wrap(context, dataKey);
            }
            StringBuilder builder = new StringBuilder(64);
            for (byte value : dataKey) {
                builder.append(String.format("%02x", value));
            }
            return builder.toString();
        } catch (Exception error) {
            android.util.Log.w("GlassChat", "store key unavailable: " + error.getMessage());
            return "";
        }
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    private static void wrap(Context context, byte[] dataKey) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
        byte[] iv = cipher.getIV();
        byte[] sealed = cipher.doFinal(dataKey);
        byte[] blob = new byte[iv.length + sealed.length];
        System.arraycopy(iv, 0, blob, 0, iv.length);
        System.arraycopy(sealed, 0, blob, iv.length, sealed.length);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(SLOT, Base64.encodeToString(blob, Base64.NO_WRAP))
                .apply();
    }

    private static byte[] unwrap(Context context) throws Exception {
        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(SLOT, null);
        if (saved == null) {
            return null;
        }
        byte[] blob = Base64.decode(saved, Base64.NO_WRAP);
        if (blob.length <= IV) {
            return null;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, blob, 0, IV));
        return cipher.doFinal(blob, IV, blob.length - IV);
    }
}
