# tunnl

Fast, light OpenVPN client. Import any .ovpn profile and pick which apps use the VPN.

**[Website](https://tunnl.itsash.in)** · **[Download APK](https://github.com/its-ash/tunnl/releases/latest/download/tunnl.apk)** · Get it in **[Ash Store](https://store.itsash.in)**

## Features

- **Any OpenVPN server**: the official OpenVPN 3 core (the engine of OpenVPN Connect) with OpenSSL 3.5,
  compiled to native arm64 code. AES-GCM and ChaCha20-Poly1305 use the CPU's crypto instructions.
- **Import profiles**: tunnl shows in Android's "Open with" and "Share" lists for `.ovpn`, `.conf`
  and `.zip` VPN files (Files, mail, chat, browsers). A provider's `.zip` imports every profile in it,
  with its `ca.crt`, `ta.key`, `client.p12` and other files copied inside. Several files at once work too.
  Inline certificates, `tls-auth`, `tls-crypt`, `tls-crypt-v2`, UDP and TCP, IPv4 and IPv6.
- **Split tunneling**: all apps, only the apps you pick, or every app except the ones you pick.
  Android does the routing, so it costs no speed.
- **Sign-in**: username and password (optionally saved, encrypted with an Android key store key),
  static and dynamic challenges (one-time codes), encrypted private keys, and web sign-in pages.
- **Light**: the VPN runs in a Kotlin service with the native engine. Packets never cross into
  Flutter or the JVM, and no Flutter engine runs while the app is closed.
- **Reliable**: pauses when the phone goes offline and reconnects at once on a new network, keeping
  the tunnel up so no traffic leaks. Works with Android's **Always-on VPN** and **Block connections
  without VPN** (kill switch). Quick Settings tile.
- Live status: connection timer, download and upload speed, totals, VPN address, and the engine log.
- Options: force UDP or TCP, reach the local network while connected, allow old ciphers for old servers.
- Light and dark theme. No account, no tracking, no ads. The only other network call is the update
  check in Settings.

## Install

- **Ash Store**: install [Ash Store](https://store.itsash.in) once, then install and update tunnl from it.
- **APK**: download the [latest APK](https://github.com/its-ash/tunnl/releases/latest/download/tunnl.apk) on your phone and open it. Allow your browser to install unknown apps if Android asks.

Requires Android 8.0 (API 26) or later on a 64-bit ARM phone. Android runs one VPN at a time, so
tunnl and NetShield cannot be on together.

## Develop

Needs Flutter ≥ 3.44, the Android NDK (28.2), CMake, git, perl, and the shared theme package at `../theme`.

```bash
make deps     # fetch OpenVPN 3, asio, fmt, lz4 and build OpenSSL for arm64 (once, ~1 min)
make run      # run on a connected device
make test     # flutter analyze
make build    # release APK (arm64)
make deploy   # bump version, build, tag, push, GitHub release (see store.mk)
```

## Release

`make deploy` follows the Ash Store kit (`store.mk`, `store.json`): it bumps the
version in `pubspec.yaml`, builds, commits, tags `vX.Y.Z`, pushes, and publishes
a GitHub release with `tunnl.apk`. Ash Store and the website pick up the new
version from that release.

## Project layout

```
native/deps.sh                 # pinned OpenVPN 3 core, asio (+ OpenVPN patches), fmt, lz4, OpenSSL build
android/app/src/main/
├── cpp/
│   ├── CMakeLists.txt         # libtunnl.so: -O2, LTO, gc-sections, only JNI symbols exported
│   └── tunnl_jni.cpp          # OpenVPNClient subclass: tun builder, protect, events, logs
└── kotlin/com/itsash/tunnl/
    ├── Engine.kt              # JNI wrapper of one session
    ├── TunnlVpnService.kt     # VpnService: Builder, per-app routing, network changes, notification
    ├── Store.kt               # profiles, settings, key store encrypted secrets
    ├── ProfileFiles.kt        # .ovpn/.conf/.zip reading, inlines referenced cert/key files
    ├── VpnState.kt            # process-wide status + log ring buffer
    ├── TunnlTile.kt           # Quick Settings tile
    └── MainActivity.kt        # Flutter channels, file import, app list, VPN permission
lib/
├── main.dart
├── core/                      # vpn.dart (models + channel), vpn_controller.dart, format.dart
├── screens/                   # home, apps (split tunneling), settings, log
└── widgets/                   # power button, sign-in sheet, app icon
```

## License

No license file is included for tunnl's own code yet. Bundled libraries: OpenVPN 3 core
(MPL-2.0 or AGPL-3.0, used unmodified under MPL-2.0; source at github.com/OpenVPN/openvpn3),
OpenSSL (Apache-2.0), asio (BSL-1.0, with OpenVPN's patches), fmt (MIT), lz4 (BSD-2-Clause).
"OpenVPN" is a trademark of OpenVPN Inc.; tunnl is not affiliated with it.

Built by [itsash.in](https://itsash.in).
