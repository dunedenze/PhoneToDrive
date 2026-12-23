# Phone to Drive

An Android app that backs up a folder on your phone to a USB drive plugged into your home router, over Wi-Fi. It runs on a schedule, and you can also start it by hand.

## What it does

- Copies every file in a folder you choose on the phone (including subfolders) to a network share on your router.
- Works with a USB drive plugged into a router that shares it over SMB (Samba). Most routers with a USB port can do this.
- Skips files that are already on the drive with the same size, so repeat runs are quick.
- After each file is safely copied, it can:
  - **Keep it** on the phone (default, nothing is removed),
  - **Delete it** from the phone, or
  - **Move it** into a `backed up` folder inside the chosen folder.
- Deletes or moves a file only after confirming the copy on the drive is the same size as the original.
- Runs on a schedule (every N hours) using Android WorkManager, only on Wi-Fi (unmetered networks). A **Run now** button starts a backup immediately.
- Shows the result of the last run, including any errors.

It is one-way only: phone to drive. Nothing is copied back to the phone.

## Setup

1. Install the APK (see [Downloads](#downloads)). Allow installs from the app you opened it with.
2. Open the app and fill in:
   - **Router address**: usually `192.168.1.1`.
   - **Share name**: the name the router gives the USB drive.
   - **Username and password**: the login for that share. Some routers need file sharing (Samba) turned on in their settings first.
   - **Folder on the drive** (optional): for example `Phone`.
3. Tap **Choose folder** and pick the phone folder to back up, for example `DCIM/Camera`.
4. Pick what happens after a file is backed up.
5. Set **Run every** to the number of hours between runs, or `0` to run only with **Run now**.
6. Tap **Save and schedule**. Tap **Run now** once to test it.

## Notes and limitations

- Android may delay scheduled runs to save battery. Some phone makers (Xiaomi, Samsung, Huawei) stop background apps more aggressively. If scheduled runs don't happen, exclude the app from battery optimisation.
- The router password is stored on the phone in plain text (SharedPreferences). That is fine for a home network, but be aware of it.
- The size check is a quick check, not a checksum. A file that is edited but keeps the same size will be skipped.
- The app copies only files, not empty folders.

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
```

Libraries: [smbj](https://github.com/hierynomus/smbj) for SMB, AndroidX WorkManager and DocumentFile.

## Downloads

All released versions are listed here. The newest is at the top. You can also see every release on the [Releases page](https://github.com/dunedenze/PhoneToDrive/releases).

| Version | Date | Download | Notes |
|---|---|---|---|
| 1.0 | 2026-12-23 | [PhoneToDrive-v1.0.apk](https://github.com/dunedenze/PhoneToDrive/releases/download/v1.0/PhoneToDrive-v1.0.apk) | First release. Debug build, for sideloading. |

To install: download the APK on your Android phone, open it, and allow installs from that source when Android asks.
