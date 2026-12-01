# StatusKeeper privacy notice (draft for release)

StatusKeeper is an independent local status management app, not affiliated with WhatsApp or Meta. It requests read access only to a user-selected WhatsApp media directory or individual media chosen with Android's file picker. It detects only the two official WhatsApp packages. It does not upload media or request Internet, contacts, or all-files access.

Saved copies are stored in Android's media library. Optional automatic save and notifications run on refresh and, if separately enabled, periodic background scans of previously granted folders. No persistent monitoring service or network transfer is used. Android can defer scheduled work. Android 13+ notification permission is optional. The private vault encrypts copies using an authentication-bound Android Keystore key; it does not delete original files. Vault exports are unencrypted gallery copies. Loss of the device key or uninstall may make vault files unavailable.

Preferences and the local media index are stored on the device. Users can delete saved files, clear cached thumbnails, remove vault copies, or remove app data through Android settings. Explicit sharing sends the selected item to the user's chosen recipient app. Use only media you are permitted to save or share.

No ads, analytics, accounts, or billing are included in this preview. This notice must be reviewed and updated before integrating commercial SDKs. Developer support/contact details and a public final privacy URL must be provided before Google Play submission.
