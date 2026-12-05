# Changelog

## 2.9.1 preview (build 23)
- Owner selected EGP 20.00 as Egypt catalog price for permanent non-consumable ad removal. Price is fetched from Play in configured test builds; not hardcoded.
- Package Billing SDK and explicit billing permission in release AAB for Play Console catalog setup. No live ads, no payment initiation in release/public preview; keep the existing safety gate. Verify merged release permission in CI. Actual merchant account, signing, catalog, testing and production verification remain required.


## 2.9 preview (build 22)
- Prepared one-time ad removal via Google Play Billing 9.1.0: localized price, explicit purchase, restore, pending state, signed receipt verification and acknowledgement in a separately enabled license-test debug build. Unknown entitlement blocks test ads. No actual paid product enabled in public APK or ad-free release. Production backend verification and live ads remain prerequisites.


## 2.8 preview (build 21)
- Re-read source and existing copy before duplicate delete/replace; require indexed app-owned media and full SHA-256/length checks. Verify destination before publication; preserve earlier different content when a source fingerprint is reused.
- Persistent local delete suppression; automatic scans skip suppressed content; explicit saving remains available. DB v4 migration and replacement cleanup journal. Failed cleanup retains the copies and retries conservatively.
- Cancel in-flight batch copies, skip obsolete scans, separate preview executor, scaled video frames and memory-pressure cache eviction. No live ads. Device and interruption testing required.


## 2.7 preview (build 20)
- Exact duplicate handling uses SHA-256 plus source filename, MIME and byte size. Byte-identical video means identical encoded duration and frames. Existing copies now offer delete or safe re-download; replacement is created and verified before the previous saved copy is removed.
- Added legacy library migration for original source names, alias-safe lookups and transactional replacement. Bulk/background saves skip exact duplicates.
- Refreshed full-screen image/video preview, metadata header and action layout. Bounded thumbnail queue, bitmap OOM fallback, video pause/cleanup and preview lifecycle guards.


## 2.6 preview (build 19)
- Opt-in rewarded test ad for bulk save plus automatic opening of saved library. All existing free saving remains available; no ads on individual saves. Consent-gated preload, one-use cache, 2-minute process cooldown, skip and failure handling. Release still SDK-free.


## 2.5 preview (build 18)
- Optional Google adaptive test banner (debug only), disabled by default. UMP consent, privacy options, fail-closed on consent errors, hide on ineligible screens, no manual refresh loop.
- Release has no ad SDK; no live ads, billing or fake entitlement. Added ad-free policy gate and tests, four-language settings, updated privacy and launch checklist.


## 2.4 preview (build 17)
- Native animated launch: status ring, photo card, video card and save badge merge into the original launcher icon, followed by brand reveal and fade to Home.
- Android 12+ platform splash theme; older versions use the same midnight launch background. Skip decorative animation if system animators are disabled, avoid replay when resuming an existing task, and cancel callbacks on lifecycle stop.
- No new animation SDK, network access or permission; existing application ID, data and WhatsApp linking unchanged.


## 2.3 preview (build 16)
- Rebrand as StatusSaveKit across launcher, localized UI, notifications and sharing.
- New midnight-purple media/download vector icon, with no tint override in the header.
- Retain application ID, database, preference keys, vault keys and media folders to preserve compatibility.


## 2.2 preview (builds 14–15)
- Remove standalone Tools tab, direct messages, QR, text cards, frame extraction, video split and compression.
- Inline video preview: trim with start/end sliders and extract audio from the currently open video only (M4A).
- Inline photo preview: rotate, square crop, resize, reset and save a separate copy; originals remain unchanged.
- Remove ZXing dependency; retain four localized interfaces.
- Build 15: prevent delayed thumbnail from replacing edited photo, correct light-mode trim labels, record edited image size, update documentation.


## 2.1 preview (build 13)
- Guided linking opens WhatsApp Media directly in the system folder picker after onboarding or selecting an unlinked installed source. Existing grants are retained.
- On upgrade, show guided linking once if an installed source is unlinked. Cancellation does not reopen the picker automatically.
- Modern media path preferred on all supported OS versions, with legacy folder retry. Android requires explicit user folder consent and some OEM pickers may ignore the initial URI.


