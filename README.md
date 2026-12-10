# CloneX — Work Profile PoC v0.4.0-poc.1

CloneX is an Android app-management prototype.

> **PoC branch (`poc/workprofile`), not a stable release.** This build adds a
> work-profile proof of concept (Plan B). Do not merge into `main` until the
> phone verification (V1–V6) passes. Updating from v0.3.1 **wipes stored
> instances** (Room v2 → v3 with destructive migration — dev-stage choice,
> same as v0.2 → v0.3).

## What this version actually does
- Lists launchable apps visible to the package manager.
- Searches the visible app list.
- Launches the original installed app.
- Creates local instance metadata records with a permanent UUID.
- Persists instances in Room (`clonex.db`) — the list survives app restarts.
- Renames instances and deletes them from the stored list.
- Lets you pick a custom icon per instance (Storage Access Framework);
  the URI permission is persisted so the thumbnail still loads after restart.
- Imports APK files (.apk, .apks, .xapk) through the Storage Access Framework
  and reads their metadata safely — label, package name, version, icon —
  without installing, running, or modifying the file. Split packages show
  their base APK plus how many APK entries they contain. Imported APKs can
  be turned into instance records from the Import tab.
- Fixed in v0.3.1: plain .apk files were wrongly treated as split packages
  (every APK is itself a ZIP), so import always failed with
  "File ZIP tidak berisi APK". Split detection is now by file extension only.
- **NEW in v0.4.0-poc.1 (Plan B): work profile.** CloneX can become the
  profile owner of one Android managed profile, install a real second copy
  of an installed app into it, and launch it — with OS-level data isolation.
  See "Work Profile PoC (Plan B)" below.

## What it does NOT do yet
- It does not run cloned apps inside a virtualization engine (there is none).
- It does not isolate app data except through the OS work profile.
- It does not produce installable cloned APK files.
- It cannot make a second copy of a system app (PoC scope: user apps only).
- It cannot make Clone 2 / Clone 3 of the same app — one profile means one
  extra copy per app (Android limit).

Those capabilities require a separately audited virtualization implementation. Do not describe this prototype as a working full cloner.

## Work Profile PoC (Plan B)

How it works — only official public Android APIs, no hidden API, no
reflection, no root, no third-party engine:

1. Engine tab → "Buat Profil Kerja" sends `ACTION_PROVISION_MANAGED_PROFILE`.
   The system creates the profile and copies CloneX into it as profile owner.
2. `ProfileFinalizeActivity` receives `ACTION_PROVISIONING_SUCCESSFUL` inside
   the profile and finalizes it (profile name, enable, minimal policies,
   cross-profile bridge filter, hides the CloneX launcher icon in the profile).
3. Tab Apps → "Clone ke Profil" creates a record (`engineId="workprofile"`)
   and asks `ProfileBridgeActivity` — an activity running *inside* the profile —
   to install the app's APK (read from `ApplicationInfo.sourceDir`, which is
   world-readable) through a public `PackageInstaller` session. The system
   shows an installation confirmation dialog; installs are not silent.
4. "Jalankan" launches the profile copy via `LauncherApps.startMainActivity`.
5. The profile can be paused (quiet mode) from the Engine tab and removed
   from Settings → Accounts.

Honest limits: one work profile per device; one extra copy per app; the
profile belongs to the OS and the user can delete it from Settings any time;
banking / anti-cheat apps may refuse to run inside a profile; the Shelter
pre-test proved provisioning works on the target phone (Redmi Note 14 Pro+
5G / HyperOS), but each step still needs the V0–V9 phone checklist in
`poc-workprofile-prep.md`.

## Build requirements
- JDK 17
- Android SDK Platform 35
- Android Gradle Plugin 8.9.2
- Gradle 8.11.1
- Kotlin 2.0.21

## Build from an Android terminal / compatible IDE
1. Extract this ZIP.
2. Open the `CloneX` folder in an Android Gradle-compatible IDE.
3. Ensure JDK 17 and Android SDK Platform 35 are installed.
4. Run:

   gradle :app:assembleDebug

5. APK output:

   app/build/outputs/apk/debug/app-debug.apk

If the IDE provides Gradle sync/build actions, use those instead of typing the command.

## Package visibility
The manifest includes QUERY_ALL_PACKAGES because the prototype's main function is an app manager. Google Play restricts this permission. Review current Play policy and use targeted `<queries>` declarations if broad visibility is not justified for your distribution route.

## Next engineering milestones
1. ~~Persist instance metadata (Room or SQLite).~~ Done in v0.2.
2. ~~Add icon/name customization for CloneX's own instance cards.~~ Done in v0.2.
3. ~~Import APK files and read their metadata safely.~~ Done in v0.3.
4. ~~Audit and select a virtualization approach.~~ Done in v0.4 evaluation:
   work profile (Plan B) chosen after the NewBlackbox engine route was
   blocked; Shelter pre-test proved provisioning works on the target phone.
5. **v0.4.0-poc.1 (this branch):** work-profile provisioning, install and
   launch of one copy per app, quiet mode, profile removal. Verify V0–V9
   on the phone before deciding on a merge.
6. Implement safe APK export only for apps you own or are authorized to modify and redistribute.
