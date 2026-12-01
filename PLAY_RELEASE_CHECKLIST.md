# Google Play release checklist

- [ ] Confirm developer contact details, store listing, app name, icons and screenshots, privacy policy URL and Data safety answers.
- [ ] Test folder picker and saved permissions on Android 10–16, including Samsung, Xiaomi and Oppo; test both WhatsApp variants.
- [ ] Test Media3 exports, notification denial, cancelled saves, DB migration, trash and vault key loss/credential changes on physical devices.
- [ ] Review four translated locales and accessibility on devices; run included LocaleSmokeTest on emulator or device (not just compile).
- [ ] Create/protect a production upload key; local signing configuration is available in app/build.gradle. Build using the four SK_UPLOAD_* environment variables and -PrequireSignedRelease=true. Never commit keys or passwords.
- [ ] Configure Play Billing products and verified entitlement handling; integrate consent-compliant ad SDK only after obtaining actual AdMob IDs and consent setup; update privacy policy and Data safety.
- [ ] Submit to required testing track and complete review. No store release, purchase, advertisement or account was created by this preview.
