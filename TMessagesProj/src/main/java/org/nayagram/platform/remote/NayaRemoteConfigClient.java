package org.nayagram.platform.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NayaRemoteConfigClient — Step 2 Privacy-First Control Center Client for NayaGram Android.
 *
 * Google Play Compliant Architecture:
 * - Zero personal user data, zero Telegram chat access, zero phone numbers transmitted.
 * - Reads public configuration (`remote_config/android_prod`), public `feature_flags`,
 *   and active `announcements` directly from Firestore REST API over HTTPS.
 * - Offline-first SharedPreferences cache with 15-minute refresh throttle.
 */
public final class NayaRemoteConfigClient {

    public static final String CONTROL_CENTER_URL = "https://nayagramplatform.github.io/NayaGram-Control/";

    private static final String PROJECT_ID = "gen-lang-client-0045771105";
    private static final String DATABASE_ID = "ai-studio-nayagramuiuxfixe-b834e745-f6aa-4e3c-a0e2-1062530de2e8";
    private static final String BASE_DOCS_URL =
            "https://firestore.googleapis.com/v1/projects/" + PROJECT_ID
                    + "/databases/" + DATABASE_ID + "/documents";

    public static final String REMOTE_CONFIG_URL = BASE_DOCS_URL + "/remote_config/android_prod";
    private static final String RUN_QUERY_URL = BASE_DOCS_URL + ":runQuery";

    private static final String PREF_NAME = "nayagram_remote_control_cache";
    private static final String KEY_CONFIG_JSON = "cached_remote_config";
    private static final String KEY_FLAGS_JSON = "cached_feature_flags";
    private static final String KEY_NOTICES_JSON = "cached_announcements";
    private static final String KEY_LAST_SYNC_MS = "last_sync_timestamp_ms";
    private static final long MIN_REFRESH_INTERVAL_MS = 15L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 6500;
    private static final int READ_TIMEOUT_MS = 7500;

    public static final class RemoteConfigSnapshot {
        public final String latestVersionName;
        public final int latestVersionCode;
        public final int minSupportedVersionCode;
        public final String updateMode; // "none" | "soft" | "force"
        public final String playStoreUrl;
        public final String directApkUrl;
        public final String releaseNotesEn;
        public final String releaseNotesBn;
        public final boolean maintenanceMode;
        public final String maintenanceMessageEn;
        public final String maintenanceMessageBn;

        public RemoteConfigSnapshot(
                String latestVersionName,
                int latestVersionCode,
                int minSupportedVersionCode,
                String updateMode,
                String playStoreUrl,
                String directApkUrl,
                String releaseNotesEn,
                String releaseNotesBn,
                boolean maintenanceMode,
                String maintenanceMessageEn,
                String maintenanceMessageBn) {
            this.latestVersionName = latestVersionName;
            this.latestVersionCode = latestVersionCode;
            this.minSupportedVersionCode = minSupportedVersionCode;
            this.updateMode = updateMode;
            this.playStoreUrl = playStoreUrl;
            this.directApkUrl = directApkUrl;
            this.releaseNotesEn = releaseNotesEn;
            this.releaseNotesBn = releaseNotesBn;
            this.maintenanceMode = maintenanceMode;
            this.maintenanceMessageEn = maintenanceMessageEn;
            this.maintenanceMessageBn = maintenanceMessageBn;
        }

        public boolean isForceUpdateRequired(int currentBuildCode) {
            return currentBuildCode < minSupportedVersionCode
                    || (currentBuildCode < latestVersionCode && "force".equals(updateMode));
        }

        public boolean isSoftUpdateAvailable(int currentBuildCode) {
            return !isForceUpdateRequired(currentBuildCode)
                    && currentBuildCode < latestVersionCode
                    && "soft".equals(updateMode);
        }

        public String getLocalizedReleaseNotes(boolean isBangla) {
            return isBangla && !TextUtils.isEmpty(releaseNotesBn) ? releaseNotesBn : releaseNotesEn;
        }

        public String getLocalizedMaintenanceMessage(boolean isBangla) {
            return isBangla && !TextUtils.isEmpty(maintenanceMessageBn) ? maintenanceMessageBn : maintenanceMessageEn;
        }
    }

    public static final class FeatureFlagItem {
        public final String flagKey;
        public final boolean enabled;
        public final int rolloutPercent;
        public final int minVersionCode;

        public FeatureFlagItem(String flagKey, boolean enabled, int rolloutPercent, int minVersionCode) {
            this.flagKey = flagKey;
            this.enabled = enabled;
            this.rolloutPercent = rolloutPercent;
            this.minVersionCode = minVersionCode;
        }
    }

    public static final class AnnouncementItem {
        public final String id;
        public final String titleEn;
        public final String titleBn;
        public final String bodyEn;
        public final String bodyBn;
        public final String ctaLabelEn;
        public final String ctaLabelBn;
        public final String ctaUrl;
        public final String priority;

