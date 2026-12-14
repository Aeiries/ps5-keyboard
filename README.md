# TypeLink

Dusty's own Android app that turns his phone into a plain Bluetooth
keyboard for the PS5 — open the app, type, tap Send, close it. No Remote
Play session to leave running, no physical keyboard to plug in.

Native Kotlin, no accounts, no network, nothing stored.

## What it does

- Registers the phone as a standard Bluetooth HID keyboard
  (`BluetoothHidDevice`, API 28+) with a boot-keyboard report descriptor.
- **Make pairable / Connect** button: registers the keyboard and asks
  Android to make the phone discoverable, so the PS5 finds it under
  Settings → Accessories → General → Bluetooth Accessories.
- A clear status line: Not paired / Connecting… / Connected to \<device\>.
- Already-paired devices are listed for one-tap reconnect.
- One big compose field + **Send to PS5**, which types the whole message
  as HID keystrokes (US layout: letters, shifted capitals and symbols,
  digits, common punctuation, spaces, newlines). Dedicated **Enter**,
  **Backspace**, and **Esc** buttons, plus **Clear** for the compose box.
- Optional **Type live** toggle: sends each character as it's typed
  (deletions become Backspaces). Best for straight-ahead typing; editing
  in the middle of earlier text can't be mirrored to the console.

The PS5 has the final say on pairing — whether it accepts a phone as a
keyboard can only be confirmed on the real console.

## Permissions

- `BLUETOOTH_CONNECT` (Android 12+), requested at runtime from the main
  screen; legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` for Android 11 and below.
- Discoverability goes through the system dialog, so no
  `BLUETOOTH_ADVERTISE`.
- Deliberately **no** `REQUEST_INSTALL_PACKAGES` — Play Protect flags
  sideloaded apps that can install packages. (There is no self-updater
  in v1; `version.json` is kept for a possible future browser-download
  update check like AutoMate's.)

## Building

There is no local Android toolchain on the dev machine; builds happen in
GitHub Actions (`.github/workflows/build.yml`):

1. Push to `main` (or run the workflow manually).
2. The workflow sets up JDK 17 + Gradle 8.9, builds a **signed release
   APK**, and publishes/refreshes the GitHub Release tagged **`latest`**
   with the asset **`TypeLink.apk`**.

### Signing keystore (one human step on the first build)

Android requires every update of an app to be signed with the same key.
TypeLink uses its **own** keystore — never AutoMate's.

- **First build ever:** no `KEYSTORE_B64` secret exists yet, so the
  workflow generates a keystore (alias `typelink`, password = the
  `KEYSTORE_PASSWORD` secret if set, otherwise the bootstrap fallback
  `typelink`), signs with it, and uploads it as a workflow artifact
  named **`signing-keystore`**.
- **A human must then:** download that artifact, keep the keystore file
  safe, and set two repo secrets so all future builds sign identically:
  - `KEYSTORE_B64` — base64 of the keystore file (`base64 -w0 release.keystore`)
  - `KEYSTORE_PASSWORD` — the password used when it was generated
    (`typelink` if the fallback was used)
- **Every later build** decodes `KEYSTORE_B64` and signs with the same
  key, so new APKs install over the old one without uninstalling.

If the keystore is ever lost, the app cannot be updated in place — it
would have to be uninstalled and reinstalled. Back it up.
