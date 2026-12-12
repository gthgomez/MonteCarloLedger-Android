# MonteCarlo Ledger — Google Play Publication Readiness Draft

> **Draft status:** Prepared from source inspection on `campaign/gp-pub-2026-12-08`.
> Final Play Console form submissions, public privacy policy URL hosting, and release
> signing remain owner-controlled actions (see `docs/RELEASE.md` §4).

## 1. Package & Build Identity

- **Package ID (`applicationId`):** `com.montecarlo.ledger`
- **`versionCode`:** `2`
- **`versionName`:** `1.1.0`
- **`minSdk`:** `26`
- **`targetSdk`:** `36` (`compileSdk = 36`)
- **R8 / Shrinking:** `isMinifyEnabled = true` in `release` buildType (`proguard-android-optimize.txt` + `proguard-rules.pro`)
- **Play Billing:** Not implemented in this revision (`com.android.vending.BILLING` is commented out in `AndroidManifest.xml`; no paywall or test bypasses exist).

## 2. Permissions & Dependencies Audit

- **Declared permissions (`app/src/main/AndroidManifest.xml`):**
  - `android.permission.POST_NOTIFICATIONS` — optional local bill/check-in reminders via WorkManager.
  - `android.permission.INTERNET` — optional, user-initiated encrypted cloud vault sync (`VaultHttpClient`). Core ledger, forecasting, CSV import, and local backups work offline.
- **Backup / Auto Backup:** `android:allowBackup="false"` and `android:fullBackupContent="false"` disable automatic backup. On Android 12 and later, `@xml/backup_rules` explicitly excludes app files, databases, preferences, device-protected storage and app-specific external files from cloud backup and device transfer. Verify transfer behavior on the target devices. User-initiated exports and vault sync are separate.
- **Third-party SDKs:** No analytics, advertising, crash-reporting, or bank-aggregation SDKs are declared in `app/build.gradle.kts`.

## 3. Data Safety Form Draft (Play Console)

- **Does your app collect or share any of the required user data types?**
  - **Local-only use:** Ledger data, budgets, goals, assets, debts, and App Lock PIN hashes stay on-device in app-private storage.
  - **Optional Encrypted Cloud Sync:** If the user explicitly initiates **Settings → Encrypted cloud sync** (Create/Join, Push, Pull), the app transmits:
    - User-chosen **vault ID** (in URL path/body)
    - **Access token** derived from passphrase + salt (PBKDF2-HMAC-SHA256)
    - **Client-side AES-256-GCM encrypted ledger snapshot** + nonce + salt + revision number
  - **Data shared with third parties:** None (no ads, analytics, or third-party SDKs).
  - **Security practices:**
    - Data is encrypted in transit (HTTPS required for remote vault servers; localhost HTTP allowed only for dev).
    - Vault snapshots are encrypted on-device before upload; encrypted local backups use PBKDF2-HMAC-SHA256 (310,000 iterations) + AES-256-GCM + HMAC-SHA256.
    - **Deletion** — **Settings → Security & Privacy → Erase local ledger** clears the local ledger, App Lock and reminder settings and recreates an empty default account. Exported files, remote copies and separate vault settings (ID, server URL, revision and sync fingerprints) remain. Erase sends no remote deletion request. A subsequent manual push can replace the remote ledger with an empty one. See [deletion boundaries](../PRIVACY.md#erase-and-deletion-boundaries).

## 4. Financial Features Declaration Draft (Play Console)

- **Category:** Personal finance / budgeting / cash-flow planning tool (manual entry & CSV import).
- **Not offered:** No bank account linking/aggregation, no money transfer or payment processing, no lending/credit origination, no investment/crypto trading, and no personalized financial advice.
- **Disclosures in-app:** Forecasts, 3-month Monte Carlo estimates, and overdraft risk percentages are explicitly labeled as planning estimates (not financial advice) and marked unverified when out-of-sample validation or sufficient history is absent.

## 5. Stochastic & Financial Model Specification

- **Deterministic Cash-Flow Engine (`ContractEngine`):**
  - Integer-only 64-bit `Long` cents arithmetic with overflow checks (`ContractMoney.checkedAdd`).
  - Explicit `as_of` date (no hidden clock reads inside the engine).
  - Canonical event ordering: `(date, sequence, input_index)` where income (`0`) precedes expenses (`1`) and debt minimums (`2`).
  - Month-end anchor preservation across short/leap months (`Jan 31 -> Feb 28/29 -> Mar 31`).
- **Stochastic Simulation (`ContractSimulation` + `CanonicalSimulationConfig`):**
  - PRNG: `SplitMix64` with deterministic seed `42L`.
  - Runs: `500` scenarios across both dashboard and home-screen widget.
  - Horizon: `90` days (`[as_of, as_of + 90 days)`).
  - Variation: Uniform integer percentage variation on income and expenses (calibrated from completed historical months via `MonteCarloCalibrator`, or documented defaults when `< 3` months exist), plus periodic surprise expense checks every `14` days.
  - Overdraft risk (`negative_balance_probability_ppm`): `roundHalfAway(negativeRuns * 1_000_000 / runs)`, where a run counts as negative if its minimum balance (including opening balance) is `< 0`.
  - Safe-to-spend (`safe_to_spend_cents`): `minimumBalanceP10 - reserveCents` using nearest-rank quantile (`index = ceil(N * q) - 1`).
- **Debt Amortization (`ContractDebt`):**
  - Strategies: `snowball` (lowest balance first) and `avalanche` (highest APR first), capped at `360` months.
  - Monthly interest: `roundHalfAway(balance * aprBasisPoints, 120_000)` via `BigInteger`.
  - Minimums: fixed for installment; `max(floor, roundHalfAway(balance * minPaymentPercentBps, 10_000))` capped at balance for revolving.
