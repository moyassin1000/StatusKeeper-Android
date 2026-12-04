# StatusSaveKit 2.6 — commercial configuration
The debug preview now offers opt-in Google test banners. The release variant is offline and contains no advertising SDK. No real ad IDs or billing are configured.

## Play Console
Package: com.statuskeeper.local. Confirm this application ID before the first store upload. Proposed non-consumable product ID: statuskeeper_premium. A one-time upgrade rather than subscription is recommended for an offline utility, subject to owner approval. No price has been chosen. Configure licensed testers and a closed/internal track.

Integrate a supported Google Play Billing version (9.1.0 is documented as released June 18, 2026). Verify purchase tokens and entitlement/revocation with the Play Developer API on a secure backend before unlocking paid capabilities; acknowledge only fulfilled purchases. Keep existing preview features free during testing. Do not store service-account keys in APKs. Document: https://developer.android.com/google/play/billing/integrate

## AdMob
Create the Android app (com.statuskeeper.local) and a banner unit in the owner's AdMob account. Debug uses Google's official sample App ID and adaptive banner ID only, with UMP and a local opt-in. Release implementation is intentionally a no-op. To activate monetization in a future version: configure real app and banner IDs in the release manifest/build configuration, move the reviewed controller and SDKs into release, remove the preview-only gate only for authorized production, publish regional privacy messages in AdMob, configure age/content and consent settings, and test with registered test devices. If sample UMP consent is unavailable, the banner remains hidden rather than bypassing consent. No app-open, ordinary interstitial or native ads. Debug adds the official rewarded test unit for an explicit opt-in bulk-save convenience, with normal free bulk and single save preserved. Never gate normal use on accepting a rewarded ad. No mediation or SSV in this preview; review actual reward delivery on devices and configure a real rewarded unit before any commercial rollout. No manual refresh loop. Keep ads away from vault, file permission, saving and editor screens. Check app-ads.txt and app readiness, rights to user content, privacy policy and Data safety. Never click live ads yourself.

The ad-free entitlement seam is AdsPolicy.hasVerifiedAdFreeEntitlement(); currently always false. Integrate verified purchase/restore/revocation in a later release. No payment button, price or entitlement is active. Local test opt-out is not a paid entitlement.
Official docs: https://developers.google.com/admob/android/quick-start ; https://developers.google.com/admob/android/privacy ; https://developers.google.com/admob/android/banner

## Signing (local)
Keep the existing upload key securely; never create a replacement for an existing Play app without checking its signing arrangement. Set SK_UPLOAD_KEYSTORE to an absolute local path, SK_UPLOAD_STORE_PASSWORD, SK_UPLOAD_KEY_ALIAS and SK_UPLOAD_KEY_PASSWORD through your local secure environment. With Gradle 8.13 and SDK 36:
```sh
gradle --no-daemon -PrequireSignedRelease=true :app:bundleRelease
```
This command fails if any required signing variable is missing. Verify the AAB signature and upload the signed artifact privately to Play Console. The public CI only publishes debug-signed preview APKs. Do not upload signing secrets to the public repository.
