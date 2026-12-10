import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

const outputSaveChannel = MethodChannel('com.example.lrecconverter/export');

Future<void> showSaveOutputs(
  BuildContext context, {
  required List<AttemptSnapshot> attempts,
  String? suggestedName,
}) async {
  final outputs = [
    for (final attempt in attempts)
      if (attempt.state == AttemptState.succeeded && attempt.result != null)
        attempt.result!,
  ];
  if (outputs.isEmpty) return;
  final base = suggestedName?.replaceFirst(
    RegExp(r'\.lrec$', caseSensitive: false),
    '',
  );
  await showDialog<void>(
    context: context,
    builder: (_) => _SaveOutputsDialog(
      outputs: outputs,
      initialName: base == null || base.trim().isEmpty ? 'LREC' : base,
    ),
  );
}

class _SaveOutputsDialog extends StatefulWidget {
  const _SaveOutputsDialog({required this.outputs, required this.initialName});

  final List<AttemptResult> outputs;
  final String initialName;

  @override
  State<_SaveOutputsDialog> createState() => _SaveOutputsDialogState();
}

class _SaveOutputsDialogState extends State<_SaveOutputsDialog> {
  late final _name = TextEditingController(text: widget.initialName);
  int _saved = 0;
  bool _busy = false;
  bool _folderUnavailable = false;
  String? _message;
  String? _folder;

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    final ar = ConversionL10n.of(context).isArabic;
    final name = _name.text.trim();
    if (_busy) return;
    if (name.isEmpty) {
      setState(() => _message = ar ? 'أدخل اسم الملف.' : 'Enter a file name.');
      return;
    }
    setState(() {
      _busy = true;
      _message = null;
    });
    try {
      final reply = await outputSaveChannel.invokeMapMethod<String, Object?>(
        'saveOutputs',
        {
          'outputRefs': [for (final output in widget.outputs) output.outputRef],
          'baseName': name,
        },
      );
      if (!mounted) return;
      final saved = reply?['savedCount'] as int? ?? 0;
      final failed = reply?['failedCount'] as int? ?? widget.outputs.length;
      setState(() {
        _saved = saved;
        _folder = reply?['folderLabel'] as String?;
        if (failed > 0) {
          _message = ar
              ? 'تعذّر حفظ $failed من الملفات. يمكنك إعادة المحاولة.'
              : 'Could not save $failed file(s). You can retry.';
        }
      });
    } on MissingPluginException {
      if (mounted) {
        setState(
          () => _message = ar ? 'الحفظ غير متاح.' : 'Saving is unavailable.',
        );
      }
    } on PlatformException catch (error) {
      if (mounted && error.code != 'USER_CANCELLED') {
        setState(() => _message = ar ? 'تعذّر الحفظ.' : 'Could not save.');
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _open({required bool folder}) async {
    final ar = ConversionL10n.of(context).isArabic;
    setState(() => _busy = true);
    var opened = false;
    try {
      opened =
          await outputSaveChannel.invokeMethod<bool>(
            folder ? 'openSavedFolder' : 'openSavedOutput',
            folder
                ? null
                : {
                    'outputRefs': [
                      for (final output in widget.outputs) output.outputRef,
                    ],
                  },
          ) ??
          false;
    } on PlatformException {
      // Some Android file managers do not support viewing a folder URI.
    } on MissingPluginException {
      // The local file manager bridge is unavailable.
    }
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (!opened && folder) {
        _folderUnavailable = true;
        _message = ar
            ? 'تعذّر فتح المجلد مباشرةً.'
            : 'Could not open the folder directly.';
      } else if (!opened) {
        _message = ar ? 'تعذّر فتح الملف.' : 'Could not open the saved file.';
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final l10n = ConversionL10n.of(context);
    final ar = l10n.isArabic;
    final complete = _saved == widget.outputs.length;
    final directory = _folder?.isNotEmpty == true ? _folder! : 'Downloads/LREC';
    return PopScope(
      canPop: !_busy,
      child: AlertDialog(
        title: Text(ar ? 'حفظ النتائج' : 'Save results'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                widget.outputs
                    .map((output) => l10n.formatLabel(output.format))
                    .join(' · '),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _name,
                maxLength: 90,
                enabled: !_busy && _saved == 0,
                decoration: InputDecoration(
                  labelText: ar ? 'اسم الملف' : 'File name',
                ),
              ),
              if (Platform.isAndroid || _saved > 0)
                Text(ConversionL10n.bidiIsolate(directory)),
              if (_saved > 0)
                Text(
                  ar ? 'تم حفظ $_saved من الملفات.' : 'Saved $_saved file(s).',
                ),
              if (_message != null) Text(_message!),
              if (_busy) const LinearProgressIndicator(),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: _busy ? null : () => Navigator.of(context).pop(),
            child: Text(ar ? 'إغلاق' : 'Close'),
          ),
          if (_saved > 0)
            TextButton(
              onPressed: _busy
                  ? null
                  : () => _open(folder: !_folderUnavailable),
              child: Text(
                _folderUnavailable
                    ? (ar ? 'فتح الملف' : 'Open file')
                    : (ar ? 'فتح المجلد' : 'Open folder'),
              ),
            ),
          if (!complete)
            FilledButton(
              onPressed: _busy ? null : _save,
              child: Text(ar ? 'حفظ' : 'Save'),
            ),
        ],
      ),
    );
  }
}
