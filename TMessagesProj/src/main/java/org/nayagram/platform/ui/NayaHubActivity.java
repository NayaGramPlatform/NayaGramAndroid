package org.nayagram.platform.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.nayagram.platform.remote.NayaRemoteConfigClient;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;

import java.util.List;
import java.util.Map;

/**
 * NayaHubActivity — Native Step 2 In-App NayaGram Hub (BaseFragment).
 *
 * Displays live bilingual announcements, release/update alerts, maintenance notices,
 * active remote feature switches, and a direct link to Community Feedback & Voting.
 * 100% Privacy-First: fetches only public Control Center configuration over HTTPS.
 */
public class NayaHubActivity extends BaseFragment {

    private static final int MENU_REFRESH = 1;

    private LinearLayout contentContainer;
    private boolean isBangla;

    @Override
    public View createView(Context context) {
        isBangla = NayaRemoteConfigClient.isBanglaLocale();

        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(isBangla ? "NayaGram হাব" : "NayaGram Hub");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_REFRESH) {
                    refreshFromCloud(context, true);
                }
            }
        });

        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_REFRESH, org.telegram.messenger.R.drawable.outline_revert_24);

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        scrollView.setFillViewport(true);

        contentContainer = new LinearLayout(context);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        int pad = AndroidUtilities.dp(16);
        contentContainer.setPadding(pad, pad, pad, AndroidUtilities.dp(28));
        scrollView.addView(contentContainer, LayoutHelper.createScroll(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        fragmentView = scrollView;
        renderHub(context);
        refreshFromCloud(context, false);
        return fragmentView;
    }

    private void refreshFromCloud(Context context, boolean manual) {
        NayaRemoteConfigClient.getInstance(context).refreshAsync(manual, success -> {
            if (getParentActivity() == null) return;
            renderHub(context);
            if (manual) {
                BulletinFactory.of(this).createSimpleBulletin(
                        org.telegram.messenger.R.raw.contact_check,
                        success
                                ? (isBangla ? "NayaGram ক্লাউড সিঙ্ক সম্পন্ন হয়েছে" : "Synced with NayaGram Control Center")
                                : (isBangla ? "অফলাইন ক্যাশ দেখানো হচ্ছে" : "Showing offline cached configuration")
                ).show();
            }
        });
    }

    private void renderHub(Context context) {
        if (contentContainer == null) return;
        contentContainer.removeAllViews();

        NayaRemoteConfigClient client = NayaRemoteConfigClient.getInstance(context);
        NayaRemoteConfigClient.RemoteConfigSnapshot cfg = client.getRemoteConfig();
        List<NayaRemoteConfigClient.AnnouncementItem> notices = client.getActiveAnnouncements();
        Map<String, NayaRemoteConfigClient.FeatureFlagItem> flags = client.getAllFeatureFlags();

        int currentBuild = BuildVars.BUILD_VERSION;

        // 1. Maintenance or Version Status Card
        if (cfg != null && cfg.maintenanceMode) {
            addStatusCard(
                    context,
                    isBangla ? "মেইনটেন্যান্স নোটিশ" : "Maintenance Notice",
                    cfg.getLocalizedMaintenanceMessage(isBangla),
                    0xFFDC2626,
                    null,
                    null
            );
        } else if (cfg != null && cfg.isForceUpdateRequired(currentBuild)) {
            String targetUrl = !TextUtils.isEmpty(cfg.playStoreUrl) ? cfg.playStoreUrl : cfg.directApkUrl;
            addStatusCard(
                    context,
                    isBangla
                            ? "জরুরি আপডেট প্রয়োজন · v" + cfg.latestVersionName
                            : "Update Required · v" + cfg.latestVersionName,
                    cfg.getLocalizedReleaseNotes(isBangla),
                    0xFFDC2626,
                    isBangla ? "এখনই আপডেট করুন" : "Update Now",
                    targetUrl
            );
        } else if (cfg != null && cfg.isSoftUpdateAvailable(currentBuild)) {
            String targetUrl = !TextUtils.isEmpty(cfg.playStoreUrl) ? cfg.playStoreUrl : cfg.directApkUrl;
            addStatusCard(
                    context,
                    isBangla
                            ? "নতুন ভার্সন পাওয়া গেছে · v" + cfg.latestVersionName
                            : "New Version Available · v" + cfg.latestVersionName,
                    cfg.getLocalizedReleaseNotes(isBangla),
                    0xFF2563EB,
                    isBangla ? "আপডেট দেখুন" : "Get Update",
                    targetUrl
            );
        } else {
            String verText = cfg != null ? "v" + cfg.latestVersionName + " (Build " + currentBuild + ")" : "Build " + currentBuild;
            addStatusCard(
                    context,
                    isBangla ? "NayaGram সম্পূর্ণ আপ-টু-ডেট" : "NayaGram is Up to Date",
                    isBangla
                            ? "বর্তমান সংস্করণ: " + verText + " · প্রাইভেসি-ফার্স্ট ক্লাউড সিঙ্ক সক্রিয়।"
                            : "Installed build: " + verText + " · Privacy-first cloud sync active.",
                    0xFF059669,
                    null,
                    null
            );
        }

        // 2. Live Official Announcements Section
        addSectionTitle(context, isBangla ? "অফিশিয়াল নোটিশ" : "Official Announcements");
        if (notices == null || notices.isEmpty()) {
            addInfoCard(
                    context,
                    isBangla ? "এই মুহূর্তে কোনো নতুন নোটিশ নেই" : "No active announcements right now",
                    isBangla
                            ? "নতুন আপডেট বা জরুরি ঘোষণা প্রকাশ হলে এখানে স্বয়ংক্রিয়ভাবে দেখাবে।"
                            : "New platform releases and notices will appear here automatically."
            );
        } else {
            for (NayaRemoteConfigClient.AnnouncementItem item : notices) {
                int accent = "critical".equals(item.priority)
                        ? 0xFFDC2626
                        : ("important".equals(item.priority) ? 0xFF7C3AED : 0xFF2563EB);
                addStatusCard(
                        context,
                        item.getTitle(isBangla),
                        item.getBody(isBangla),
                        accent,
                        item.getCtaLabel(isBangla),
                        item.ctaUrl
                );
            }
        }

        // 3. Remote Feature Modules Snapshot
        addSectionTitle(context, isBangla ? "ক্লাউড ফিচার স্ট্যাটাস" : "Remote Feature Status");
        int enabledCount = 0;
        if (flags != null) {
            for (NayaRemoteConfigClient.FeatureFlagItem f : flags.values()) {
                if (f.enabled && currentBuild >= f.minVersionCode && f.rolloutPercent > 0) {
                    enabledCount++;
                }
            }
        }
        int totalCount = flags != null ? flags.size() : 0;
        addInfoCard(
                context,
                isBangla
                        ? "সক্রিয় মডিউল: " + enabledCount + " / " + totalCount
                        : "Active Remote Modules: " + enabledCount + " / " + totalCount,
                isBangla
                        ? "NayaGram Control Center থেকে নিরাপদভাবে সিঙ্ক করা হয়েছে। আপনার কোনো ব্যক্তিগত চ্যাট বা নম্বর সংগ্রহ করা হয় না।"
                        : "Synced securely from NayaGram Control Center. Zero personal chats or phone numbers are ever collected."
        );

        // 4. Community Feedback & Feature Voting Portal Link
        addSectionTitle(context, isBangla ? "কমিউনিটি ও ফিডব্যাক" : "Community & Feedback");
        addStatusCard(
                context,
                isBangla ? "নতুন ফিচার প্রস্তাব বা বাগ রিপোর্ট" : "Feature Requests & Bug Reports",
                isBangla
                        ? "আপনার পছন্দের ফিচারের জন্য ভোট দিন অথবা NayaGram টিমকে সরাসরি জানান।"
                        : "Vote on upcoming NayaGram Android features or submit feedback directly.",
                0xFF0284C7,
                isBangla ? "NayaGram কন্ট্রোল পোর্টাল খুলুন" : "Open Community Portal",
                NayaRemoteConfigClient.CONTROL_CENTER_URL
        );
    }

    private void addSectionTitle(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(14), AndroidUtilities.dp(4), AndroidUtilities.dp(8));
        contentContainer.addView(tv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private void addInfoCard(Context context, String title, String body) {
        LinearLayout card = buildCardContainer(context);

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        card.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!TextUtils.isEmpty(body)) {
            TextView bodyView = new TextView(context);
            bodyView.setText(body);
            bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            bodyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            bodyView.setLineSpacing(AndroidUtilities.dp(2), 1.0f);
            card.addView(bodyView, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        }

        contentContainer.addView(card, LayoutHelper.createLinear(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));
    }

    private void addStatusCard(
            Context context,
            String title,
            String body,
            int accentColor,
            String ctaLabel,
            String ctaUrl) {
        LinearLayout card = buildCardContainer(context);

        View accentBar = new View(context);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(accentColor);
        barBg.setCornerRadius(AndroidUtilities.dp(3));
        accentBar.setBackground(barBg);
        card.addView(accentBar, LayoutHelper.createLinear(36, 4, 0, 0, 0, 10));

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        card.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!TextUtils.isEmpty(body)) {
            TextView bodyView = new TextView(context);
            bodyView.setText(body);
            bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            bodyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            bodyView.setLineSpacing(AndroidUtilities.dp(2), 1.0f);
            card.addView(bodyView, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        }

        if (!TextUtils.isEmpty(ctaUrl)) {
            TextView btn = new TextView(context);
            btn.setText(!TextUtils.isEmpty(ctaLabel) ? ctaLabel : (isBangla ? "খুলুন" : "Open"));
            btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setTextColor(Color.WHITE);
            btn.setGravity(Gravity.CENTER);
            int hPad = AndroidUtilities.dp(16);
            int vPad = AndroidUtilities.dp(10);
            btn.setPadding(hPad, vPad, hPad, vPad);

            GradientDrawable btnBg = new GradientDrawable();
            btnBg.setColor(accentColor);
            btnBg.setCornerRadius(AndroidUtilities.dp(10));
            btn.setBackground(btnBg);

            btn.setOnClickListener(v -> openExternalUrl(context, ctaUrl));
            card.addView(btn, LayoutHelper.createLinear(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 14, 0, 0));
        }

        contentContainer.addView(card, LayoutHelper.createLinear(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));
    }

    private LinearLayout buildCardContainer(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = AndroidUtilities.dp(16);
        card.setPadding(p, p, p, p);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        bg.setCornerRadius(AndroidUtilities.dp(14));
        bg.setStroke(AndroidUtilities.dp(1), Theme.getColor(Theme.key_divider));
        card.setBackground(bg);
        return card;
    }

    private void openExternalUrl(Context context, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable ignored) {
            // Safely ignore if no browser handles URI
        }
    }
}
