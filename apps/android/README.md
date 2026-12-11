---
description: "The Android application runs the complete DSH Host and Web client on the device, with native connect, file, download, permission, and window behavior."
---

# DeepSeek Harness for Android

English | [中文](README.zh.md)

## Summary

The Android application is the complete DSH experience on a phone. It ships the Host, so the app starts the same `dsh --profile web` process a computer runs, on a loopback port, and shows its Web client in a WebView: the same HTML, CSS, JavaScript, icons, menus, dropdowns, and settings the browser and Desktop applications render. No computer, terminal, or second-device setup is involved.

The shell owns the parts a browser tab cannot: starting and supervising the Host, the first-launch unpack of the runtime, Android back navigation, the system file picker, downloads, camera and microphone permission bridging, edge-to-edge insets, and the launcher icon. A Host running on a computer remains available from the connect screen.

## Requirements

- A 64-bit ARM Android device (arm64-v8a), Android 8.0 (API 26) or newer.
- About 400 MB of free storage: the runtime unpacks once per app version.
- JDK 21 and Android SDK Platform 35 with Build-Tools 35.0.0 to build from source.

## Build

The runtime assets are generated, not committed, so assemble them before the first build:

```sh
cd apps/android
node scripts/assemble-runtime.mjs --abi arm64-v8a   # needs node, npm, patchelf, zip, ar, tar, xz
printf 'sdk.dir=/path/to/android-sdk\n' > local.properties
./gradlew :app:assembleDebug
```

`assemble-runtime.mjs` downloads the Termux Node runtime for the ABI, installs the published `@deepseek-ai/dsh` Web profile closure, applies the two stubs Android needs, patches the ELF `NEEDED` entries and `RUNPATH`, stages the executables in `app/src/main/jniLibs/<abi>/`, and writes `app/src/main/assets/runtime/node_modules.zip` with its manifest. The result is cached in `apps/android/.runtime-cache/`, so later runs are incremental; pass `--force` to rebuild.

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install it with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

Set `DSH_CLOUD_URL` to a hosted deployment URL to show the connect screen's **Use cloud** button; an unset value hides it.

Run the checks with `./gradlew :app:testDebugUnitTest :app:lintDebug`.

`versionName` comes from the repository root `package.json`, so the application reports the same version as the Web and Desktop applications.

## How the Host runs on the device

The app extracts the runtime into its private files directory on first launch, then executes the bundled Node binary with the packaged `dsh` entry point:

- The Node binary and its shared libraries are the Termux arm64 builds, staged as `lib/arm64-v8a/libnode.so` and its dependencies. Android executes files in the application's native library directory, which is why they carry the `lib*.so` names. `patchelf` rewrites their `NEEDED` entries to the unversioned names Android uses and sets `RUNPATH` to `$ORIGIN`.
- `bash` is linked from the runtime `bin` directory, so the shell tool the Host spawns resolves through `PATH`; `LD_LIBRARY_PATH` points at the native library directory for the same reason.
- Two Android stubs ship with the runtime. `flock` reports the single Host process as uncontended instead of reading `/proc` through a native addon that has no Android build. `node-addon-require-builtin` becomes a JavaScript shim, and Node runs with `--expose-internals`, which gives the Host the module-loader access the native addon would have provided.
- `DSH_PERMISSION_MODE=danger-full-access` is set for the child process: it runs as this app's user inside the app's private directory, where the file-effect sandbox has nothing to confine and its native addon has no Android build.
- `HOME` and `TMPDIR` are app-private directories, and the process starts in the app-private `workspace` directory, which the client offers as a workspace. `HOME/Documents/deepseek-harness/default-workspace` is also created: the workspace picker starts at `HOME`, and the Host's first-use Workspace resolves under `Documents`, so both directories must exist.

The Host binds a loopback port chosen by the system and prints `dsh web: <url>`; the app loads that URL, token included, so the local Host needs no sign-in step. The Host stops when the app process ends.

The runtime patches two filesystem assumptions that Android app data does not share: session metadata falls back to a direct `rename` when hard links are denied, and the JSON store replaces a record in place when `rename` over an existing entry is rejected. The asset manifest carries a runtime revision so an install with an earlier tree re-extracts it.

## Connect to a Host on a computer

Choose **Connect to a computer** on the boot or connect screen. The Web server binds one concrete interface and rejects wildcard addresses, so name the computer's LAN address when the phone must reach it:

```sh
pnpm dsh --profile web --host 192.168.1.10
```

Enter that address, or paste a login link from **Settings → Remote connection** on a signed-in device. **Use cloud** opens a hosted deployment when the build supplies `DSH_CLOUD_URL`. The Host's login page also accepts a token and offers device pairing, which the owner approves from a signed-in browser. Recent Hosts are stored on the device; long-press one to remove it.

The application accepts `dsh://open?url=<encoded>` to connect directly and `dsh://connect?url=<encoded>` to open the connect screen with the address filled in.

## Native behavior

- Downloads from `http` and `https` links go through Android's `DownloadManager` with the page's cookies; blob and data URLs produced by the client's own save actions are written to `Downloads/` through `MediaStore`.
- File inputs open the system document picker, including multiple selection.
- Camera and microphone requests from the page are granted only after the Android runtime permission is approved.
- The system bars are transparent and page content is padded by the status bar, navigation bar, display cutout, and on-screen keyboard insets.
- The app bar stays visible on the connect, boot, and error screens, so **Settings** is reachable everywhere.
- Back walks the Web history, returns from the error, connect, and boot screens, and exits after a second press.
- The launcher icon is the Desktop application icon as an adaptive icon with a monochrome layer for themed icons.

## Limitations

The loopback origin is a plain HTTP origin, so the Web client's camera, microphone, and asynchronous clipboard features behave as they do in any browser on that origin. Serve a Host on a computer over HTTPS (`--tls-cert` and `--tls-key`) or install the deployment's certificate authority on the device when those features are required. A self-signed certificate that the device does not trust fails the page load; the error screen reports it.

The bundled runtime is built for arm64-v8a only. The terminal panel's `node-pty` dependency has no Android prebuild, so an interactive terminal inside the app is unavailable; tools the Host runs through `bash` are not affected.
