# StatusKeeper Android — v2.2 preview

Local status saver for already viewed WhatsApp and WhatsApp Business statuses. Independent and not affiliated with WhatsApp or Meta. No account or broad storage permission.

## Features
- Guided folder linking with explicit Android consent; personal and business sources.
- Photo/video filters, selection, saving and sharing, search, sorting, albums, favorites, trash and duplicate detection.
- Midnight theme, four languages, optional background scans, notifications and encrypted vault.
- Contextual preview tools only: trim a video or extract its audio as M4A; rotate, square-crop or resize a photo. Edits save a separate copy; the original is untouched. Edited images are limited to a maximum 2400px dimension. Audio is stored in Music/StatusKeeper.
- No standalone tools tab, direct messaging, QR, text cards, split or compression.

## Build
Gradle 8.13, Java 17, Android SDK 36. Run `gradle :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :app:bundleRelease :app:assembleDebugAndroidTest`. CI publishes a debug-signed preview APK. See COMMERCIAL_SETUP.md for private production signing. Device testing and commercial configuration are still required.

## Limits
Android must grant access to the selected folder. Background work can be delayed. Codec support varies by device. No ads or billing are enabled. Never commit signing secrets. Save media only with permission.
