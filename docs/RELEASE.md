# MonteCarlo Ledger — Release & Signing

This document is the single source of truth for how a release build is produced,
versioned, and signed. It is deliberately explicit about what is **not** yet done
(store signing / Play upload), so the release docs stay truthful.

## 1. Versioning scheme

Declared in `app/build.gradle.kts` → `android.defaultConfig`:

| Field | Current value | Rule |
|-------|---------------|------|
| `versionName` | `1.1.0` | `MAJOR.MINOR.PATCH` (SemVer-style, human-facing). MAJOR = breaking data/behavior change, MINOR = new feature, PATCH = fix. |
| `versionCode` | `2` | Strictly increasing positive integer. Bumped on **every** Play upload; never reused and never decreased (Google Play rejects both). This is a monotonic upload counter, independent of `versionName` arithmetic. |

Update both values in the same commit as the release notes. Match the packaged
manifest to these values before uploading. Android Release records the commit
and SHA-256 of each generated APK and AAB in the build log.

## 2. Signing

Release signing is **optional and gated**. Credentials are read, in order of
precedence, from:

1. Environment variables (used locally and by CI when secrets are configured):
   - `ANDROID_KEYSTORE_BASE64` — base64 of the JKS/P12 keystore. **CI-only input**;
     the release workflow decodes it to `$RUNNER_TEMP/keystore.jks` on the runner.
   - `ANDROID_KEYSTORE_PATH` — path to the JKS/P12 keystore. Set locally to your
     path; the release workflow exports it as `$RUNNER_TEMP/keystore.jks`.
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_PASSWORD`

   The release workflow does **not** accept a keystore *path* as a secret: a path
   secret would name a file that does not exist on the ephemeral runner, so the
   signed build would fail with "keystore not found". It stores
   `ANDROID_KEYSTORE_BASE64` instead, and a step gated to **manual dispatch on main with sign_release selected** decodes it onto the runner and exports the
   `ANDROID_KEYSTORE_PATH` / alias / password variables for the build. On
   `pull_request` that step is skipped, so PR builds carry **no** signing
   credentials and stay unsigned (the release compile gate still runs). Secret
   values are never written to logs — only the materialized path and alias are.
2. A repo-root `keystore.properties` file (gitignored — **never committed**):
   ```properties
   storeFile=/absolute/or/repo-relative/path/release.jks
   storePassword=********
   keyAlias=montecarlo-release
   keyPassword=********
   ```

The `signingConfigs.release` block and the `release { signingConfig = ... }`
assignment only take effect when **all four** of the path/alias/password values
are present (in CI the path is the one materialized from
`ANDROID_KEYSTORE_BASE64`). When they are absent:

- `assembleRelease` still succeeds and produces
  `app/build/outputs/apk/release/app-release-unsigned.apk`.
- The Gradle configuration logs
  `Release signing: DISABLED — ... release output will be UNSIGNED`.

This is intentional: missing signing is a **distribution** blocker (Play upload),
not a **build** blocker. Local builds and the required `Android CI` check must
never break because a developer lacks the keystore.

### Secret hygiene

- `keystore.properties`, `*.keystore`, `*.jks`, `*.p12`, `*.pem`, `*.key` are all
  in `.gitignore`; no keystore, `keystore.properties`, or secret is committed.
- The build never logs passwords or key material — only the keystore path and
  alias, and only when signing is enabled.
- The release workflow passes secrets through step `env:` / `$GITHUB_ENV` rather
  than interpolating them into shell text, and exposes them only on explicitly signed manual builds on main, so a pull request cannot read them.
- Do not commit a keystore. Back it up in a password manager / secret store: a
  lost Play signing key cannot be recovered (only rotated via Play App Signing).

## 3. Commands

```bash
# Unsigned release, works with zero credentials:
./gradlew :app:assembleRelease --no-daemon

# Signed release (keystore.properties present) — same command, signed output:
./gradlew :app:assembleRelease --no-daemon

# Full local pre-flight:
./gradlew --no-daemon :app:assembleRelease :app:bundleRelease :app:testDebugUnitTest
```

CI:

- `.github/workflows/android-ci.yml` — required check **"Android CI"**
  (`:app:testDebugUnitTest` + `:app:assembleDebug`). Unchanged by design.
- `.github/workflows/android-release.yml` — **"Android Release"** — runs
  `:app:assembleRelease :app:bundleRelease --no-daemon`. Both tasks must succeed.
  The job checks the R8 mapping, the archive integrity of
  `app/build/outputs/bundle/release/app-release.aab` and the presence of its
  nonempty configuration and base manifest. Store signing, bundle validation
  with bundletool and installation from a Play track are separate checks.
  - On manual dispatch from main with `sign_release` selected, if the `ANDROID_KEYSTORE_BASE64` secret is
    configured, a step decodes it to `$RUNNER_TEMP/keystore.jks` and exports the
    signing variables, so this run produces a **signed** `app-release.apk`.
  - On `pull_request` and `push`, the signing step is skipped — no credentials reach the
    environment — and the same command produces an unsigned
    `app-release-unsigned.apk`. The release compile gate still runs for PRs.

## 4. Still human-blocked

| Item | Owner | Blocking |
|------|-------|----------|
| Generate / provide the release keystore: base64 it into the `ANDROID_KEYSTORE_BASE64` repo secret and set `ANDROID_KEY_ALIAS` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_PASSWORD` (locally: `keystore.properties`). | Repo owner | Signed `.aab`/`.apk`, Play upload |
| Play Console app entry, store listing, data-safety form, privacy-policy URL in console. | Repo owner | Public release |
| Instrumented Room migration test (`connectedDebugAndroidTest`) on a device/emulator. | Repo owner | Migration confidence evidence |
