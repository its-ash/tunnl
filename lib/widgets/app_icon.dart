import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:theme/theme.dart';

import '../core/vpn.dart';

/// An installed app's icon, loaded once and kept in memory.
class AppIcon extends StatelessWidget {
  const AppIcon(this.package, {super.key, required this.platform, this.size = 36});

  final String package;
  final VpnPlatform platform;
  final double size;

  static final Map<String, Future<Uint8List?>> _cache = {};

  @override
  Widget build(BuildContext context) {
    final future = _cache.putIfAbsent(package, () => platform.appIcon(package).catchError((Object _) => null));
    return FutureBuilder<Uint8List?>(
      future: future,
      builder: (context, snap) {
        final bytes = snap.data;
        if (bytes == null) return UiIconBox(Icons.apps_rounded, status: UiStatus.neutral, size: size);
        return ClipRRect(
          borderRadius: BorderRadius.circular(size * 0.22),
          child: Image.memory(bytes, width: size, height: size, gaplessPlayback: true, cacheWidth: 96),
        );
      },
    );
  }
}
