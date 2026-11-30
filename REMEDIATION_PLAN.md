# সংকলন-ৎ (Sankalan-t) — Controlled Security Remediation & System Preservation Plan

**App Identity:** `com.aistudio.sankalant.vknrzt` (`namespace = "com.example"`)  
**Current Baseline:** `v1.0.2` (`versionCode = 3`), Room DB `"sankalan_local.db"` (`version = 1`), Firebase Named DB `ai-studio-android-80bd457a-8594-4bd6-961d-edb0637fa833`  
**Mode:** Stage-by-stage controlled remediation (NO source edits until each stage is approved; NO automatic GitHub Release / APK push).

---

## 1. Mandatory System Preservation Contract

Every stage below **must preserve**:
1. **Local Database Schema:** Keep `SankalanDatabase` at `version = 1` (`diaries`, `pages` tables in `DiaryEntities.kt`) with zero destructive migrations. Existing user diaries, pages, moods, dates, strokes, photos, and voice notes remain readable.
2. **`.sankalan` Backup Compatibility:** All v1 plaintext `.sankalan` archives (`formatVersion = 1`) must remain 100% restorable alongside any new encrypted v2 format.
3. **Firebase Auth & Firestore:** Keep Google Sign-In (`CredentialManager` + `GetSignInWithGoogleOption` in `AuthScreen.kt`) and the named Firestore database (`R.string.firestore_database_id`) working across existing and new builds.
4. **Core Editor & Export UX:** Preserve Bangla/English typography (`NotoSerifBengali`, `NotoSansBengali`, `Playfair`, `Inter`), `UndoRedoHistory`, voice recording/playback (`VoiceNoteManager`), photo/sticker studio, PDF/PNG/ZIP export (`DiaryExporter`), and manual/auto GitHub Releases update checking (`AppUpdateChecker`, `AppUpdateNotifier`, `AppUpdateJobService`).
5. **Play-Policy Hygiene:** Keep `PickVisualMedia` / SAF (`OpenDocument`, `CreateDocument`), avoid broad storage permissions (`READ_MEDIA_*`), and keep release metadata/permissions compliant.

---

## 2. Pre-Change Architecture & Risk Assessment (Section 12)

### A. Current Project Architecture Summary
- **App Entry & Navigation:** `MainActivity.kt` (`enableEdgeToEdge()`, hosts `SankalanApp()`) → `SankalanApp.kt` (Navigation Compose + state overlays for Reading Mode, Canvas Editor, Page Manager, Studio Sticker Editor, App Lock Gate, Startup Update Dialog).
- **ViewModel & Repositories:**
  - `MainViewModel.kt` → `DiaryRepository.kt` (Room `DiaryDao` + JSON `elementsJson` via Moshi) & `SettingsRepository.kt` (DataStore `sankalan_settings`).
  - `CloudAuthAndFeedbackViewModel.kt` → `CloudAccountAndFeedbackRepository.kt` (Firebase Auth + Firestore `/users/{uid}` and `/feedback`).
- **Feature Modules:**
  - Security: `features/security/AppLockManager.kt` (`PinHasher`, `AppLockManager`, `AppLockGateOverlay`, `SetAppPinDialog`).
  - Backup & Export: `features/export/BackupArchiveManager.kt`, `features/export/DiaryExporter.kt`.
  - Updates: `features/update/AppUpdateChecker.kt` (`AppUpdateChecker`, `AppUpdateNotifier`, `AppUpdateScheduler`, `AppUpdateJobService`, `UpdateAvailableDialog`).
  - Editor & Media: `features/editor/CanvasEditorScreen.kt`, `CanvasEditorModels.kt`, `ParchmentPageRenderer.kt`, `VoiceNoteManager.kt`, `StudioCatalog.kt`, `StudioAssetDrawables.kt`.
  - Settings & i18n: `features/settings/SettingsScreen.kt`, `AccountAndFeedbackCards.kt`, `core/i18n/SankalanStrings.kt`.

