# tunnl (package: tunnl / com.itsash.tunnl)

OpenVPN client. Flutter is the UI only. The VPN is a Kotlin `VpnService` plus the OpenVPN 3 core
(C++, `libtunnl.so`, arm64 only). No Flutter engine runs for the VPN.

## Data path (keep it this way: it is why tunnl is fast)

- `TunnlVpnService` starts `Engine.connect()` on thread `tunnl-engine`. The core calls back
  `establish(config)` once; Kotlin builds the `VpnService.Builder` and returns `pfd.detachFd()`.
  From then on the core reads/writes the tun fd on its own asio loop. Packets never cross JNI.
- JNI carries only control: connect/stop/pause/resume/reconnect/stats/info, events, logs,
  `protect(fd)`, `localNetworks(v6)`.
- `establish` config lines (from `tunnl_jni.cpp`): `addr|route|exclude <ip> <prefix> <v6>`,
  `dns <ip>`, `domain <d>`, `mtu <n>`, `session <name>`, `remote <ip> <v6>`, `proxy <host> <port>`.
  `exclude` is used on API 33+ only; below that `routeEmulation=1` makes the core emit include-only routes.
- Per-app routing is Android's `addAllowedApplication` / `addDisallowedApplication` (Settings mode
  `ALL` / `ONLY` / `EXCEPT`). Unconfigured address families stay blocked (no `allowFamily`): leak-safe.
- `tunPersist=true`: the tun stays up across reconnects. Network callback: lost → `pause`, new
  network → `reconnect(0)`, back from pause → `resume`.

## Native build

- `native/deps.sh` (run by `make deps`, `run`, `build`): pinned OpenVPN 3 commit, asio + the
  OpenVPN asio patches from `openvpn3/deps/vcpkg-ports/asio`, fmt (header-only), lz4, OpenSSL 3.5
  static for `android-arm64` with unused features off (`OPENSSL_OPTS`; `no-module` builds the
  legacy provider in, for BF-CBC). Output in `native/third_party/` (git-ignored).
- `android/app/src/main/cpp/CMakeLists.txt`: compiles `tunnl_jni.cpp`, `ovpncli.cpp`,
  `data_epoch.cpp`, `lz4.c`. `exports.map` exports only `JNI_OnLoad` and `Java_com_itsash_tunnl_*`.
  ~4.9 MB .so (~2.2 MB in the APK).
- R8 keeps `Engine`, `Engine$Host` and the host callbacks (`proguard-rules.pro`): they are found by name from C++.
- Bump a dependency: change the tag in `deps.sh`, run `make deps`, rebuild.

## Channels (`MainActivity.kt` ↔ `lib/core/vpn.dart`)

- `com.itsash.tunnl/control`: `profiles`, `lastId`, `pick` (multi-select), `takeIncoming` (both return
  `[{name, content} | {name, error}]`), `import({name, content})`,
  `rename`, `delete`, `setCredentials`, `connect({id, username?, password?, response?, keyPassword?, save})`
  (asks VPN permission first; returns false if refused), `disconnect`, `settings`, `updateSettings(map)`,
  `apps`, `appIcon`, `log`, `version`, `vpnSettings`, `openUrl`. Native → Dart: `incoming` (a file
  was opened or shared; Dart then calls `takeIncoming`).
- `com.itsash.tunnl/state` (EventChannel): `{type: state, phase, profileId, profileName, detail, error,
  need, challenge, challengeEcho, url, since, info}` on every change, and `{type: stats, bytesIn,
  bytesOut, rateIn, rateOut}` every second while listened to.
- Credentials typed in the UI go to the service in memory (`TunnlVpnService.Pending`), never in an Intent.

## Opening files (`ProfileFiles.kt`, manifest)

- "Open with" / "Share" filters: VIEW by MIME (`application/x-openvpn-profile`, `ovpn`, `octet-stream`,
  `text/plain`, `zip`, ...) and by path (`.ovpn .conf .zip .tblk .vpn`, a few case variants); SEND and SEND_MULTIPLE.
- `.zip` bundles: every `.ovpn` / `.conf` inside becomes a profile; referenced files (`ca`, `cert`, `key`,
  `tls-auth` (+ `key-direction`), `tls-crypt(-v2)`, `pkcs12` (base64), `extra-certs`, `dh`, ...) are inlined.
- `Store.import` rejects profiles that still name external files (`ProfileFiles.missingFiles`) with a hint to open the zip.

## Storage (`Store.kt`)

SharedPreferences `tunnl`: `profiles` (JSON list), `last`, `mode`, `apps`, `allowLan`, `proto`,
`legacy`, `pw_<id>` / `kp_<id>` (AES-GCM with Android key store key `tunnl_secrets`). Profile text in
`files/profiles/<id>.ovpn`. `allowBackup=false`.

## Code layout

- Kotlin: `Engine.kt`, `TunnlVpnService.kt`, `Store.kt`, `ProfileFiles.kt`, `VpnState.kt`, `TunnlTile.kt`, `MainActivity.kt`.
- Dart: `lib/core/` (models + channel, `VpnController`, `formatRate`), `lib/screens/` (home with the
  power button, profiles and traffic row; apps = split tunneling; settings ends with
  `UiAppearanceSection`, `UiUpdateSection(storeId: 'tunnl')`, `UiDeveloperSection`; log),
  `lib/widgets/` (`PowerButton`, `askSecrets` sheet, `AppIcon`).

## Commands

- `make deps`, `make run`, `make build`, `make test` (analyze), `make clean`, `make distclean`.
- Icon: `assets/icon/*.svg` → `*-1024.png` (`rsvg-convert -w 1024 -h 1024`), then `dart run flutter_launcher_icons`.

## Conventions

- minSdk 26, arm64 only. UI only from `../theme` (read `../theme/COMPONENTS.md`).
- No analytics. Network use: the VPN itself and `UiUpdateSection`.

## Release (Ash Store)

- `store.json` (id `tunnl`, repo its-ash/tunnl), `store.mk`, `index.html` + `CNAME` (`tunnl.itsash.in`).
  See `../ash-store/store-kit/STORE.md`.
- `make deploy` = bump version → build → commit, tag `vX.Y.Z`, push → GitHub release with `tunnl.apk`
  → topics, homepage, Pages. Never create releases, tags or asset names by hand.
- Do not edit `store.mk` here. Edit `../ash-store/store-kit/store.mk`, then run `make store-sync` at the workspace root.
