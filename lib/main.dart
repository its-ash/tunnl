import 'package:flutter/material.dart';
import 'package:theme/theme.dart';

import 'core/vpn.dart';
import 'core/vpn_controller.dart';
import 'screens/home_screen.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  final vpn = VpnController(VpnPlatform())..start();
  runApp(TunnlApp(vpn: vpn));
}

class TunnlApp extends StatelessWidget {
  const TunnlApp({super.key, required this.vpn});

  final VpnController vpn;

  @override
  Widget build(BuildContext context) {
    return UiApp(
      title: 'tunnl',
      home: HomeScreen(vpn: vpn),
    );
  }
}
