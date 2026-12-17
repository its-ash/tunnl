import 'package:flutter/services.dart';

/// Split tunnel mode, stored by Kotlin as `ALL` / `ONLY` / `EXCEPT`.
enum RouteMode { all, only, except }

/// What the VPN is doing. Mirrors `VpnState.Phase` in Kotlin.
enum VpnPhase { disconnected, connecting, connected, reconnecting, paused, disconnecting, error }

/// What the user must give before the next connect. Mirrors `VpnState.Need`.
enum VpnNeed { none, credentials, challenge, keyPassword }

class VpnProfile {
  const VpnProfile({
    required this.id,
    required this.name,
    this.server = '',
    this.port = '',
    this.proto = '',
    this.autologin = true,
    this.userlocked = '',
    this.staticChallenge = '',
    this.staticEcho = false,
    this.keyPassword = false,
    this.username = '',
    this.savedPassword = false,
  });

  factory VpnProfile.fromMap(Map<Object?, Object?> m) => VpnProfile(
    id: m['id'] as String,
    name: m['name'] as String? ?? '',
    server: m['server'] as String? ?? '',
    port: m['port'] as String? ?? '',
    proto: m['proto'] as String? ?? '',
    autologin: m['autologin'] as bool? ?? true,
    userlocked: m['userlocked'] as String? ?? '',
    staticChallenge: m['staticChallenge'] as String? ?? '',
    staticEcho: m['staticEcho'] as bool? ?? false,
    keyPassword: m['keyPassword'] as bool? ?? false,
    username: m['username'] as String? ?? '',
    savedPassword: m['savedPassword'] as bool? ?? false,
  );

  final String id;
  final String name;
  final String server;
  final String port;
  final String proto;

  /// No username / password needed.
  final bool autologin;

  /// The profile fixes the username.
  final String userlocked;

  /// Text of a static challenge (an extra code asked with the password), or empty.
  final String staticChallenge;
  final bool staticEcho;

  /// The private key in the profile is encrypted.
  final bool keyPassword;
  final String username;
  final bool savedPassword;

  /// `server:port/proto`, or just what is known.
  String get address {
    if (server.isEmpty) return 'Server from profile';
    final p = proto.isEmpty ? '' : ' · ${proto.toUpperCase().replaceAll('-CLIENT', '')}';
    return '$server${port.isEmpty ? '' : ':$port'}$p';
  }

  /// Connecting needs the user to type something first. (A missing private key password is
  /// reported by the service as [VpnNeed.keyPassword].)
  bool get needsInput => !autologin && (!savedPassword || username.isEmpty || staticChallenge.isNotEmpty);
}

class VpnStatus {
  const VpnStatus({
    this.phase = VpnPhase.disconnected,
    this.profileId,
    this.profileName = '',
    this.detail = '',
    this.error = '',
    this.need = VpnNeed.none,
    this.challenge = '',
    this.challengeEcho = false,
    this.url = '',
    this.since,
    this.info = const {},
  });

  factory VpnStatus.fromMap(Map<Object?, Object?> m) {
    final since = (m['since'] as num?)?.toInt() ?? 0;
    return VpnStatus(
      phase: _byName(VpnPhase.values, m['phase'], VpnPhase.disconnected),
      profileId: m['profileId'] as String?,
      profileName: m['profileName'] as String? ?? '',
      detail: m['detail'] as String? ?? '',
      error: m['error'] as String? ?? '',
      need: _byName(VpnNeed.values, (m['need'] as String?)?.replaceAll('_', ''), VpnNeed.none),
      challenge: m['challenge'] as String? ?? '',
      challengeEcho: m['challengeEcho'] as bool? ?? false,
      url: m['url'] as String? ?? '',
      since: since > 0 ? DateTime.fromMillisecondsSinceEpoch(since) : null,
      info: (m['info'] as Map<Object?, Object?>? ?? const {}).map((k, v) => MapEntry('$k', '$v')),
    );
  }

  final VpnPhase phase;
  final String? profileId;
  final String profileName;
  final String detail;
  final String error;
  final VpnNeed need;
  final String challenge;
  final bool challengeEcho;
  final String url;
  final DateTime? since;

  /// Connection details after CONNECTED: `vpnIp4`, `vpnIp6`, `serverIp`, `serverProto`, ...
  final Map<String, String> info;

  /// A session is running or starting.
  bool get active => phase != VpnPhase.disconnected && phase != VpnPhase.error;

  bool get busy => active && phase != VpnPhase.connected;
}

class VpnStats {
  const VpnStats({this.bytesIn = 0, this.bytesOut = 0, this.rateIn = 0, this.rateOut = 0});

  factory VpnStats.fromMap(Map<Object?, Object?> m) => VpnStats(
    bytesIn: (m['bytesIn'] as num?)?.toInt() ?? 0,
    bytesOut: (m['bytesOut'] as num?)?.toInt() ?? 0,
    rateIn: (m['rateIn'] as num?)?.toInt() ?? 0,
    rateOut: (m['rateOut'] as num?)?.toInt() ?? 0,
  );

  final int bytesIn;
  final int bytesOut;

  /// Bytes per second over the last second.
  final int rateIn;
  final int rateOut;
}

class VpnSettings {
  const VpnSettings({
    this.mode = RouteMode.all,
    this.apps = const {},
    this.allowLan = false,
    this.proto = '',
    this.legacy = false,
  });