        public AnnouncementItem(
                String id,
                String titleEn,
                String titleBn,
                String bodyEn,
                String bodyBn,
                String ctaLabelEn,
                String ctaLabelBn,
                String ctaUrl,
                String priority) {
            this.id = id;
            this.titleEn = titleEn;
            this.titleBn = titleBn;
            this.bodyEn = bodyEn;
            this.bodyBn = bodyBn;
            this.ctaLabelEn = ctaLabelEn;
            this.ctaLabelBn = ctaLabelBn;
            this.ctaUrl = ctaUrl;
            this.priority = priority;
        }

        public String getTitle(boolean isBangla) {
            return isBangla && !TextUtils.isEmpty(titleBn) ? titleBn : titleEn;
        }

        public String getBody(boolean isBangla) {
            return isBangla && !TextUtils.isEmpty(bodyBn) ? bodyBn : bodyEn;
        }

        public String getCtaLabel(boolean isBangla) {
            return isBangla && !TextUtils.isEmpty(ctaLabelBn) ? ctaLabelBn : ctaLabelEn;
        }
    }

    public interface SyncCallback {
        void onComplete(boolean success);
    }

    private static volatile NayaRemoteConfigClient instance;

    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile RemoteConfigSnapshot cachedConfig;
    private volatile Map<String, FeatureFlagItem> cachedFlags = Collections.emptyMap();
    private volatile List<AnnouncementItem> cachedAnnouncements = Collections.emptyList();

    private NayaRemoteConfigClient(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        hydrateFromCache();
    }

    public static NayaRemoteConfigClient getInstance(Context context) {
        if (instance == null) {
            synchronized (NayaRemoteConfigClient.class) {
                if (instance == null) {
                    instance = new NayaRemoteConfigClient(context);
                }
            }
        }
        return instance;
    }

    public RemoteConfigSnapshot getRemoteConfig() {
        return cachedConfig;
    }

    public List<AnnouncementItem> getActiveAnnouncements() {
        return cachedAnnouncements;
    }

    public Map<String, FeatureFlagItem> getAllFeatureFlags() {
        return cachedFlags;
    }

    public long getLastSyncTimestampMs() {
        return prefs.getLong(KEY_LAST_SYNC_MS, 0L);
    }

    /**
     * Evaluate a remote feature switch safely with local default fallback.
     */
    public boolean isFeatureEnabled(String flagKey, int appBuildCode, boolean defaultValue) {
        FeatureFlagItem flag = cachedFlags.get(flagKey);
        if (flag == null) return defaultValue;
        if (!flag.enabled) return false;
        if (appBuildCode < flag.minVersionCode) return false;
        return flag.rolloutPercent > 0;
    }

    public static boolean isBanglaLocale() {
        Locale locale = Locale.getDefault();
        return locale != null && "bn".equalsIgnoreCase(locale.getLanguage());
    }

    /**
     * Refresh remote config, feature flags, and live announcements off the main thread.
     */
    public void refreshAsync(boolean force, final SyncCallback callback) {
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_SYNC_MS, 0L);
        if (!force && (now - last) < MIN_REFRESH_INTERVAL_MS && cachedConfig != null) {
            dispatchCallback(callback, true);
            return;
        }

