# NayaGram Android — Project Guide

## Repository & Branch
- Default branch: `MasterPro`
- Application ID / Namespace: `org.nayagram.platform`
- Version config: `gradle.properties` (`APP_VERSION_CODE`, `APP_VERSION_NAME`)
- Main Android library module: `TMessagesProj/`
- App packaging module: `TMessagesProj_App/`

## Non-Negotiable Rules
1. **Google Play 16 KB ELF Page Alignment**: Never enable `jniLibs.useLegacyPackaging = true` for the default Play Store AAB build (`bundleBundleAfat_SDK23Release`). Compressed `jniLibs` is only enabled via `-PcompressApkJniLibs=true` for direct-download APK packaging.
2. **AdMob Demo Integration**: Keep `play-services-ads` / `user-messaging-platform`, `AdMobIntegrationManager.java`, and the test `APPLICATION_ID` meta-data intact with `NayaGramAdsConfig.ENABLE_ADS = false` unless explicitly asked to activate live ads.
3. **Custom NayaGram Features to Preserve**:
   - NG Hub & NayaGram Guard (`Tools/test_ng_hub.py`, `Tools/test_nayagram_guard.py`)
   - Voice Changer in 1-on-1 calls (`VoIPFragment.java`), Group/Channel calls (`GroupCallActivity.java`), and Profile Live Streams (`PeerStoriesView.java`, `StoryRecorder.java`)
   - Aurora Spoilers (`SpoilerEffectBitmapFactory.java` `drawColorful` + `ARGB_8888`)
4. **Before Committing**: Always run:
   - `python3 Tools/test_ng_hub.py`
   - `python3 Tools/test_nayagram_guard.py`
5. **Security**: Never commit real signing keystores, API keys, or secrets to the repository.
