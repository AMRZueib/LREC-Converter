import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/app/github_updates.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';

const _projectChannel = MethodChannel('com.example.lrecconverter/project');
const fdroidDistribution = bool.fromEnvironment('LREC_FDROID');

final githubVersionProvider = FutureProvider<String?>((ref) async {
  if (fdroidDistribution) return null;
  try {
    return await _projectChannel.invokeMethod<String>('installedGithubVersion');
  } on MissingPluginException {
    return null;
  } on PlatformException {
    return null;
  }
});

final githubUpdateCheckerProvider = Provider((ref) => GithubUpdateChecker());
final githubUpdateBusyProvider =
    NotifierProvider<GithubUpdateBusy, bool>(GithubUpdateBusy.new);

class GithubUpdateBusy extends Notifier<bool> {
  @override
  bool build() => false;

  Future<GithubUpdateResult?> check(String version, {required bool automatic}) async {
    if (state) return null;
    final settings = ref.read(appSettingsProvider);
    final now = DateTime.now().millisecondsSinceEpoch;
    if (automatic && (!settings.automaticGithubUpdates ||
        (settings.lastGithubCheckMs <= now &&
            now - settings.lastGithubCheckMs < const Duration(days: 1).inMilliseconds))) {
      return null;
    }
    state = true;
    try {
      final saved = await ref.read(appSettingsProvider.notifier).recordGithubCheck(now);
      if (!ref.mounted || (automatic && !saved)) return null;
      return await ref.read(githubUpdateCheckerProvider).check(version);
    } finally {
      if (ref.mounted) state = false;
    }
  }
}

Future<void> openProjectPage(BuildContext context, String method) async {
  var opened = false;
  try {
    opened = await _projectChannel.invokeMethod<bool>(method) ?? false;
  } on PlatformException {
    // Show the localized fallback below.
  } on MissingPluginException {
    // This action is only available through the native Android bridge.
  }
  if (!opened && context.mounted) {
    final ar = ConversionL10n.of(context).isArabic;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
      content: Text(ar ? 'تعذّر فتح GitHub.' : 'Could not open GitHub.'),
    ));
  }
}

Future<void> checkGithubUpdate(
  BuildContext context,
  WidgetRef ref,
  String installedVersion, {
  bool automatic = false,
}) async {
  final result = await ref.read(githubUpdateBusyProvider.notifier).check(
    installedVersion,
    automatic: automatic,
  );
  if (!context.mounted || result == null) return;
  final ar = ConversionL10n.of(context).isArabic;
  final available = result.status == GithubUpdateStatus.available;
  final version = result.latestVersion;
  final message = switch (result.status) {
    GithubUpdateStatus.available =>
      ar ? 'يتوفر تحديث \u2066$version\u2069' : 'Update $version is available',
    GithubUpdateStatus.current =>
      ar ? 'لا يتوفر تحديث حاليًا.' : 'No update available.',
    GithubUpdateStatus.unavailable =>
      ar ? 'تعذّر التحقق من التحديثات.' : 'Could not check for updates.',
  };
  final viewRelease = ar ? 'فتح الإصدار' : 'View release';
  if (automatic) {
    if (available) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(message),
        action: SnackBarAction(
          label: viewRelease,
          onPressed: () => openProjectPage(context, 'openReleases'),
        ),
      ));
    }
    return;
  }
  await showDialog<void>(
    context: context,
    builder: (dialogContext) => AlertDialog(
      content: Text(message),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(dialogContext),
          child: Text(MaterialLocalizations.of(dialogContext).closeButtonLabel),
        ),
        if (available)
          TextButton(
            onPressed: () {
              Navigator.pop(dialogContext);
              openProjectPage(context, 'openReleases');
            },
            child: Text(viewRelease),
          ),
      ],
    ),
  );
}
