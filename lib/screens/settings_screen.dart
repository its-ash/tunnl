import 'package:flutter/material.dart';
import 'package:theme/theme.dart';

import '../core/vpn_controller.dart';

/// Connection options and Android VPN settings, then Appearance, Updates and Developer.
class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key, required this.vpn});

  final VpnController vpn;

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  VpnController get vpn => widget.vpn;
  String _engine = '';

  @override
  void initState() {
    super.initState();
    vpn.platform.version().then((v) {
      if (mounted) setState(() => _engine = v.split('\n').first);
    });
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: vpn,
      builder: (context, _) {
        final s = vpn.settings;
        return UiScaffold(
          appBar: const UiAppBar(title: 'Settings'),
          scrollable: true,
          maxWidth: 640,
          body: UiColumn(
            gap: UiSpace.xl,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              UiSection(
                title: 'Connection',
                subtitle: vpn.status.active ? 'Changes apply the next time you connect.' : null,
                child: UiColumn(
                  gap: UiSpace.md,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    UiFieldLabel(
                      label: 'Protocol',
                      helper: 'UDP is fastest. Use TCP on networks that block UDP.',
                      child: UiSegmentedControl<String>(
                        const [
                          UiSegment('', label: 'Profile'),
                          UiSegment('udp', label: 'UDP'),
                          UiSegment('tcp', label: 'TCP'),
                        ],
                        value: s.proto,
                        expand: true,
                        onChanged: (v) => vpn.updateSettings({'proto': v}),
                      ),
                    ),
                    UiListGroup(
                      children: [
                        UiSwitchTile(
                          'Allow local network',
                          subtitle: 'Reach printers, TVs and other devices on your Wi-Fi while connected.',
                          icon: Icons.lan_rounded,
                          value: s.allowLan,
                          onChanged: (v) => vpn.updateSettings({'allowLan': v}),
                        ),
                        UiSwitchTile(
                          'Allow old ciphers',
                          subtitle: 'Only for old servers that use BF-CBC, DES or other non-AEAD ciphers. Less secure.',
                          icon: Icons.history_rounded,
                          status: UiStatus.warning,
                          value: s.legacy,
                          onChanged: (v) => vpn.updateSettings({'legacy': v}),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              UiListGroup(
                header: 'Always on',
                footer: 'In Android\'s VPN settings, tap the gear next to tunnl. "Always-on VPN" connects your last '
                    'profile at start-up. "Block connections without VPN" stops all traffic while tunnl is not connected.',
                children: [
                  UiListTile(
                    'Always-on VPN and kill switch',
                    icon: Icons.shield_rounded,
                    iconStatus: UiStatus.success,
                    chevron: true,
                    onTap: vpn.platform.vpnSettings,
                  ),
                  const UiListTile(
                    'Quick Settings tile',
                    subtitle: 'Edit your Quick Settings and add the tunnl tile to connect with one tap.',
                    maxSubtitleLines: 3,
                    icon: Icons.toggle_on_rounded,
                  ),
                ],
              ),
              UiListGroup(
                header: 'Engine',
                children: [
                  UiKeyValue('OpenVPN core', _engine.isEmpty ? '…' : _engine, maxLines: 3),
                ],
              ),
              const UiAppearanceSection(),
              const UiUpdateSection(storeId: 'tunnl'),
              const UiDeveloperSection(),
            ],
          ),
        );
      },
    );
  }
}
