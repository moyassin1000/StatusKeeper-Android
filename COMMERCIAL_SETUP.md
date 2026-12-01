# StatusKeeper 2.0 — commercial configuration (not enabled)
The current APK is a free offline preview. Do not collect payments or initialize ad SDKs until the commercial setup is complete.

## Play Console
Package: com.statuskeeper.local. Confirm this application ID before the first store upload. Proposed non-consumable product ID: statuskeeper_premium. A one-time upgrade rather than subscription is recommended for an offline utility, subject to owner approval. No price has been chosen. Configure licensed testers and a closed/internal track.

Integrate a supported Google Play Billing version (9.1.0 is documented as released June 18, 2026). Verify purchase tokens and entitlement/revocation with the Play Developer API on a secure backend before unlocking paid capabilities; acknowledge only fulfilled purchases. Keep existing preview features free during testing. Do not store service-account keys in APKs. Document: https://developer.android.com/google/play/billing/integrate

## AdMob
Create the Android app and ad units in the owner's AdMob account. Use test ads only during development; configure consent and applicable privacy requirements before live ads. Do not use real ads on a test device. Keep ads out of vault, file permission, saving and editor screens. Update Data safety and privacy policy for actual SDK behavior. No ad IDs have been fabricated.

## Signing (local)
Keep the existing upload key securely; never create a replacement for an existing Play app without checking its signing arrangement. Set SK_UPLOAD_KEYSTORE to an absolute local path, SK_UPLOAD_STORE_PASSWORD, SK_UPLOAD_KEY_ALIAS and SK_UPLOAD_KEY_PASSWORD through your local secure environment. With Gradle 8.13 and SDK 36:
```sh
gradle --no-daemon -PrequireSignedRelease=true :app:bundleRelease
```
This command fails if any required signing variable is missing. Verify the AAB signature and upload the signed artifact privately to Play Console. The public CI only publishes debug-signed preview APKs. Do not upload signing secrets to the public repository.
