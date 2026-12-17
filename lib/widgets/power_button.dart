import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:theme/theme.dart';

import '../core/vpn.dart';

/// The big round connect button. Off: muted. Busy: spinning accent ring. On: solid success.
class PowerButton extends StatelessWidget {
  const PowerButton({super.key, required this.phase, required this.onPressed, this.size = 168});

  final VpnPhase phase;
  final VoidCallback? onPressed;
  final double size;

  @override
  Widget build(BuildContext context) {
    final c = context.colors;
    final on = phase == VpnPhase.connected;
    final busy = phase != VpnPhase.connected && phase != VpnPhase.disconnected && phase != VpnPhase.error;
    final tone = c.tone(on ? UiStatus.success : UiStatus.accent);
    final fill = on ? tone.color : (busy ? tone.soft : c.surfaceMuted);
    final ink = on ? tone.onColor : (busy ? tone.onSoft : c.textMuted);
    final label = switch (phase) {
      VpnPhase.connected => 'Disconnect',
      VpnPhase.disconnected || VpnPhase.error => 'Connect',
      _ => 'Cancel',
    };
    return Semantics(
      button: true,
      label: label,
      child: SizedBox.square(
        dimension: size,
        child: Stack(
          alignment: Alignment.center,
          children: [
            AnimatedContainer(
              duration: context.motion(UiMotion.normal),
              curve: UiMotion.standard,
              width: size,
              height: size,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: on ? tone.soft : Colors.transparent,
              ),
            ),
            if (busy)
              SizedBox.square(
                dimension: size - 8,
                child: CircularProgressIndicator(strokeWidth: 3, color: tone.color, strokeCap: StrokeCap.round),
              ),
            Material(
              color: Colors.transparent,
              child: InkWell(
                customBorder: const CircleBorder(),
                onTap: onPressed == null
                    ? null
                    : () {
                        HapticFeedback.mediumImpact();
                        onPressed!();
                      },
                child: AnimatedContainer(
                  duration: context.motion(UiMotion.normal),
                  curve: UiMotion.standard,
                  width: size - 28,
                  height: size - 28,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: fill,
                    boxShadow: on ? context.shadowMd : null,
                  ),
                  child: Icon(Icons.power_settings_new_rounded, size: size * 0.32, color: ink),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
