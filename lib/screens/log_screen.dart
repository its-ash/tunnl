import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:theme/theme.dart';

import '../core/vpn_controller.dart';

/// The engine log of the current or last session (kept in memory only).
class LogScreen extends StatefulWidget {
  const LogScreen({super.key, required this.vpn});

  final VpnController vpn;

  @override
  State<LogScreen> createState() => _LogScreenState();
}

class _LogScreenState extends State<LogScreen> {
  List<String> _lines = const [];
  String? _crash;
  Timer? _timer;
  final _scroll = ScrollController();

  @override
  void initState() {
    super.initState();
    _load();
    widget.vpn.platform.lastCrash().then((c) {
      if (mounted) setState(() => _crash = c);
    });
    _timer = Timer.periodic(const Duration(seconds: 2), (_) => _load());
  }

  @override
  void dispose() {
    _timer?.cancel();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final l = await widget.vpn.platform.log();
    if (!mounted || l.length == _lines.length && (l.isEmpty || l.last == _lines.last)) return;
    final atEnd = !_scroll.hasClients || _scroll.position.extentAfter < 40;
    setState(() => _lines = l);
    if (atEnd) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_scroll.hasClients) _scroll.jumpTo(_scroll.position.maxScrollExtent);
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final mono = UiTypography.mono(fontSize: 12, color: context.colors.textMuted);
    return UiScaffold(
      appBar: UiAppBar(
        title: 'Connection log',
        actions: [
          UiIconButton(
            Icons.copy_rounded,
            tooltip: 'Copy log',
            onPressed: _lines.isEmpty && _crash == null
                ? null
                : () {
                    Clipboard.setData(ClipboardData(text: [?_crash, ..._lines].join('\n')));
                    UiToast.show(context, 'Log copied.');
                  },
          ),
        ],
      ),
      padding: EdgeInsets.zero,
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (_crash != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(UiSpace.lg, UiSpace.lg, UiSpace.lg, 0),
              child: UiAlert(
                _crash!.split('\n').take(6).join('\n'),
                title: 'tunnl crashed last time',
                status: UiStatus.danger,
                onClose: () {
                  widget.vpn.platform.clearCrash();
                  setState(() => _crash = null);
                },
              ),
            ),
          Expanded(child: _body(mono)),
        ],
      ),
    );
  }

  Widget _body(TextStyle mono) {
    return _lines.isEmpty
        ? const UiEmptyState(
            title: 'No log yet',
            message: 'Connect to see what happens. The log stays in memory only.',
            icon: Icons.receipt_long_rounded,
          )
        : SelectionArea(
            child: ListView.builder(
              controller: _scroll,
              padding: const EdgeInsets.all(UiSpace.lg),
              itemCount: _lines.length,
              itemBuilder: (context, i) => Padding(
                padding: const EdgeInsets.only(bottom: UiSpace.xxs),
                child: Text(_lines[i], style: mono),
              ),
            ),
          );
  }
}