### 2.0 preview build 12
- Add guarded environment-based upload signing for local release builds, no embedded credentials.
- Compile instrumentation smoke tests for locale resources and SQLite; add five unit tests for folder allowlist.
- Document commercial configuration and required purchase verification; no live billing or ad SDK in preview.


## 2.0 preview
- Arabic, English, French and Spanish UI resources and in-app language selector; locale-aware layouts. Translation and device testing still required.
- Commercial release remains gated on store configuration, upload signing and verified billing/consent integrations.


## 1.9 preview
- Opt-in periodic background scans using WorkManager; only previously granted WhatsApp folders, battery/storage constraints, shared duplicate-safe save path, persisted new-status detection, no continuous service.
- Background scheduling is best effort (15-minute minimum interval); force-stop and device power settings can prevent execution.
- Media export cancellation visibility fix.


## 1.8 preview
- Optional system notifications on foreground refresh, haptic feedback, square/portrait/list galleries.
- Separate private vault: authenticated Android Keystore AES-256-GCM encrypted copies, per-file 16 MB limit, explicit unencrypted export, no deletion of originals, no backup or screen capture. Requires secure device lock; needs real-device validation.
- No ad network, payment integration or full translations yet.


## 1.7 preview
- Video trim/split/resize compression and audio extraction through Media3; local image rotation, square crop, resize and frame extraction; text status cards; QR generation and image decoding.
- Uses explicit document picker for tool inputs, no broad storage permission. Output is local MediaStore; media support depends on device codecs. No commercial integrations yet.


## 1.6 preview
- Search, sorting, virtual albums, file details, WhatsApp share, onboarding, foreground opt-in auto-save and in-app alerts, library statistics, pull-down refresh.
- Non-destructive SQLite v1 to v2 migration; content SHA-256 deduplication for newly saved items; system trash on Android 11+, app-only hiding on Android 10.
- Unit tests for media helpers. No background notification service or paid entitlements yet.


## 1.5 preview (versionCode 6)
- Remove external update check and share the future Play Store listing.
- Detect official WhatsApp variants, automatically select the sole installed variant, and add direct launch.
- Open the correct media folder in the system picker, validate the folder and persist read permission independently.
- Refresh on return from WhatsApp. User approval is required; some devices require manual navigation.


## 1.4 preview (versionCode 5)
- Midnight Premium navy/violet default; light and system appearance, five accent choices, adjustable 2–4 gallery columns.
- Dedicated scrollable settings screen with local preferences, cache size, auto-refresh toggle, privacy, sharing and release links.
- No new network permissions, ads, biometric vault or notification service in this update.


## 1.3 preview (versionCode 4)
- Compact RTL interface, flat rounded controls, vector navigation icons, improved gallery and empty states.
- Theme-aware surfaces and selected navigation feedback.
- Preserves local saving, favorites, selection, sharing and build checks.

## 1.1 (versionCode 2)
- Independent unsaved-only filter alongside photo/video filters.
- Prevent repeated individual and batch saves, including concurrent requests in the same process.
- Share via Android chooser with temporary URI read permission.
- Video playback controls, responsive grid, restored filters after recreation.
- Verify persisted folder permissions and refresh stale thumbnails using file metadata.
- Exclude local signing files and credentials from version control.
- CI runs debug build, lint and unit-test task on pushes and pull requests.

### Known limitations
- No Android SDK or Gradle available in the editing environment; actual APK build and device tests pending.
- Original saved markers do not detect externally deleted gallery copies; deleting a saved file does not reset its marker.
- Access to WhatsApp status folders depends on Android's document provider and user permission.
- No unit tests were included in the original project.

## 1.2 preview (versionCode 3)
- SQLite media index, saved and favorite tabs, rename/delete; previous unindexed copies are not imported.
- Multi-selection and share, cancellation between batch files, direct messaging, frame extraction and rotation.
- Partial dark theme, cache clearing, playback speed and image zoom.
- CI debug APK and unsigned AAB; automated preview release only after a successful build.
- Not device-tested; commercial features and full editing suite still pending.
