# Phone to Drive

An Android app that backs up a folder on your phone to a USB drive plugged into your home router, over Wi-Fi. It runs on a schedule, and you can also start it by hand.

## What it does

- Copies every file in a folder you choose on the phone (including subfolders) to a network share on your router.
- Works with a USB drive plugged into a router that shares it over SMB (Samba). Most routers with a USB port can do this.
- **Find drive** fills in the router address from the Wi-Fi connection, tries to log in without a password, and lists the drives it finds.
- Skips files that are already on the drive with the same size, so repeat runs are quick.
- After each file is safely copied, it can:
  - **Keep it** on the phone (default, nothing is removed),
  - **Delete it** from the phone, or
  - **Move it** into a `backed up` folder inside the chosen folder.
- Before deleting or moving a file, checks that the copy on the drive is identical: the drive's copy is read back and its SHA-256 checksum must match the phone file's.
- Runs every day at a time you choose (for example 02:00), using Android WorkManager and only on Wi-Fi (unmetered networks). A **Run now** button starts a backup immediately.
- Sends a notification when a run copies files or fails. Runs with nothing new stay quiet.
- Shows live progress while a run is going, the result of the last run, and a history of the last 10 runs, including any errors.
- **Test connection** checks the router, login, and share without copying anything.
- The router password is encrypted with the phone's Android Keystore.

It is one-way only: phone to drive. Nothing is copied back to the phone.

## Setup

1. Install the APK (see [Downloads](#downloads)). Allow installs from the app you opened it with.
2. Connect the phone to your home Wi-Fi, open the app, and tap **Find drive**. The app fills in the router address, tries to log in without a password, and lists the drives it finds. Tap the drive you want.
   - If the router asks for a login, type the **username and password** first, then tap **Find drive** again. Some routers need file sharing (Samba) turned on in their settings.
   - If no drives are listed, type the **share name** by hand. The router's USB settings show it.
   - **Folder on the drive** (optional): for example `Phone`.
3. Tap **Choose folder** and pick the phone folder to back up, for example `DCIM/Camera`.
4. Pick what happens after a file is backed up.
5. Set **Run every day at** to a 24-hour time such as `02:00`, or leave it blank to run only with **Run now**. Allow notifications when Android asks, so you see the results.
6. Tap **Save and schedule**. Tap **Run now** once to test it.

## Notes and limitations

- Android may delay scheduled runs to save battery. Some phone makers (Xiaomi, Samsung, Huawei) stop background apps more aggressively. If scheduled runs don't happen, exclude the app from battery optimisation.
- The router password is stored on the phone in plain text (SharedPreferences). That is fine for a home network, but be aware of it.
- Files that are already on the drive with the same size are skipped on the first check. When the phone copy is going to be deleted or moved, the checksum is compared too, so a changed file is copied again before anything is removed.
- Reading the file back for the checksum uses extra Wi-Fi traffic. "Keep" runs skip this check.
- The app copies only files, not empty folders.
- **Find drive** asks the router for its share list (a Windows file-sharing call written into the app). It was tested against a Zyxel router with its file sharing turned on. If it lists nothing, the app also tries common drive names, and you can always type the share name by hand.

## Building from source

Requirements: Android Studio (or the Android SDK), JDK 17.

```
gradle assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Project layout:

```
app/src/main/java/com/example/phonetodrive/
  MainActivity.kt   the settings screen
  Settings.kt       saved settings and the last-run status
  Scheduler.kt      WorkManager schedule (periodic and Run now)
  SyncWorker.kt     the copy job: SMB upload, then keep / delete / move
  Smb.kt            logging in to the router, and finding its drives
  RpcShareList.kt   asks the router for its share list (SMB/RPC)
```

Libraries: [smbj](https://github.com/hierynomus/smbj) for SMB, AndroidX WorkManager and DocumentFile.

## Downloads

All released versions are listed here. The newest is at the top. You can also see every release on the [Releases page](https://github.com/dunedenze/PhoneToDrive/releases).

| Version | Date | Download | Notes |
|---|---|---|---|
| 3.1 | 2026-12-23 | [PhoneToDrive-v3.1.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v3.1/PhoneToDrive-v3.1.apk) | Schedule per folder: every day, every week on chosen days, or once a month on a chosen day. Next scheduled backup shown on the main screen. Fixes for busy files on the router (one backup at a time, safe temporary uploads). A clear message when the saved router password can't be read. |
| 3.0 | 2026-12-23 | [PhoneToDrive-v3.0.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v3.0/PhoneToDrive-v3.0.apk) | Several phone folders, each with its own drive folder, after-copy choice, schedule, and filters (photos, videos, audio, documents, size limit). Restore from the drive. Charging-only option. Connection status dot and a first-run checklist. Larger text and bigger touch targets. |
| 2.1 | 2026-12-23 | [PhoneToDrive-v2.1.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v2.1/PhoneToDrive-v2.1.apk) | Adds a **Stop** button. A stopped backup finishes the file in progress, so no file is left half-copied. |
| 2.0 | 2026-12-23 | [PhoneToDrive-v2.0.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v2.0/PhoneToDrive-v2.0.apk) | New look: Material 3 with Material You colours, a new icon, a status card at the top, four setup steps, autosave, friendly names, confirmation before Delete or Move, and plain-language errors. See [docs/DEVELOPMENT_PLAN.md](docs/DEVELOPMENT_PLAN.md). |
| 1.4 | 2026-12-23 | [PhoneToDrive-v1.4.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.4/PhoneToDrive-v1.4.apk) | Run history, live progress, encrypted password, and a **Test connection** button. |
| 1.3 | 2026-12-23 | [PhoneToDrive-v1.3.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.3/PhoneToDrive-v1.3.apk) | Fixes **Find drive** on Zyxel and similar routers: the share list now loads. |
| 1.2 | 2026-12-23 | [PhoneToDrive-v1.2.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.2/PhoneToDrive-v1.2.apk) | Daily run at a set time (replaces the hours interval). Notifications after runs. SHA-256 check before delete or move. |
| 1.1 | 2026-12-23 | [PhoneToDrive-v1.1.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.1/PhoneToDrive-v1.1.apk) | Adds **Find drive**: fills in the router address, logs in without a password when the router allows it, and lists the drives. |
| 1.0 | 2026-12-23 | [PhoneToDrive-v1.0.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.0/PhoneToDrive-v1.0.apk) | First release. Debug build, for sideloading. |

To install: download the APK on your Android phone, open it, and allow installs from that source when Android asks.
