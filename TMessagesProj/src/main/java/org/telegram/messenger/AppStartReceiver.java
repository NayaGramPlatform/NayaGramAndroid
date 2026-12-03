/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class AppStartReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // Android 15+ (targetSdk >= 35) strictly forbids starting restricted foreground
            // service types (dataSync, camera, microphone, mediaPlayback, mediaProjection)
            // from BOOT_COMPLETED broadcast receivers. Only enforce passcode lock here;
            // FCM push and WorkManager handle background wake-ups safely after reboot.
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    SharedConfig.loadConfig();
                    if (SharedConfig.passcodeHash.length() > 0) {
                        SharedConfig.appLocked = true;
                        SharedConfig.saveConfig();
                    }
                } catch (Throwable t) {
                    FileLog.e("AppStartReceiver error", t);
                }
            });
        }
    }
}
