# Google Play release checklist

- [ ] Confirm developer contact details, store listing, app name, icons and screenshots, privacy policy URL and Data safety answers.
- [ ] Test folder picker and saved permissions on Android 10–16, including Samsung, Xiaomi and Oppo; test both WhatsApp variants.
- [ ] Test Media3 exports, notification denial, cancelled saves, DB migration, trash and vault key loss/credential changes on physical devices.
- [ ] Review four translated locales and accessibility on devices; run included LocaleSmokeTest on emulator or device (not just compile).
- [ ] Create/protect a production upload key; local signing configuration is available in app/build.gradle. Build using the four SK_UPLOAD_* environment variables and -PrequireSignedRelease=true. Never commit keys or passwords.
- [ ] V2.7 exact duplicate checks, delete/re-download replacement, preview rendering and lifecycle stability tested on real devices and large media.
- [ ] V2.5 debug-only test ads and UMP integration: verify consent success/denial/error, offline behavior, switch off/on, focus/lifecycle, small screens, no banner on empty screens or editors, and no overlapping controls on devices. Release variant currently has no ads SDK.
- [ ] Before enabling live ads: obtain real AdMob IDs, publish privacy messages, verify app readiness/app-ads.txt, age settings, content rights and Data safety. Configure Play Billing and verified ad-free entitlement separately. Publish final privacy policy URL.
- [ ] Submit to required testing track and complete review. No store release, purchase, live ad or account was created by this preview.

- [ ] V2.8: test file mutation, ownership failures, full storage, cancellation mid-copy, process termination between publication and index commit, replacement recovery, trash/restore, manual saving after suppression and memory pressure on actual devices. No live ads configured.

- [ ] V2.9: configure one-time product, license testers and public licensing key for private billing test. Test actual purchase/restore/pending/cancellation/refund. Implement backend verification and revocation before enabling paid production, only after actual ads are available.

- [ ] V2.9.1: verify merged release billing permission and signed AAB internal-track upload. Create the catalog item `statuskeeper_premium`, Buy option `permanent`, intended Egypt price EGP 20.00. Owner must confirm accepted regional price, merchant profile and license testers. Do not activate public payments while production ads/secure entitlement verification are absent.
