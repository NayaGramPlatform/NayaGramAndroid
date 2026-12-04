package org.nayagram.platform.monetization;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Lightweight fail-closed monetization provider stub while NayaGramAdsConfig.ENABLE_ADS is false.
 * Keeps the exact public contract for LaunchActivity, DialogsActivity, PrivacySettingsActivity,
 * and AdManager without bundling the unused AdMob/UMP SDK (~5,700 classes, ~5-6 MB DEX).
 */
public final class AdMobIntegrationManager implements INGMonetizationProvider {

    private static volatile AdMobIntegrationManager instance;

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
        // Ads are intentionally disabled; no-op until production AdMob SDK is re-enabled.
    }

    public void showPrivacyOptionsForm(Activity activity) {
        // No consent form needed while AdMob SDK is not bundled.
    }

    public void attachBanner(Activity activity, FrameLayout container) {
        if (container != null) {
            container.removeAllViews();
            container.setVisibility(View.GONE);
        }
    }

    public void destroyBanner(FrameLayout container) {
        if (container != null) {
            container.removeAllViews();
            container.setVisibility(View.GONE);
        }
    }

    @Override
    public boolean showInterstitialIfAvailable(Context context, Runnable onImpression) {
        return false;
    }
}
