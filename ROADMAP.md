# সংকলন-ৎ (Sankalan-t) — Future Feature Roadmap

**Owner / Studio:** NRST.tech (`Nafis Ahmed`)  
**Current Stable Baseline:** `v1.0.2` (`versionCode = 3`)  
**Planned Phases:** Phase 1.5 (Private Repo + Public Update Split) → Phase 2 (Marketplace & Points in ~10–14 days)

---

## Phase 1.5: Private Source Code + Seamless Public Auto-Update Pipeline

### Goal
Make the main source repository (`NafisAhmed19/sankalan--`) **100% Private** on GitHub Free without breaking in-app auto-updates (`AppUpdateChecker` / `version.json` / `sankalan-t.apk`) for existing users.

### Architecture & Migration Steps (To Implement Later)
1. **Create a Code-Free Public Distribution Repo:** Create an empty public repo (e.g., `NafisAhmed19/sankalan-releases`) containing no Kotlin/Android source code—only GitHub Releases (`sankalan-t.apk` + `version.json`) and optional public legal pages (`docs/privacy.html`).
2. **Scoped Cross-Repo Token:** Generate a fine-grained GitHub Personal Access Token scoped strictly to `NafisAhmed19/sankalan-releases` (`Contents: Read & Write`) and store it in the private repo's GitHub Actions Secrets (`RELEASE_REPO_TOKEN`).
3. **Update Release Workflow:** Configure the release workflow in the private repo to build and sign the APK inside private CI, then publish `sankalan-t.apk` and `version.json` to `NafisAhmed19/sankalan-releases`.
4. **Zero-Downtime Bridge Update Before Locking Repo Private:**
   - Update `DEFAULT_GITHUB_REPO` and `SettingsRepository` migration so the app checks `NafisAhmed19/sankalan-releases` for updates (auto-migrating users previously pointing at `NafisAhmed19/sankalan--`).
   - Ship one final release (`v1.0.3` / `versionCode = 4`) while the old repo is still public (and mirror it to the new releases repo).
   - Once ready, switch `NafisAhmed19/sankalan--` to **Private** in GitHub Settings — existing updated installs continue receiving future updates seamlessly with zero source exposure.

---

## Phase 2: Marketplace & Points Economy (~10–14 days)

### Core Mechanics
1. **Earning Points (`সঞ্চয় পয়েন্ট` / Sankalan Points):**
   - **Unique Per-Referral Random Promo Codes:** Instead of a static reusable referral code, the referrer generates a fresh, high-entropy random promo code (cryptographically random 10–12 character token stored server-side with `status = active`, `referrerUid`, `expiresAt`).
   - **Mutual Reward on Sign-In:** When a brand-new user signs in for the first time and enters a valid unused promo code, **both** the new user (invitee) and the referrer receive bonus points, and the code is immediately marked `redeemed` so it cannot be reused.
   - **Creator Contributions:** Users can design/submit custom stickers, stamps, or decorative packs to expand the shared collection and earn points upon approval/unlocks.
2. **Spending Points:**
   - Redeem accumulated points in the **Marketplace** tab to unlock curated sticker packs, foil frames, textured paper presets, and collector diary covers.
3. **Security & Anti-Abuse Architecture (Required Before Launch):**
   - **Cryptographic Randomness + Server-Side Generation:** Promo codes must be generated via CSPRNG (`SecureRandom` / server-side generator) with sufficient entropy (10–12+ characters from an unambiguous charset) plus rate-limiting so brute-force guessing is impossible.
   - **Atomic One-Time Redemption (No Double-Claim):** Redeeming a promo code must execute inside a server-side atomic transaction (**Firebase Cloud Functions** + Admin SDK) that checks `status == "active"`, `redeemerUid != referrerUid` (no self-referral), and `accountHasRedeemedReferral == false` (strictly once per lifetime), then marks the code `redeemed` and credits both wallets atomically.
   - **Read-Only Client Wallets & Locked Interfaces:** Firestore Security Rules must block clients from directly creating promo codes, modifying `pointsBalance`, or setting `redeemedBy` — client UI only calls a verified server endpoint/callable function, backed by **Firebase App Check (Play Integrity)** and device/cooldown throttling against multi-Gmail farming.
   - **Sticker Moderation:** User-submitted stickers/images must pass review before becoming publicly visible in the Marketplace.
