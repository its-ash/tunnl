import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:theme/theme.dart';

import '../core/format.dart';
import '../core/vpn.dart';
import '../core/vpn_controller.dart';
import '../widgets/power_button.dart';
import '../widgets/secrets_sheet.dart';
import 'apps_screen.dart';
import 'log_screen.dart';
import 'settings_screen.dart';

/// Connect button and status, the profile list, and the split tunneling row.
class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key, required this.vpn});

  final VpnController vpn;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  VpnController get vpn => widget.vpn;
  StreamSubscription<List<IncomingFile>>? _incoming;
  VpnStatus _last = const VpnStatus();
  String _openedUrl = '';
  bool _asking = false;

  @override
  void initState() {
    super.initState();
    vpn.addListener(_onChange);
    _incoming = vpn.incoming.listen(_import);
  }

  @override
  void dispose() {
    vpn.removeListener(_onChange);
    _incoming?.cancel();
    super.dispose();
  }

  /// React to status changes: ask for what the server needs, open sign-in pages.
  void _onChange() {
    final s = vpn.status;
    final prev = _last;
    _last = s;
    if (!mounted) return;
    if (s.url.isNotEmpty && s.url != _openedUrl) {
      _openedUrl = s.url;
      UiUrl.open(s.url);
    }
    final changed = s.phase != prev.phase || s.need != prev.need || s.error != prev.error;
    if (!changed || s.phase != VpnPhase.error) return;
    final p = _profile(s.profileId);
    if (s.need != VpnNeed.none && p != null) {
      _ask(p, s.need, error: s.error, challenge: s.challenge, echo: s.challengeEcho);
    } else if (s.error.isNotEmpty) {
      UiToast.show(context, s.error, title: 'Could not connect', status: UiStatus.danger, duration: const Duration(seconds: 6));
    }
  }

  VpnProfile? _profile(String? id) {
    for (final p in vpn.profiles) {
      if (p.id == id) return p;
    }
    return null;
  }

  Future<void> _toggle() async {
    final s = vpn.status;
    if (s.active) {
      await vpn.disconnect();
      return;
    }
    final p = vpn.selected;
    if (p == null) return _pick();
    if (p.needsInput) return _ask(p, VpnNeed.credentials);
    await _connect(p);
  }

  Future<void> _connect(VpnProfile p, [Secrets? s]) async {
    final ok = await vpn.connect(p,
        username: s?.username,
        password: s?.password,
        response: s?.response,
        keyPassword: s?.keyPassword,
        save: s?.save ?? false);
    if (!ok && mounted) {
      UiToast.show(context, 'tunnl needs the VPN permission to connect.', status: UiStatus.warning);
    }
    if (s?.username != null) await vpn.reload();
  }

  Future<void> _ask(VpnProfile p, VpnNeed need, {String error = '', String challenge = '', bool echo = false}) async {
    if (_asking) return;
    _asking = true;
    final s = await askSecrets(context, p, need: need, error: error, challenge: challenge, challengeEcho: echo);
    _asking = false;
    if (s != null) await _connect(p, s);
  }

  Future<void> _pick() async {
    try {
      final f = await vpn.platform.pick();
      if (f.isNotEmpty) await _import(f);
    } on PlatformException catch (e) {
      if (mounted) UiToast.show(context, e.message ?? 'Could not read the file.', status: UiStatus.danger);
    }
  }

  /// Imports every profile; one toast for success, one dialog listing the failures.
  Future<void> _import(List<IncomingFile> files) async {
    final added = <String>[];
    final failed = <String>[];
    for (final f in files) {
      final label = f.name.isEmpty ? 'File' : f.name;
      if (f.error.isNotEmpty) {
        failed.add('$label: ${f.error}');
        continue;
      }
      try {
        added.add((await vpn.import(f)).name);
      } on PlatformException catch (e) {
        failed.add('$label: ${e.message ?? 'This file could not be read.'}');
      }
    }
    if (!mounted) return;
    if (added.isNotEmpty) {
      UiToast.show(context, added.length == 1 ? '${added.first} is ready.' : '${added.length} profiles are ready.',
          title: added.length == 1 ? 'Profile added' : 'Profiles added', status: UiStatus.success);
    }
    if (failed.isNotEmpty) {
      await UiDialog.alert(context,
          title: failed.length == 1 ? 'Not a usable profile' : '${failed.length} files could not be added',
          message: failed.take(5).join('\n\n') + (failed.length > 5 ? '\n\n…and ${failed.length - 5} more.' : ''),
          status: UiStatus.danger);
    }
  }

  Future<void> _menu(VpnProfile p, String action) async {
    switch (action) {
      case 'rename':
        final name = await UiDialog.prompt(context, title: 'Rename profile', initialValue: p.name, label: 'Name');
        if (name != null && name.trim().isNotEmpty) await vpn.rename(p.id, name);
      case 'forget':
        await vpn.forgetPassword(p.id);
        if (mounted) UiToast.show(context, 'Password removed.');
      case 'delete':
        final ok = await UiDialog.confirm(context,
            title: 'Delete ${p.name}?',
            message: 'The profile and its saved password are removed from this phone.',
            confirmLabel: 'Delete',
            destructive: true);
        if (ok) await vpn.delete(p.id);
    }
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: vpn,
      builder: (context, _) => UiScaffold(
        appBar: UiAppBar(
          title: 'tunnl',
          actions: [
            UiIconButton(
              Icons.receipt_long_rounded,
              tooltip: 'Connection log',
              onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => LogScreen(vpn: vpn))),
            ),
            UiIconButton(
              Icons.settings_rounded,
              tooltip: 'Settings',
              onPressed: () =>
                  Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => SettingsScreen(vpn: vpn))),
            ),
          ],
        ),
        scrollable: true,
        maxWidth: 640,
        body: !vpn.loaded
            ? const SizedBox.shrink()
            : vpn.profiles.isEmpty
                ? _empty()
                : UiColumn(
                    gap: UiSpace.xl,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      _StatusPanel(vpn: vpn, onToggle: _toggle),
                      _profiles(),
                      _routing(),
                    ],
                  ),
      ),
    );
  }

  Widget _empty() => Padding(
        padding: const EdgeInsets.only(top: UiSpace.xxxl),
        child: UiEmptyState(
          icon: Icons.vpn_key_rounded,
          title: 'Add your VPN',
          message: 'Import an OpenVPN profile (.ovpn, .conf, or a .zip from your provider). '
              'You can also open these files with tunnl from Files, mail, chat or your browser.',
          action: UiButton('Import profile', icon: Icons.file_open_rounded, onPressed: _pick),
        ),
      );

  Widget _profiles() {
    final active = vpn.status.active ? vpn.status.profileId : null;
    return UiListGroup(
      header: 'Profiles',
      children: [
        for (final p in vpn.profiles)
          UiListTile(
            p.name,
            subtitle: p.address,
            selected: p.id == vpn.selected?.id && active == null,
            leading: UiIconBox(
              p.id == active ? Icons.lock_rounded : Icons.vpn_lock_rounded,
              status: p.id == active ? UiStatus.success : (p.id == vpn.selected?.id ? UiStatus.accent : UiStatus.neutral),
            ),
            trailing: UiMenuButton<String>(
              items: [
                const UiMenuItem('rename', 'Rename', icon: Icons.edit_rounded),
                if (p.savedPassword) const UiMenuItem('forget', 'Forget password', icon: Icons.key_off_rounded),
                const UiMenuItem('delete', 'Delete', icon: Icons.delete_outline_rounded, destructive: true),
              ],
              onSelected: (a) => _menu(p, a),
            ),
            onTap: vpn.status.active ? null : () => vpn.select(p.id),
          ),
        UiListTile(
          'Import profile',
          icon: Icons.add_rounded,
          onTap: _pick,
        ),
      ],
    );
  }

  Widget _routing() {
    final s = vpn.settings;
    final n = s.apps.length;
    final value = switch (s.mode) {
      RouteMode.all => 'All apps',
      RouteMode.only => n == 1 ? '1 app' : '$n apps',
      RouteMode.except => n == 0 ? 'All apps' : 'All but $n',
    };
    return UiListGroup(
      header: 'Traffic',
      footer: vpn.status.active ? 'Changes apply the next time you connect.' : null,
      children: [
        UiListTile(
          'Apps that use the VPN',
          subtitle: switch (s.mode) {
            RouteMode.all => 'Every app goes through the VPN.',
            RouteMode.only => 'Only the apps you pick go through the VPN.',
            RouteMode.except => 'Every app except the ones you pick.',
          },
          icon: Icons.alt_route_rounded,
          value: value,
          chevron: true,
          onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => AppsScreen(vpn: vpn))),
        ),
      ],
    );
  }
}

