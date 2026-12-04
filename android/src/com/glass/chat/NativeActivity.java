package com.glass.chat;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowManager;

import com.glass.chat.ui.NativeUi;

/** Native entry point: framework Views only, no WebView. */
public class NativeActivity extends android.app.Activity {
    private NativeUi ui;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setStatusBarColor(0xFF08080E);
        window.setNavigationBarColor(0xFF08080E);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);

        if (WaNative.isLoaded()) {
            BridgeService.start(this);
        }
        requestNotificationPermission();

        ui = new NativeUi(this);
        ui.start();
    }

    @Override
    public void onBackPressed() {
        if (ui != null && ui.handleBack()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        if (requestCode == 2001 && resultCode == RESULT_OK && data != null && ui != null) {
            ui.onFilePicked(data.getData());
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1001);
        }
    }
}
