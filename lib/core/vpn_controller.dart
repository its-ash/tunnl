import 'dart:async';

import 'package:flutter/foundation.dart';

import 'vpn.dart';

/// App state: profiles, the selected profile, VPN status, live counters and settings.
class VpnController extends ChangeNotifier {
  VpnController(this.platform);

  final VpnPlatform platform;

  List<VpnProfile> profiles = const [];
  VpnStatus status = const VpnStatus();
  VpnStats stats = const VpnStats();
  VpnSettings settings = const VpnSettings();
  String? selectedId;
  bool loaded = false;

  StreamSubscription<Map<Object?, Object?>>? _sub;
  final _incoming = StreamController<List<IncomingFile>>.broadcast();

  /// Files opened in or shared to tunnl.
  Stream<List<IncomingFile>> get incoming => _incoming.stream;

  VpnProfile? get selected {
    for (final p in profiles) {
      if (p.id == selectedId) return p;
    }
    return profiles.isEmpty ? null : profiles.first;
  }

  Future<void> start() async {
    _sub = platform.events().listen(_onEvent);
    platform.onIncoming(_checkIncoming);
    await Future.wait([reload(), _loadSettings()]);
    selectedId = await platform.lastId() ?? selected?.id;
    loaded = true;
    notifyListeners();
    _checkIncoming();
  }

  void _onEvent(Map<Object?, Object?> e) {
    if (e['type'] == 'stats') {
      stats = VpnStats.fromMap(e);
    } else {
      final prev = status;
      status = VpnStatus.fromMap(e);
      if (!status.active && prev.active) stats = const VpnStats();
      if (status.profileId != null && status.active) selectedId = status.profileId;
    }
    notifyListeners();
  }

  Future<void> _checkIncoming() async {
    final f = await platform.takeIncoming();
    if (f.isNotEmpty) _incoming.add(f);
  }

  Future<void> reload() async {
    profiles = await platform.profiles();
    notifyListeners();
  }

  Future<void> _loadSettings() async => settings = await platform.settings();

  void select(String id) {
    selectedId = id;
    notifyListeners();
  }

  /// Imports a profile and selects it. Throws [PlatformException] with the reason when invalid.
  Future<VpnProfile> import(IncomingFile f) async {
    final p = await platform.import(f.name, f.content);
    await reload();
    select(p.id);
    return p;
  }

  Future<void> rename(String id, String name) async {
    await platform.rename(id, name);
    await reload();
  }

  Future<void> delete(String id) async {
    await platform.delete(id);
    await reload();
    if (selectedId == id) selectedId = profiles.isEmpty ? null : profiles.first.id;
    notifyListeners();
  }

  Future<void> forgetPassword(String id) async {
    final p = profiles.firstWhere((p) => p.id == id);
    await platform.setCredentials(id, p.username, null, false);
    await reload();
  }

  Future<bool> connect(
    VpnProfile p, {
    String? username,
    String? password,
    String? response,
    String? keyPassword,
    bool save = false,
  }) {
    select(p.id);
    return platform.connect(p.id,
        username: username, password: password, response: response, keyPassword: keyPassword, save: save);
  }

  Future<void> disconnect() => platform.disconnect();

  Future<void> updateSettings(Map<String, Object?> changes) async {
    settings = await platform.updateSettings(changes);
    notifyListeners();
  }

  @override
  void dispose() {
    _sub?.cancel();
    _incoming.close();
    super.dispose();
  }
}
