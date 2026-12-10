# CloneX — Hybrid Performance v0.3.1

CloneX is an Android app-management prototype.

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

## What it does NOT do yet
- It does not execute cloned applications.
- It does not isolate app data or create Android user profiles.
- It does not produce installable cloned APK files.

Those capabilities require a separately audited virtualization implementation. Do not describe this prototype as a working full cloner.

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
4. Audit and select a virtualization framework and license.
5. Implement process lifecycle, storage isolation, and compatibility testing.
6. Implement safe APK export only for apps you own or are authorized to modify and redistribute.