  factory VpnSettings.fromMap(Map<Object?, Object?> m) => VpnSettings(
    mode: _byName(RouteMode.values, m['mode'], RouteMode.all),
    apps: {...(m['apps'] as List<Object?>? ?? const []).whereType<String>()},
    allowLan: m['allowLan'] as bool? ?? false,
    proto: m['proto'] as String? ?? '',
    legacy: m['legacy'] as bool? ?? false,
  );

  final RouteMode mode;
  final Set<String> apps;

  /// Reach printers, NAS and other devices on the local network while connected.
  final bool allowLan;

  /// '' = as in the profile, 'udp' or 'tcp'.
  final String proto;

  /// Allow old ciphers (BF-CBC, DES) and non-AEAD data channel ciphers.
  final bool legacy;
}

class AppEntry {
  const AppEntry({required this.package, required this.label, this.system = false});

  factory AppEntry.fromMap(Map<Object?, Object?> m) => AppEntry(
    package: m['package'] as String,
    label: m['label'] as String? ?? '',
    system: m['system'] as bool? ?? false,
  );

  final String package;
  final String label;
  final bool system;
}

/// A profile picked or opened from another app (one of possibly many from a .zip).
class IncomingFile {
  const IncomingFile({this.name = '', this.content = '', this.error = ''});

  final String name;
  final String content;
  final String error;
}

T _byName<T extends Enum>(List<T> values, Object? name, T fallback) {
  final n = '$name'.toLowerCase();
  for (final v in values) {
    if (v.name.toLowerCase() == n) return v;
  }
  return fallback;
}

/// Native side: `MainActivity.kt`. Channel `com.itsash.tunnl/control` and stream `com.itsash.tunnl/state`.
class VpnPlatform {
  VpnPlatform();

  static const _control = MethodChannel('com.itsash.tunnl/control');
  static const _state = EventChannel('com.itsash.tunnl/state');

  /// Status maps (`type: state`) and counters (`type: stats`).
  Stream<Map<Object?, Object?>> events() => _state.receiveBroadcastStream().map((e) => e as Map<Object?, Object?>);

  /// Called when another app hands over a profile while tunnl is open.
  void onIncoming(VoidCallback f) {
    _control.setMethodCallHandler((call) async {
      if (call.method == 'incoming') f();
    });
  }

  Future<List<VpnProfile>> profiles() async => [
    for (final m in await _control.invokeListMethod<Map<Object?, Object?>>('profiles') ?? []) VpnProfile.fromMap(m),
  ];

  Future<String?> lastId() => _control.invokeMethod<String>('lastId');

  /// Picked files (several allowed). A `.zip` gives one entry per profile inside it.
  Future<List<IncomingFile>> pick() async => _files(await _control.invokeListMethod<Object?>('pick'));

  /// Files opened in or shared to tunnl since the last call.
  Future<List<IncomingFile>> takeIncoming() async => _files(await _control.invokeListMethod<Object?>('takeIncoming'));

  List<IncomingFile> _files(List<Object?>? l) => [
    for (final m in (l ?? const []).whereType<Map<Object?, Object?>>())
      IncomingFile(name: '${m['name'] ?? ''}', content: '${m['content'] ?? ''}', error: '${m['error'] ?? ''}'),
  ];

  Future<VpnProfile> import(String name, String content) async => VpnProfile.fromMap(
    (await _control.invokeMapMethod<Object?, Object?>('import', {'name': name, 'content': content}))!,
  );

  Future<void> rename(String id, String name) => _control.invokeMethod('rename', {'id': id, 'name': name});

  Future<void> delete(String id) => _control.invokeMethod('delete', {'id': id});

  Future<void> setCredentials(String id, String username, String? password, bool save) =>
      _control.invokeMethod('setCredentials', {'id': id, 'username': username, 'password': password, 'save': save});

  /// False when the user refused the VPN permission.
  Future<bool> connect(
    String id, {
    String? username,
    String? password,
    String? response,
    String? keyPassword,
    bool save = false,
  }) async =>
      await _control.invokeMethod<bool>('connect', {
        'id': id,
        'username': username,
        'password': password,
        'response': response,
        'keyPassword': keyPassword,
        'save': save,
      }) ??
      false;

  Future<void> disconnect() => _control.invokeMethod('disconnect');

  Future<VpnSettings> settings() async =>
      VpnSettings.fromMap((await _control.invokeMapMethod<Object?, Object?>('settings'))!);

  Future<VpnSettings> updateSettings(Map<String, Object?> changes) async =>
      VpnSettings.fromMap((await _control.invokeMapMethod<Object?, Object?>('updateSettings', changes))!);

  Future<List<AppEntry>> apps() async => [
    for (final m in await _control.invokeListMethod<Map<Object?, Object?>>('apps') ?? []) AppEntry.fromMap(m),
  ];

  Future<Uint8List?> appIcon(String package) => _control.invokeMethod<Uint8List>('appIcon', {'package': package});

  Future<List<String>> log() async => await _control.invokeListMethod<String>('log') ?? [];

  /// Stack trace of the last crash, if tunnl crashed since it was cleared.
  Future<String?> lastCrash() => _control.invokeMethod<String>('lastCrash');

  Future<void> clearCrash() => _control.invokeMethod('clearCrash');

  Future<String> version() async => await _control.invokeMethod<String>('version') ?? '';

  Future<void> vpnSettings() => _control.invokeMethod('vpnSettings');

  Future<void> openUrl(String url) => _control.invokeMethod('openUrl', {'url': url});
}
