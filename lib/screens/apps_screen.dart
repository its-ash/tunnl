import 'package:flutter/material.dart';
import 'package:theme/theme.dart';

import '../core/vpn.dart';
import '../core/vpn_controller.dart';
import '../widgets/app_icon.dart';

/// Split tunneling: all apps, only the picked apps, or all apps except the picked ones.
class AppsScreen extends StatefulWidget {
  const AppsScreen({super.key, required this.vpn});

  final VpnController vpn;

  @override
  State<AppsScreen> createState() => _AppsScreenState();
}

class _AppsScreenState extends State<AppsScreen> {
  VpnController get vpn => widget.vpn;
  late RouteMode _mode = vpn.settings.mode;
  late final Set<String> _picked = {...vpn.settings.apps};
  List<AppEntry>? _apps;
  String _query = '';

  @override
  void initState() {
    super.initState();
    vpn.platform.apps().then((a) {
      if (!mounted) return;
      // Picked apps first, so they are easy to review.
      a.sort((x, y) {
        final px = _picked.contains(x.package), py = _picked.contains(y.package);
        return px == py ? x.label.toLowerCase().compareTo(y.label.toLowerCase()) : (px ? -1 : 1);
      });
      setState(() => _apps = a);
    });
  }

  void _save() => vpn.updateSettings({'mode': _mode.name, 'apps': _picked.toList()});

  void _toggle(String pkg) {
    setState(() => _picked.contains(pkg) ? _picked.remove(pkg) : _picked.add(pkg));
    _save();
  }

  @override
  Widget build(BuildContext context) {
    final q = _query.trim().toLowerCase();
    final apps = (_apps ?? const <AppEntry>[])
        .where((a) => q.isEmpty || a.label.toLowerCase().contains(q) || a.package.contains(q))
        .toList();
    final picking = _mode != RouteMode.all;
    return UiScaffold.slivers(
      appBar: const UiAppBar(title: 'Apps that use the VPN'),
      gap: UiSpace.lg,
      slivers: [
        SliverToBoxAdapter(
          child: UiColumn(
            gap: UiSpace.md,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              UiSegmentedControl<RouteMode>(
                const [
                  UiSegment(RouteMode.all, label: 'All apps'),
                  UiSegment(RouteMode.only, label: 'Only these'),
                  UiSegment(RouteMode.except, label: 'All except'),
                ],
                value: _mode,
                expand: true,
                onChanged: (m) {
                  setState(() => _mode = m);
                  _save();
                },
              ),
              Text(
                switch (_mode) {
                  RouteMode.all => 'Every app on this phone sends its traffic through the VPN.',
                  RouteMode.only => 'Only the apps you tick go through the VPN. All other apps use your normal connection.',
                  RouteMode.except => 'Every app goes through the VPN except the ones you tick, such as banking or local apps.',
                },
                style: context.text.bodyMedium?.copyWith(color: context.colors.textMuted),
              ),
              if (_mode == RouteMode.only && _picked.isEmpty)
                const UiAlert('Tick at least one app, or tunnl cannot connect in this mode.', status: UiStatus.warning),
              if (picking) UiSearchField(hint: 'Search apps', onChanged: (v) => setState(() => _query = v)),
            ],
          ),
        ),
        if (picking)
          if (_apps == null)
            const SliverToBoxAdapter(child: UiSkeletonList(count: 8))
          else if (apps.isEmpty)
            const SliverToBoxAdapter(
              child: UiEmptyState(title: 'No apps found', message: 'Try another name.', icon: Icons.search_off_rounded),
            )
          else
            UiSliverListGroup(
              header: '${_picked.length} picked',
              itemCount: apps.length,
              itemBuilder: (context, i) {
                final a = apps[i];
                final on = _picked.contains(a.package);
                return UiListTile(
                  a.label,
                  subtitle: a.package,
                  maxSubtitleLines: 1,
                  leading: AppIcon(a.package, platform: vpn.platform),
                  trailing: UiCheckbox(on, onChanged: (_) => _toggle(a.package)),
                  onTap: () => _toggle(a.package),
                );
              },
            ),
      ],
    );
  }
}