### B. Existing Update & Distribution Workflow
- **In-App Checking:**
  - `SankalanApp.kt:320-378` schedules 12-hour `AppUpdateJobService` (`JobScheduler`) and runs an automatic `checkForUpdates(...)` at startup + whenever internet becomes available (`ConnectivityManager.NetworkCallback`).
  - `SettingsScreen.kt:1275-1302` provides manual "Check for Updates", permanent share link (`https://github.com/NafisAhmed19/sankalan--/releases/latest`), and custom repo/URL input (`githubUpdateRepo`).
  - When a higher `versionCode` is found, `UpdateAvailableDialog` / `AppUpdateNotifier` opens `downloadUrl` in the user's external browser (`Intent.ACTION_VIEW`).
- **GitHub Actions CI:**
  - `.github/workflows/main.yml` (push/manual): runs `:app:assembleDebug` and uploads `sankalan-t-debug-apk` artifact.
  - `.github/workflows/release-apk.yml` (manual dispatch): runs `:app:assembleDebug`, copies APK to `dist/sankalan-t.apk`, generates `dist/version.json`, and publishes to GitHub Releases.
- **Planned Future Repo Split (`ROADMAP.md` Phase 1.5):** Moving main source (`NafisAhmed19/sankalan--`) to Private later requires pointing updates to a public code-free distribution repo (`NafisAhmed19/sankalan-releases`) via one bridge release before locking the source repo private.

### C. Existing Signing Configuration
- `app/build.gradle.kts:27-58` defines two `signingConfigs`:
  - `release`: reads `KEYSTORE_PATH` (default `${rootDir}/my-upload-key.jks`), `STORE_PASSWORD`, `keyAlias = "upload"`, `KEY_PASSWORD`, with `isMinifyEnabled = true` and `isShrinkResources = true`.
  - `debugConfig`: uses `${rootDir}/debug.keystore` (`android` / `androiddebugkey` / `android`).
- `.gitignore:20-23` ignores `debug.keystore`, `*.jks`, `*.keystore`, **but explicitly un-ignores `!debug.keystore.base64` on line 23**.
- **Verified Live Release Status:**
  - Both local `.build-outputs/app-debug.apk` and the published `v1.0.2` APK (`sankalan-t.apk`) are signed with `debug.keystore` (`CN=Android Debug, O=Android, C=US`, SHA-1 `B4:45:50:EB:B4:48:8B:C8:86:65:69:6B:77:5A:B3:77:8B:9A:56:B6`, SHA-256 `A0:B9:65:93:C4:54:EC:33:93:9B:3C:7E:A7:61:4C:F2:DF:92:33:39:26:61:AE:6C:92:CD:EC:BF:1B:09:9A:C3`).
  - `app/google-services.json:21` registers **only** this debug SHA-1 (`b44550eb...`) for Google Sign-In.
  - Note: `debug.keystore.base64` is NOT on `NafisAhmed19/sankalan--` `main` (CI reads `secrets.DEBUG_KEYSTORE_BASE64`), **but** the same `debug.keystore.base64` file sits in the local workspace and the public APK carries the publicly known debug cert.

### D. Database & Backup Compatibility Assessment
- **Room (`SankalanDatabase.kt` v1):** No column/entity changes needed for security remediation — zero schema migration risk.
- **Restore Collision Hazard (`DiaryDao.kt:49-53` + `DiaryEntities.kt:34` + `DiaryRepository.kt:582-644`):**
  - `DiaryDao.insertDiary` uses `OnConflictStrategy.REPLACE`. In SQLite, `REPLACE` is `DELETE + INSERT`.
  - `PageEntity` has `ForeignKey(..., onDelete = ForeignKey.CASCADE)` pointing to `DiaryEntity`.
  - **Result:** Restoring a `.sankalan` backup containing a `diary.id` that already exists on device silently **deletes** all existing pages (including newer edits or trash) of that diary and overwrites them!
- **Trash Leak on Export (`BackupArchiveManager.kt:39-62`):**
  - `exportFullBackup` copies `bundle` via `bundle.copy(pages = ...)` without clearing `deletedPages`, so soft-deleted trash pages and un-remapped file paths leak inside `manifest.json`.
- **Orphaned Media & Duplicate Sharing (`DiaryRepository.kt:273-281`):**
  - `duplicateDiary()` and `duplicatePage()` reuse existing `elementsJson` (`blobRef` paths). Any future media file deletion **must** reference-count `blobRef` across all remaining active and soft-deleted pages before deleting a file on disk.