/// Power button, status line, timer, speeds and addresses.
class _StatusPanel extends StatelessWidget {
  const _StatusPanel({required this.vpn, required this.onToggle});

  final VpnController vpn;
  final VoidCallback onToggle;

  @override
  Widget build(BuildContext context) {
    final s = vpn.status;
    final st = vpn.stats;
    final on = s.phase == VpnPhase.connected;
    final c = context.colors;
    final (label, status) = switch (s.phase) {
      VpnPhase.connected => ('Connected', UiStatus.success),
      VpnPhase.connecting => ('Connecting', UiStatus.accent),
      VpnPhase.reconnecting => ('Reconnecting', UiStatus.warning),
      VpnPhase.paused => ('Waiting for network', UiStatus.warning),
      VpnPhase.disconnecting => ('Disconnecting', UiStatus.neutral),
      VpnPhase.error => ('Not connected', UiStatus.danger),
      VpnPhase.disconnected => ('Not connected', UiStatus.neutral),
    };
    final name = s.active ? s.profileName : (vpn.selected?.name ?? '');
    final ip = [s.info['vpnIp4'], s.info['vpnIp6']].where((e) => e != null && e.isNotEmpty).join(' · ');
    return UiCard(
      padding: const EdgeInsets.fromLTRB(UiSpace.lg, UiSpace.xl, UiSpace.lg, UiSpace.lg),
      child: UiColumn(
        gap: UiSpace.md,
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          PowerButton(phase: s.phase, onPressed: s.phase == VpnPhase.disconnecting ? null : onToggle),
          const UiGap(UiSpace.xs),
          UiStatusPill(label, status: status, pulse: s.busy, size: UiSize.md),
          Text(name, style: context.text.titleLarge, textAlign: TextAlign.center, maxLines: 2, overflow: TextOverflow.ellipsis),
          if (on && s.since != null)
            Text(UiFormat.duration(DateTime.now().difference(s.since!)),
                style: UiTypography.mono(fontSize: 28, fontWeight: FontWeight.w500, color: c.text))
          else if (s.busy && s.detail.isNotEmpty)
            Text(s.detail, style: context.text.bodyMedium?.copyWith(color: c.textMuted))
          else if (!s.active)
            Text(vpn.selected?.address ?? '', style: context.text.bodyMedium?.copyWith(color: c.textMuted)),
          if (on) ...[
            const UiGap(UiSpace.xs),
            Row(
              children: [
                Expanded(child: _Speed(icon: Icons.south_rounded, label: 'Download', rate: st.rateIn, total: st.bytesIn)),
                const UiGap(UiSpace.md),
                Expanded(child: _Speed(icon: Icons.north_rounded, label: 'Upload', rate: st.rateOut, total: st.bytesOut)),
              ],
            ),
            if (ip.isNotEmpty || (s.info['serverIp'] ?? '').isNotEmpty)
              UiKeyValueList([
                if (ip.isNotEmpty) UiKeyValue('VPN address', ip, copyable: true),
                if ((s.info['serverIp'] ?? '').isNotEmpty)
                  UiKeyValue('Server', '${s.info['serverIp']} · ${(s.info['serverProto'] ?? '').toUpperCase()}'),
              ]),
          ],
        ],
      ),
    );
  }
}

class _Speed extends StatelessWidget {
  const _Speed({required this.icon, required this.label, required this.rate, required this.total});

  final IconData icon;
  final String label;
  final int rate;
  final int total;

  @override
  Widget build(BuildContext context) {
    final c = context.colors;
    return Container(
      padding: const EdgeInsets.all(UiSpace.md),
      decoration: BoxDecoration(color: c.surfaceMuted, borderRadius: UiRadius.all(UiRadius.md)),
      child: UiColumn(
        gap: UiSpace.xxs,
        children: [
          UiRow(gap: UiSpace.xs, children: [
            Icon(icon, size: 16, color: c.textMuted),
            Text(label, style: context.text.labelMedium?.copyWith(color: c.textMuted)),
          ]),
          Text(formatRate(rate), style: context.text.titleMedium, maxLines: 1),
          Text(UiFormat.bytes(total), style: context.text.bodySmall),
        ],
      ),
    );
  }
}
