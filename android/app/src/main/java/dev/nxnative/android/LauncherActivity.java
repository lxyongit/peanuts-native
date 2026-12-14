package dev.nxnative.android;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Keep the app discoverable without opening or interrupting an emulator session. */
public final class LauncherActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        finish();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        finish();
    }
}