        executor.execute(() -> {
            boolean ok = false;
            try {
                String configRaw = httpGet(REMOTE_CONFIG_URL);
                RemoteConfigSnapshot parsedConfig = parseRemoteConfig(configRaw);

                String flagsQuery = "{\"structuredQuery\":{\"from\":[{\"collectionId\":\"feature_flags\"}],"
                        + "\"where\":{\"fieldFilter\":{\"field\":{\"fieldPath\":\"enabled\"},"
                        + "\"op\":\"IN\",\"value\":{\"arrayValue\":{\"values\":["
                        + "{\"booleanValue\":true},{\"booleanValue\":false}]}}}}}}";
                String flagsRaw = httpPostJson(RUN_QUERY_URL, flagsQuery);
                Map<String, FeatureFlagItem> parsedFlags = parseFeatureFlags(flagsRaw);

                String noticesQuery = "{\"structuredQuery\":{\"from\":[{\"collectionId\":\"announcements\"}],"
                        + "\"where\":{\"fieldFilter\":{\"field\":{\"fieldPath\":\"active\"},"
                        + "\"op\":\"EQUAL\",\"value\":{\"booleanValue\":true}}}}}";
                String noticesRaw = httpPostJson(RUN_QUERY_URL, noticesQuery);
                List<AnnouncementItem> parsedNotices = parseAnnouncements(noticesRaw);

                if (parsedConfig != null) {
                    cachedConfig = parsedConfig;
                    cachedFlags = parsedFlags;
                    cachedAnnouncements = parsedNotices;
                    prefs.edit()
                            .putString(KEY_CONFIG_JSON, configRaw)
                            .putString(KEY_FLAGS_JSON, flagsRaw)
                            .putString(KEY_NOTICES_JSON, noticesRaw)
                            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                            .apply();
                    ok = true;
                }
            } catch (Throwable ignored) {
                // Silent offline fallback to last cached configuration
            }
            dispatchCallback(callback, ok);
        });
    }

    private void dispatchCallback(SyncCallback cb, boolean ok) {
        if (cb != null) {
            mainHandler.post(() -> cb.onComplete(ok));
        }
    }

    private void hydrateFromCache() {
        try {
            String cfg = prefs.getString(KEY_CONFIG_JSON, null);
            if (!TextUtils.isEmpty(cfg)) cachedConfig = parseRemoteConfig(cfg);
            String flg = prefs.getString(KEY_FLAGS_JSON, null);
            if (!TextUtils.isEmpty(flg)) cachedFlags = parseFeatureFlags(flg);
            String ntc = prefs.getString(KEY_NOTICES_JSON, null);
            if (!TextUtils.isEmpty(ntc)) cachedAnnouncements = parseAnnouncements(ntc);
        } catch (Throwable ignored) {
            // Corrupt cache safely ignored
        }
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("Accept", "application/json");
        try {
            if (conn.getResponseCode() != 200) return null;
            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private static String httpPostJson(String urlStr, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            if (conn.getResponseCode() != 200) return null;
            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private static RemoteConfigSnapshot parseRemoteConfig(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject fields = root.optJSONObject("fields");
            if (fields == null) return null;
            return new RemoteConfigSnapshot(
                    readStr(fields, "latestVersionName", "4.26.90 NG"),
                    readInt(fields, "latestVersionCode", 4112),
                    readInt(fields, "minSupportedVersionCode", 4050),
                    readStr(fields, "updateMode", "soft"),
                    readStr(fields, "playStoreUrl", ""),
                    readStr(fields, "directApkUrl", ""),
                    readStr(fields, "releaseNotesEn", ""),
                    readStr(fields, "releaseNotesBn", ""),
                    readBool(fields, "maintenanceMode", false),
                    readStr(fields, "maintenanceMessageEn", ""),
                    readStr(fields, "maintenanceMessageBn", "")
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, FeatureFlagItem> parseFeatureFlags(String raw) {
        Map<String, FeatureFlagItem> map = new HashMap<>();
        if (TextUtils.isEmpty(raw)) return map;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                JSONObject doc = row != null ? row.optJSONObject("document") : null;
                JSONObject fields = doc != null ? doc.optJSONObject("fields") : null;
                if (fields == null) continue;
                String key = readStr(fields, "flagKey", "");
                if (TextUtils.isEmpty(key)) continue;
                map.put(key, new FeatureFlagItem(
                        key,
                        readBool(fields, "enabled", true),
                        readInt(fields, "rolloutPercent", 100),
                        readInt(fields, "minVersionCode", 1)
                ));
            }
        } catch (Throwable ignored) {
            // Keep partial map
        }
        return Collections.unmodifiableMap(map);
    }

    private static List<AnnouncementItem> parseAnnouncements(String raw) {
        List<AnnouncementItem> list = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                JSONObject doc = row != null ? row.optJSONObject("document") : null;
                JSONObject fields = doc != null ? doc.optJSONObject("fields") : null;
                if (fields == null) continue;
                String name = doc.optString("name", "");
                String id = name.contains("/") ? name.substring(name.lastIndexOf('/') + 1) : "notice_" + i;
                list.add(new AnnouncementItem(
                        id,
                        readStr(fields, "titleEn", ""),
                        readStr(fields, "titleBn", ""),
                        readStr(fields, "bodyEn", ""),
                        readStr(fields, "bodyBn", ""),
                        readStr(fields, "ctaLabelEn", ""),
                        readStr(fields, "ctaLabelBn", ""),
                        readStr(fields, "ctaUrl", ""),
                        readStr(fields, "priority", "normal")
                ));
            }
        } catch (Throwable ignored) {
            // Keep partial list
        }
        return Collections.unmodifiableList(list);
    }

    private static String readStr(JSONObject fields, String key, String def) {
        JSONObject obj = fields.optJSONObject(key);
        return obj != null ? obj.optString("stringValue", def) : def;
    }

    private static int readInt(JSONObject fields, String key, int def) {
        JSONObject obj = fields.optJSONObject(key);
        if (obj == null) return def;
        try {
            return Integer.parseInt(obj.optString("integerValue", String.valueOf(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean readBool(JSONObject fields, String key, boolean def) {
        JSONObject obj = fields.optJSONObject(key);
        return obj != null ? obj.optBoolean("booleanValue", def) : def;
    }
}
