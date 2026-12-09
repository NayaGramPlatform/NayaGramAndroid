package org.nayagram.platform.monetization;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Lightweight no-op monetization provider used while NayaGramAdsConfig.ENABLE_ADS is false.
 * Keeps all monetization hooks intact while eliminating ~3,555 unused AdMob/UMP SDK classes
 * (~5 MB raw DEX) for a faster, Telegram-compact Play Store & APK download size.
 */
public final class AdMobIntegrationManager implements INGMonetizationProvider {

    private static volatile AdMobIntegrationManager instance;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AdMobIntegrationManager() { }

    public static AdMobIntegrationManager getInstance() {
        if (instance == null) {
            synchronized (AdMobIntegrationManager.class) {
                if (instance == null) {
                    instance = new AdMobIntegrationManager();
                }
            }
        }
        return instance;
    }

    @Override
    public boolean isMonetizationEnabled() {
        return false;
    }

    @Override
    public void initialize(Context context) {
        // Ads are intentionally disabled; no external ad SDK is bundled.
    }

    /** Present privacy choices form if an ad SDK is active (no-op while ads are disabled). */
    public void showPrivacyOptionsForm(Activity activity) {
        // No-op while ads are disabled.
    }

    /** Attach a banner container (no-op while ads are disabled). */
    public void attachBanner(Activity activity, FrameLayout container) {
        if (container != null) {
            mainHandler.post(() -> container.setVisibility(View.GONE));
        }
    }

    /** Release banner resources when the owning dialogs fragment is destroyed. */
    public void destroyBanner(FrameLayout container) {
        if (container == null) return;
        mainHandler.post(() -> {
            container.removeAllViews();
            container.setVisibility(View.GONE);
        });
    }

    @Override
    public boolean showInterstitialIfAvailable(Context context, Runnable onImpression) {
        return false;
    }
}
