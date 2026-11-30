# StatusKeeper Android — v1.2 preview

Local-only Android status saver for previously viewed WhatsApp and WhatsApp Business statuses, using user-selected Storage Access Framework folders. No account, network permission, scraping or broad storage permission. Not affiliated with WhatsApp or Meta.

## Preview features
- Separate personal/business sources; photo/video/unsaved filters, refreshed on resume.
- Gallery saving with a persistent SQLite index, duplicate prevention for newly indexed files, saved library, favorites, rename and confirmed deletion.
- Long-press selection, batch save with cancellation between files, Android share sheet, video controls and speed, pinch zoom.
- Bottom navigation, partial dark theme, cache clearing, direct message link, image rotation and video frame extraction.

## Build and install
Android Studio or Gradle 8.13, JDK 17, Android SDK 36. Run `gradle :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :app:bundleRelease`. Debug APK for testing only; AAB is unsigned. CI publishes a pre-release APK if the build and lint pass. Production distribution needs a separate private signing setup. Debug APKs from different runner keys may require uninstalling the prior debug app.

## Limits / pending work
Full English translation and theme coverage, pull-to-refresh, notifications, Room migration, gallery migration of pre-1.2 saved items, stronger content-based deduplication, full image editor, video crop/transcode/splitting, vault/biometric, billing and advertising, device test and Google Play release are not complete. The app cannot access unviewed statuses or bypass Android file restrictions. Delete/re-save detection is available for files indexed by 1.2. Keep source code public only if you intend to share it; never commit signing keys or credentials.
