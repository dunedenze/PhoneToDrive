# Development plan: Phone to Drive 2.0

## Goals
- **Practical:** the first screen says what is happening and what to do next.
- **Intuitive:** set up in four clear steps, with no typing of times or guessing what a choice does.
- **Nice:** Material 3 with Material You colours (follows the phone's wallpaper colours) and dark mode.
- **Safe:** a file is never removed from the phone unless its copy on the drive has been checked. Destructive choices need confirmation. Passwords are encrypted.

## Decisions
- **Keep the Android Views framework, add Material 3 Components.** The working sync code is unchanged, so the risk stays low. Compose would mean rewriting the screen and retesting everything.
- **Autosave with a short delay** (0.7 s after the last change, and when the app is paused). The Save button goes, so nothing is lost or forgotten.
- **Friendly names on screen, real names underneath.** `(usb2_sdb1)FOTOS` shows as `FOTOS`; the real name is still used to connect.
- **Adaptive icon with a monochrome layer**, so Android 13+ can tint it to match the wallpaper.

## Phases
1. **Foundation (done in 2.0):** Material 3 theme, Material You colours, adaptive and monochrome icon.
2. **Screen (2.0):** status card at the top with progress; sections for Router, Folder, After a copy, Schedule, and History; autosave.
3. **Safety and clarity (2.0):** confirmation before Delete or Move; plain-language errors with a suggested fix; password show/hide; time picker.
4. **Polish (later):** run-history details, notification tap opens the app, accessibility check (large text, screen readers), first-run walkthrough.

## Safety rules (apply to every change)
- Delete or Move only after the checksum on the drive matches.
- Destructive settings need a confirmation dialog that says what will happen.
- A failed run is never silent: it appears in the status card and the history, and can send a notification.
- Passwords are stored only encrypted (Android Keystore).
- Every change to sync logic gets a unit test, and the live router test runs before each release.

## Testing
- **Unit tests:** share-list encoding, scheduling times, friendly names, error messages.
- **Live router test:** read-only check against the router (`LIVE_ROUTER_HOST`).
- **Device checklist before each release:** install over the previous version; Find drive; Test connection; Keep run; Delete run on a test folder; Move run on a test folder; dark mode; rotation; screen reader on the status card.

## Releases
- Versioned tags (`v2.0`, `v2.1`...), APK attached, README table updated.
- Each release lists what changed and any step the user must take after installing.