### E. Stop-and-Explain Trade-Offs (User Decisions Needed Before Specific Stages)

1. **Signing Key Change Breaks In-Place Updates (Stage 6):**
   - Android enforces identical signing certificates for in-place updates. An APK signed with a new `release` keystore **cannot** overwrite `v1.0.2` (signed with `debug.keystore`) via package update (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
   - Also, switching `google-services.json` blindly would break Google Sign-In for existing v1.0.2 users. Both the legacy debug SHA-1 **and** the new release SHA-1 must be registered in Firebase/Google Cloud OAuth during the migration window, and users must follow: **Export `.sankalan` backup → Uninstall debug APK → Install release APK → Restore `.sankalan`**.
2. **APK SHA-256 Verification vs Browser Handoff (`REQUEST_INSTALL_PACKAGES` Policy) (Stage 3):**
   - **Option A (Recommended — Play-Policy Compliant, Zero Extra Permissions):** Keep browser download handoff (`Intent.ACTION_VIEW`), pin trusted GitHub repos/hosts, sign `version.json` with an **Ed25519** signature verified against a hardcoded app public key, and display the verified `apkSha256` & release cert fingerprint inside `UpdateAvailableDialog`.
   - **Option B (Direct Sideload Verifier):** Download APK to `cacheDir` inside the app, verify SHA-256 + `PackageInfo` signing certificate, and launch package installer via `FileProvider`. **Trade-off:** Requires `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />`, which is restricted under Google Play policy and triggers extra OS sideload warnings.
3. **`ON_STOP` Relock vs System Pickers / BiometricPrompt (Stage 1):**
   - Launching Android Photo Picker (`PickVisualMedia`), SAF file picker (`CreateDocument` / `OpenDocument`), Share sheet, or platform `BiometricPrompt` briefly moves `MainActivity` to `ON_STOP` / `ON_PAUSE`. Stage 1 must track an `ignoreNextBackgroundLock` guard around system pickers/prompts so users are not unexpectedly locked out right after picking a photo or exporting a PDF/backup.

---

## 3. Master File Modification Matrix

| File Path | Stages | Purpose |
| :--- | :--- | :--- |
| `app/src/main/java/com/example/MainActivity.kt` | Stage 1 | Dynamic `FLAG_SECURE` window protection when App Lock is enabled |
| `app/src/main/java/com/example/app/SankalanApp.kt` | Stage 1, 2 | `ON_STOP` relock lifecycle observer, remove `rememberSaveable` on `isSessionUnlocked`, restore conflict modal wiring |
| `app/src/main/java/com/example/features/security/AppLockManager.kt` | Stage 1 | Re-authentication dialog (`VerifyAppLockDialog`) + optional unlock state holder helpers |
| `app/src/main/java/com/example/features/settings/SettingsScreen.kt` | Stage 1, 2, 3 | Require PIN/biometric to disable/change PIN; backup passphrase & conflict dialogs; update trust indicator + SHA-256 UI |
| `app/src/main/java/com/example/core/i18n/SankalanStrings.kt` | Stage 1, 2, 3, 5 | Bilingual EN/BN strings for lock re-auth, encrypted backup, restore strategy, trusted updates, privacy notice |
| `app/src/main/java/com/example/features/export/BackupArchiveManager.kt` | Stage 2 | Strip `deletedPages` on export; optional AES-GCM + PBKDF2 v2 encrypted `.sankalan` read/write while preserving v1 |
| `app/src/main/java/com/example/core/data/DiaryRepository.kt` | Stage 2, 4 | Non-destructive backup collision handling; ref-counted media deletion on page/diary/reset/save cleanup |
| `app/src/main/java/com/example/app/MainViewModel.kt` | Stage 2, 4 | Expose safe restore mode (`MergeAsCopy` vs `Replace`) & startup orphan media GC hook |
| `app/src/main/java/com/example/core/data/local/DiaryDao.kt` | Stage 2, 4 | Read existing IDs & all `elementsJson` references cleanly for restore collision check and media GC |
| `app/src/main/java/com/example/features/update/AppUpdateChecker.kt` | Stage 3 | Trusted repo/host pinning, signed `version.json` (`Ed25519` + `apkSha256`), custom-repo explicit guard |
| `app/src/main/java/com/example/core/data/SettingsRepository.kt` | Stage 3 | Repo slug/trust validation & Phase 1.5 `sankalan-releases` readiness |
| `app/src/main/java/com/example/features/editor/CanvasEditorScreen.kt` | Stage 4 | Clean up newly created abandoned recordings/photos if editor exits via Cancel |
| `app/src/main/java/com/example/core/cloud/CloudAccountAndFeedbackRepository.kt` | Stage 5 | Remove `email.substringBefore('@')` fallback in `submitFeedback` (`"Sankalan Reader"`) |
| `app/src/main/java/com/example/features/editor/ParchmentPageRenderer.kt` | Stage 5 | Restrict Coil `model` to canonical files inside app `filesDir` media directories |
| `app/src/main/java/com/example/features/studio/StudioAssetDrawables.kt` | Stage 5 | Restrict Coil `model` to canonical files inside app `filesDir` (`user_assets` / `restored_media`) |
| `.gitignore`, `.github/workflows/*.yml`, `app/proguard-rules.pro` | Stage 6 | Remove `!debug.keystore.base64`, sign `:app:assembleRelease` via GitHub Secrets, keep release SHA-1 rules |
| Tests (`InsightsSearchMoodAndLockTest.kt`, `ExportBackupAndUpdateTest.kt`, `DiaryInvariantsAndRepoTest.kt`, `CloudModelsAndRulesParityTest.kt`) | Stage 1–5 | Unit & Robolectric verification per stage |

---

## 4. Detailed Stage-by-Stage Execution Plan

### Stage 1 — App Lock Hardening & Lifecycle Privacy (`Priority 0`)
**Goal:** Close every App Lock bypass without breaking `BiometricPrompt`, SAF pickers, Photo Picker, or Welcome intro.

1. **In-Memory Unlock State (`SankalanApp.kt:303`):**
   - Change `var isSessionUnlocked by rememberSaveable { mutableStateOf(false) }` to non-saved state (`remember { mutableStateOf(false) }`) or keep an in-memory field inside `MainViewModel` (resetting automatically on cold start / OS process death).
2. **Lifecycle Background Relock (`SankalanApp.kt`):**
   - Attach a `DisposableEffect(lifecycleOwner, settings.lockEnabled)` observing `Lifecycle.Event.ON_STOP`.
   - Maintain a lightweight transient guard (e.g., `suspendBackgroundLockWhileSystemOverlayOpen = true` before launching `PickVisualMedia`, `CreateDocument`, `OpenDocument`, `ACTION_SEND`, or `BiometricPrompt`, cleared on activity result / `ON_RESUME`) so external Android pickers do not trigger unwanted relocks.
   - When the user genuinely leaves the app (`ON_STOP` without active system picker) and returns, `isSessionUnlocked = false` forces `AppLockGateOverlay`.
   - Ensure `VoiceNoteManager.stopPlayback()` / recording is unaffected unless appropriate, and `PendingStartupUpdate` stays suppressed until unlocked (`SankalanApp.kt:888-890`).
3. **Re-Authentication Gate on Settings Actions (`AppLockManager.kt`, `SettingsScreen.kt:998-1052`):**
   - Add `VerifyAppLockDialog` in `AppLockManager.kt` supporting both current PIN verification (`lockManager.verifyPin`) with existing brute-force cooldown **and** platform Biometric button (`lockManager.launchBiometricUnlock`).
   - Intercept **Disable App Lock** (`onCheckedChange(false)` at `SettingsScreen.kt:1018`) and **Change PIN** (`settings_set_pin_btn` when `hasPin == true` at `SettingsScreen.kt:1029`): open `VerifyAppLockDialog` first; only execute `onLockEnabledChange(false)` or `SetAppPinDialog` after verification succeeds.
   - *(Note: Also verify `app/src/main/java/com/example/core/i18n/SankalanStrings.kt` has EN/BN labels for current-PIN verification.)*
4. **Window Privacy Flag (`MainActivity.kt:9-15`):**
   - Toggle `WindowManager.LayoutParams.FLAG_SECURE` dynamically from `SankalanApp` / `MainActivity` **only when `settings.lockEnabled && lockManager.hasPin()`**, preventing Android Recents thumbnails and screenshots of locked journals while keeping normal screenshot sharing working when App Lock is off.
5. **Stage 1 Verification:**
   - Update `InsightsSearchMoodAndLockTest.kt` (PIN change/disable re-auth state checks).
   - Run `gradle :app:testDebugUnitTest` and `gradle :app:assembleDebug`.

---

### Stage 2 — Backup Archive Privacy, Collision-Safe Restore & Encryption (`Priority 1`)
**Goal:** Prevent trash leakage, eliminate destructive ID-collision overwrites, and add optional AES-GCM encryption while preserving v1 `.sankalan` compatibility.

1. **Strip Soft-Deleted Pages on Export (`BackupArchiveManager.kt:39-62`):**
   - In `exportFullBackup()`, explicitly copy `bundle.copy(pages = ..., deletedPages = emptyList())` so soft-deleted pages (`Recently Deleted`) and their local `blobRef` paths never appear inside `manifest.json`.
   - Also validate every packed `media/` source file is canonicalized inside `app.filesDir` / `app.cacheDir` before archiving.
2. **Collision-Safe Restore (`DiaryDao.kt`, `DiaryRepository.kt:582-644`, `SettingsScreen.kt`):**
   - Add `@Query("SELECT id FROM diaries") suspend fun getAllDiaryIds(): List<String>` and `@Query("SELECT id FROM pages") suspend fun getAllPageIds(): List<String>` in `DiaryDao.kt`.
   - Update `DiaryRepository.restoreDiariesFromBackup(restored, conflictStrategy)`:
     - **`KEEP_BOTH_COPY` (Safe Default):** If a restored `diary.id` or `page.id` already exists in Room, generate fresh UUIDs for colliding diaries/pages (`newDiaryId`, `newPageId`), append `" (Restored)"` or preserve title cleanly, and update `pageOrderCsv` + `page.diaryId` so existing journals are **never** wiped by `OnConflictStrategy.REPLACE` + `ForeignKey.CASCADE`.
     - **`REPLACE_EXISTING` (Explicit User Choice):** Only overwrite matching IDs if the user explicitly confirms replacement in a dialog showing which existing diary titles conflict.
   - Pre-inspect backup summary (number of journals, pages, encrypted vs plaintext, number of conflicting IDs) in `SettingsScreen.kt:1099-1119` before calling `onRestoreBackupSuspend`.
3. **Optional AES-256-GCM Encrypted `.sankalan` v2 (`BackupArchiveManager.kt`, `SettingsScreen.kt`, `SankalanStrings.kt`):**
   - Keep **v1** plaintext ZIP (`manifest.json` + `media/*`) 100% readable in `readFullBackup(context, inputStream, passphrase: String?)`.
   - Add **v2** encrypted container option (optional passphrase prompt on Export; password prompt on Restore if v2 detected):
     - Header JSON `backup_meta.json` (`formatVersion = 2`, `kdf = "PBKDF2WithHmacSHA256"`, `iterations = 120000`, `saltHex`, `ivHex`, `cipher = "AES/GCM/NoPadding"`) + encrypted inner ZIP blob `payload.enc` (or encrypt whole serialized v1 archive stream via `CipherOutputStream` / bounded GCM chunks — encrypting the inner ZIP keeps `manifest.json` + all `media/*` uniformly confidential without leaking filenames or timestamps inside ZIP central directory!).
     - Use bounded chunking (`MAX_TOTAL_RESTORED_BYTES` / `MAX_ARCHIVE_ENTRIES`) inside the decrypted inner stream too, preventing zip-bomb attacks inside encrypted payloads.
4. **Stage 2 Verification:**
   - Extend `ExportBackupAndUpdateTest.kt`:
     - Verify `deletedPages` are excluded from exported `manifest.json`.
     - Verify colliding `diary.id` / `page.id` restore in `KEEP_BOTH_COPY` preserves pre-existing Room diary & pages.
     - Verify encrypted v2 export + restore (correct passphrase succeeds, wrong passphrase fails cleanly, v1 plaintext `.sankalan` still restores cleanly).
   - Run `gradle :app:testDebugUnitTest`.

---

### Stage 3 — Update Channel Pinning & Signed Manifest Verification (`Priority 1`)
**Goal:** Eliminate unverified/spoofable update targets and integrate cryptographic verification for `version.json` + APK digests. *(Confirm Option A vs Option B before coding this stage!)*

1. **Trusted Source Pinning (`AppUpdateChecker.kt:83-143`, `SettingsRepository.kt:62-66, 129-131`):**
   - Define `TRUSTED_DEFAULT_REPO = "NafisAhmed19/sankalan--"` (with built-in migration support for `"NafisAhmed19/sankalan-releases"` when Phase 1.5 goes live) and `TRUSTED_DOWNLOAD_HOSTS = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "github-releases.githubusercontent.com")`.
   - Automatic background checks (`SankalanApp.kt` + `AppUpdateJobService`) should only silently accept official trusted hosts unless the user explicitly confirmed a custom override URL in Settings (`isCustomUpdateRepoConfirmed` boolean in `SettingsRepository`, with a clear warning banner in `SettingsScreen.kt:1169-1178`).
   - Enforce `validateReleaseDownloadUrl(url, isOfficialRepo)`: for official repo releases, require `https://` + `TRUSTED_DOWNLOAD_HOSTS` and reject non-official redirect targets (`conn.url`).
2. **Signed `version.json` + Integrity Metadata (`AppUpdateChecker.kt:60-66`, `release-apk.yml:82-96`):**
   - Extend `UpdateReleaseManifest` (keeping unknown/optional fields backward-safe for Moshi):
     - `apkSha256: String = ""`
     - `signingCertSha256: String = ""`
     - `minSupportedVersionCode: Int = 0`
     - `signature: String = ""` (Base64 Ed25519 signature over canonical `"versionCode|versionName|downloadUrl|apkSha256|signingCertSha256"`).
   - Add pure-Java/Android signature verifier (note: `Signature.getInstance("Ed25519")` is API 33+, so for `minSdk = 24` use either ECDSA P-256 `SHA256withECDSA` — **built into Android KeyStore/Conscrypt since API 14+**! Very important platform catch: `SHA256withECDSA` over P-256 `secp256r1` works natively on **every API 24–36 device with zero external dependencies!**).
   - Enforce strict verification once a release signing public key is configured; preserve clean error reporting if signature or host check fails.
   - Surface verified `apkSha256` snippet + copy action in `UpdateAvailableDialog` (Option A) or verified in-app `FileProvider` installer (Option B, if user explicitly chooses sideload verifier over Play-Policy no-`REQUEST_INSTALL_PACKAGES`).
3. **Stage 3 Verification:**
   - Extend `ExportBackupAndUpdateTest.kt` for canonical payload signing (`SHA256withECDSA`), tampered manifest rejection, untrusted host/redirect rejection, and trusted GitHub URL allowlist.
   - Run `gradle :app:testDebugUnitTest`.

---

### Stage 4 — Media Deletion & Reference-Counted Garbage Collection (`Priority 2`)
**Goal:** Stop deleted voice notes, photos, reset pages, and deleted diaries from leaving orphaned files on disk without breaking Undo/Redo or duplicated diaries.

1. **Media Inventory & Reference-Counting Helper (`core/data/MediaStorageCleaner.kt` or `DiaryRepository.kt`):**
   - Add `@Query("SELECT elementsJson FROM pages") suspend fun getAllPageElementsJson(): List<String>` in `DiaryDao.kt` (includes both active and soft-deleted pages so trash-restorable media is **never** prematurely deleted!).
   - Helper `extractManagedMediaPaths(elementsJson)` / `isManagedPageMediaPath(context, path)`:
     - Canonicalizes `File(path)` and returns true **only** if under `filesDir/voice_notes/`, `filesDir/diary_media/`, or `filesDir/restored_media/`.
     - Never touches `user_assets/` (managed separately by `StudioUserStore` because users reuse custom stickers across multiple diaries) or external paths.
2. **Lifecycle Hook Points:**
   - `permanentlyDeletePage(pageId)`: snapshot page's media paths before `dao.deletePagePermanentlyById(pageId)`; afterwards query all remaining `pages.elementsJson` and delete any unreferenced files.
   - `deleteDiary(diaryId)`: snapshot all pages' media paths before `dao.deleteDiaryById(diaryId)` (`CASCADE` deletes all pages); afterwards delete only files not referenced by any remaining diary (protects `duplicateDiary()` copies!).
   - `resetPage(diaryId, pageId)`: snapshot page's media paths before clearing `elementsJson = "[]"`; afterwards GC unreferenced paths.
   - `savePageChanges(diaryId, updatedPage)`: diff previous DB `elementsJson` media paths vs saved `updatedPage` media paths; GC removed paths only after Room commit succeeds (so mid-edit **Undo/Redo** inside `CanvasEditorScreen.kt` keeps files intact until final Save!).
   - `CanvasEditorScreen.kt`: Track `sessionCreatedMediaPaths` (`voice_notes` / `diary_media` created during an active edit session). If user presses **Cancel / Back** without saving, delete any `sessionCreatedMediaPaths` not already saved in Room.
3. **Startup / Periodic Safe Sweep (`MainViewModel.kt`):**
   - After `seedDemoDiaryIfFirstLaunch()` and Room load, sweep files inside `voice_notes/`, `diary_media/`, and `restored_media/` older than e.g. 5 minutes that are absent from the Room `pages` reference set (never blocking UI thread, running on `Dispatchers.IO`).
4. **Stage 4 Verification:**
   - Extend `DiaryInvariantsAndRepoTest.kt`:
     - Verify `permanentlyDeletePage`, `resetPage`, `deleteDiary`, and `savePageChanges` delete orphaned `voice_notes`/`diary_media` files.
     - Verify `duplicateDiary` / `duplicatePage` prevents deleting shared media files when only one copy is deleted.
     - Verify `softDeletePage` preserves files until permanent deletion.
   - Run `gradle :app:testDebugUnitTest`.

---

### Stage 5 — Feedback Privacy & Coil Local-Only Image Surface Hardening (`Priority 2`)
**Goal:** Prevent email handle leakage in public/community feedback and block Coil from resolving non-verified external URIs/paths via `blobRef`.

1. **Feedback Author Privacy (`CloudAccountAndFeedbackRepository.kt:176-181`, `AccountAndFeedbackCards.kt`):**
   - Remove `.ifBlank { auth.currentUser?.email?.substringBefore('@')?.trim().orEmpty() }` on line 179 so un-named users default to `"Sankalan Reader"` instead of exposing their Gmail local-part in `/feedback`.
   - Ensure `AccountAndFeedbackCards.kt` feedback author field never pre-populates from email handle and displays a clear bilingual note that feedback comments are shared with signed-in readers.
2. **Coil Surface Hardening (`ParchmentPageRenderer.kt:806-812`, `StudioAssetDrawables.kt:88-93`):**
   - Extract a shared helper `resolveAllowedLocalMediaFileOrNull(context: Context, rawPath: String?): File?`:
     - Returns `File` only if `rawPath` is non-blank, does not contain URL schemes (`http://`, `https://`, `content://`, `file://` if not a file path), `canonicalFile.exists()`, and its `canonicalPath` resides strictly under `filesDir/diary_media/`, `filesDir/restored_media/`, or `filesDir/user_assets/`.
     - When `null`, **do NOT pass raw `String` `blobRef` to `AsyncImage`** — render clean paper/placeholder state instead.
3. **Stage 5 Verification:**
   - Update `CloudModelsAndRulesParityTest.kt` (author fallback never uses email local-part) and `ExportBackupAndUpdateTest.kt` (unit tests for `resolveAllowedLocalMediaFileOrNull` rejecting remote URLs and `/data/data/.../shared_prefs/...`).
   - Run `gradle :app:testDebugUnitTest`.

---

### Stage 6 — Release Signing Migration & Repository Hygiene (`Priority 0` Infrastructure — Requires Owner Confirmation)
**Goal:** Transition cleanly from `debug.keystore` distribution to a private release signing key without breaking Firebase Auth or silently stranding existing users.

1. **Repository & `.gitignore` Cleanup:**
   - Remove `!debug.keystore.base64` from `.gitignore:23` (add `debug.keystore.base64` to ignored patterns).
   - Remove `debug.keystore.base64` from working tree and rewrite/clean any remote Git history if it was ever pushed, or rotate any exposed secrets.
2. **Generate Private Release Keystore (Outside Git / In Owner Vault):**
   - Owner generates dedicated `upload-release.jks` (`keyAlias = "upload"`) locally (never committed to Git).
   - Add GitHub Actions Secrets to private repo: `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`, `KEY_ALIAS`.
   - Also keep `SIGNING_EC_PRIVATE_KEY` secret in CI (and matching ECDSA public key pinned in app for Stage 3 `version.json` signing).
3. **Firebase & Google Cloud OAuth Dual-Fingerprint Window:**
   - Register the **new release SHA-1 and SHA-256** in Firebase Project Settings (`gen-lang-client-0474030755`) and Google Cloud OAuth Client **alongside** the existing `debug.keystore` SHA-1 (`b44550eb...`), then download updated `app/google-services.json`.
   - Keeping both fingerprints allows v1.0.2 users AND new release users to sign in seamlessly during the migration period.
4. **CI Workflow Switch (`release-apk.yml`, `main.yml`, `app/proguard-rules.pro`):**
   - Switch `.github/workflows/release-apk.yml` from `:app:assembleDebug` to `:app:assembleRelease` using the `release` `signingConfig` (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`) and verified R8 rules in `app/proguard-rules.pro`.
   - Test a local `:app:assembleRelease` (or CI dry-run) with Moshi/Room/Firestore/Biometric/UpdateChecker to ensure R8 stripping breaks nothing.
5. **User Migration Bridge (Before Publishing Release-Signed APK):**
   - Coordinate with `ROADMAP.md` Phase 1.5 (`sankalan-releases` public repo split if making `sankalan--` private).
   - Include clear bilingual migration notice in release notes & `UpdateAvailableDialog` changelog:
     > *"This release upgrades app signing security. Please Export a `.sankalan` backup in Settings → Uninstall your older v1.0.x version → Install the new release APK → Restore your `.sankalan` backup."*
6. **Stage 6 Verification:**
   - Verify APK signature via `apksigner verify --print-certs` confirms **no** `CN=Android Debug` cert.
   - Verify `.gitignore` blocks `*.keystore`, `*.jks`, and `*.base64`.
   - Full `gradle :app:testDebugUnitTest` + `gradle :app:assembleRelease` verification (only publish/release if owner explicitly approves).

---

## 5. Regression Matrix

| Change Area | Potential Regression Risk | Safeguard Built Into Plan |
| :--- | :--- | :--- |
| Stage 1 `ON_STOP` lock | Locking user out right after Photo Picker, SAF Export/Restore, Share, or BiometricPrompt returns | Track transient system-overlay exemption flag cleared on result / `ON_RESUME` |
| Stage 1 `FLAG_SECURE` | Preventing users from taking normal screenshots of their own diary art when lock is OFF | Enable `FLAG_SECURE` **only** when `settings.lockEnabled && lockManager.hasPin()` |
| Stage 2 Restore strategy | Existing Room diary wiped by `REPLACE`+`CASCADE`, or broken restore of legacy v1 `.sankalan` backups | Default `KEEP_BOTH_COPY` UUID remap on conflict + full v1 plaintext reader retention |
| Stage 3 Signature check | Older API 24–32 phones crashing if using Ed25519 JCA (`API 33+`) or rejecting custom test repos | Use P-256 `SHA256withECDSA` (API 14+ native) + explicit UI warning/opt-in for custom repo |
| Stage 4 Media GC | Deleting photos/voice notes shared with a `duplicateDiary()` copy, or deleted prior to Editor `Undo/Redo` | Query all remaining Room `pages.elementsJson` (active + trash) before unlinking; GC only on Save/Permanent Delete/Discard |
| Stage 5 Coil filtering | Breaking valid `diary_media`, `restored_media`, or `user_assets` images | Canonicalize under exact `filesDir` subdirectories; add explicit unit tests for all 3 valid dirs + invalid paths |
| Stage 6 Release Key + R8 | `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, Google Sign-In failure, or Moshi/Firestore crash under R8 `isMinifyEnabled = true` | Dual SHA-1 in Firebase, clear `.sankalan` migration bridge guide, verify `:app:assembleRelease` + `proguard-rules.pro` |
