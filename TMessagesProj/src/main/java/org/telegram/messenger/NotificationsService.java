/*
 * This is the source code of Telegram for Android v. 1.3.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.telegram.tgnet.ConnectionsManager;

public class NotificationsService extends Service {

    private static final long HEARTBEAT_MS = 45_000L;

    private final Handler serviceHandler = new Handler(Looper.getMainLooper());
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private int heartbeatTick = 0;

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!AutoReplyManager.getInstance().isAutoReplyEnabled()) {
                return;
            }
            heartbeatTick++;
            final boolean shouldSyncDiff = (heartbeatTick % 4 == 0)
                    || ApplicationLoader.mainInterfacePaused
                    || !ApplicationLoader.isScreenOn;
            syncActiveAccounts(shouldSyncDiff);
            serviceHandler.removeCallbacks(this);
            serviceHandler.postDelayed(this, HEARTBEAT_MS);
        }
    };

    private final Runnable networkRestoreSyncRunnable = () -> {
        if (AutoReplyManager.getInstance().isAutoReplyEnabled()) {
            syncActiveAccounts(true);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ApplicationLoader.postInitApplication();
        registerNetworkRestoreCallback();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ApplicationLoader.postInitApplication();
        if (AutoReplyManager.getInstance().isAutoReplyEnabled()) {
            AutoReplyManager.getInstance().ensureBackgroundKeepAlive();
            syncActiveAccounts(true);
            serviceHandler.removeCallbacks(heartbeatRunnable);
            serviceHandler.postDelayed(heartbeatRunnable, HEARTBEAT_MS);
        } else {
            serviceHandler.removeCallbacks(heartbeatRunnable);
        }
        return START_STICKY;
    }

    private void registerNetworkRestoreCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || networkCallback != null) {
            return;
        }
        try {
            connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager != null) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull Network network) {
                        serviceHandler.removeCallbacks(networkRestoreSyncRunnable);
                        serviceHandler.postDelayed(networkRestoreSyncRunnable, 800L);
                    }
                };
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            }
        } catch (Throwable t) {
            FileLog.e("NotificationsService registerNetworkCallback error", t);
        }
    }

    private void unregisterNetworkRestoreCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Throwable ignored) {}
            networkCallback = null;
        }
    }

    private void syncActiveAccounts(boolean fetchDifference) {
        AndroidUtilities.runOnUIThread(() -> {
            try {
                for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                    if (UserConfig.getInstance(a).isClientActivated()) {
                        ConnectionsManager cm = ConnectionsManager.getInstance(a);
                        cm.keepNetworkAliveInBackground();
                        cm.checkConnection();
                        if (fetchDifference) {
                            MessagesController.getInstance(a).getDifference();
                        }
                    }
                }
            } catch (Throwable t) {
                FileLog.e("NotificationsService sync error", t);
            }
        });
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        serviceHandler.removeCallbacksAndMessages(null);
        unregisterNetworkRestoreCallback();
        super.onDestroy();
        SharedPreferences preferences = MessagesController.getGlobalNotificationsSettings();
        if (preferences.getBoolean("pushService", true) || AutoReplyManager.getInstance().isAutoReplyEnabled()) {
            try {
                KeepAliveJob.startJob();
            } catch (Throwable ignored) {}
        }
    }
}
