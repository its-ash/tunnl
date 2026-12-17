import 'package:flutter/material.dart';
import 'package:theme/theme.dart';

import '../core/vpn.dart';

/// What the user typed in [askSecrets].
class Secrets {
  const Secrets({this.username, this.password, this.response, this.keyPassword, this.save = false});

  final String? username;
  final String? password;
  final String? response;
  final String? keyPassword;
  final bool save;
}

/// Asks for what [need] requires before connecting [p]. Null when cancelled.
Future<Secrets?> askSecrets(
  BuildContext context,
  VpnProfile p, {
  required VpnNeed need,
  String error = '',
  String challenge = '',
  bool challengeEcho = false,
}) {
  final title = switch (need) {
    VpnNeed.keyPassword => 'Private key password',
    VpnNeed.challenge => 'Verification',
    _ => 'Sign in',
  };
  return UiSheet.show<Secrets>(
    context,
    title: title,
    subtitle: p.name,
    child: _SecretsForm(profile: p, need: need, error: error, challenge: challenge, challengeEcho: challengeEcho),
  );
}

class _SecretsForm extends StatefulWidget {
  const _SecretsForm({
    required this.profile,
    required this.need,
    required this.error,
    required this.challenge,
    required this.challengeEcho,
  });

  final VpnProfile profile;
  final VpnNeed need;
  final String error;
  final String challenge;
  final bool challengeEcho;

  @override
  State<_SecretsForm> createState() => _SecretsFormState();
}

class _SecretsFormState extends State<_SecretsForm> {
  final _form = GlobalKey<FormState>();
  late final _user = TextEditingController(
    text: widget.profile.userlocked.isNotEmpty ? widget.profile.userlocked : widget.profile.username,
  );
  final _pass = TextEditingController();
  final _response = TextEditingController();
  bool _save = true;

  VpnProfile get p => widget.profile;

  @override
  void dispose() {
    _user.dispose();
    _pass.dispose();
    _response.dispose();
    super.dispose();
  }

  void _submit() {
    if (!(_form.currentState?.validate() ?? false)) return;
    final r = switch (widget.need) {
      VpnNeed.keyPassword => Secrets(keyPassword: _pass.text, save: _save),
      VpnNeed.challenge => Secrets(response: _response.text),
      _ => Secrets(
          username: _user.text.trim(),
          password: _pass.text,
          response: p.staticChallenge.isEmpty ? null : _response.text,
          save: _save,
        ),
    };
    Navigator.of(context).pop(r);
  }

  String? _required(String? v) => (v == null || v.isEmpty) ? 'Required' : null;

  @override
  Widget build(BuildContext context) {
    final need = widget.need;
    return Form(
      key: _form,
      child: UiColumn(
        gap: UiSpace.lg,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (widget.error.isNotEmpty) UiAlert(widget.error, status: UiStatus.danger),
          if (need == VpnNeed.challenge) ...[
            Text(widget.challenge.isEmpty ? 'Your server asks for a code.' : widget.challenge, style: context.text.bodyLarge),
            UiTextField(
              label: 'Response',
              controller: _response,
              obscure: !widget.challengeEcho,
              autofocus: true,
              validator: _required,
              textInputAction: TextInputAction.done,
              onSubmitted: (_) => _submit(),
            ),
          ] else if (need == VpnNeed.keyPassword) ...[
            const Text('The private key inside this profile is protected with a password.'),
            UiPasswordField(
              label: 'Key password',
              controller: _pass,
              autofocus: true,
              validator: _required,
              onSubmitted: (_) => _submit(),
            ),
          ] else ...[
            UiTextField(
              label: 'Username',
              controller: _user,
              readOnly: p.userlocked.isNotEmpty,
              autofocus: _user.text.isEmpty,
              autofillHints: const [AutofillHints.username],
              textInputAction: TextInputAction.next,
              validator: _required,
            ),
            UiPasswordField(
              controller: _pass,
              autofocus: _user.text.isNotEmpty,
              validator: _required,
              textInputAction: p.staticChallenge.isEmpty ? TextInputAction.done : TextInputAction.next,
              onSubmitted: (_) => p.staticChallenge.isEmpty ? _submit() : null,
            ),
            if (p.staticChallenge.isNotEmpty)
              UiTextField(
                label: p.staticChallenge,
                controller: _response,
                obscure: !p.staticEcho,
                validator: _required,
                textInputAction: TextInputAction.done,
                onSubmitted: (_) => _submit(),
              ),
          ],
          if (need != VpnNeed.challenge && p.staticChallenge.isEmpty)
            UiCheckbox(
              _save,
              label: need == VpnNeed.keyPassword ? 'Remember key password' : 'Remember password',
              description: 'Stored encrypted with a key from Android\'s key store.',
              onChanged: (v) => setState(() => _save = v ?? false),
            ),
          UiButton('Connect', icon: Icons.power_settings_new_rounded, expand: true, onPressed: _submit),
        ],
      ),
    );
  }
}
