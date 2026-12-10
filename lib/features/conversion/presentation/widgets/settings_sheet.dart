import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/app/github_update_actions.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Settings sheet for language and theme selection.
class SettingsSheet extends ConsumerWidget {
  const SettingsSheet({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = ConversionL10n.of(context);
    final settings = ref.watch(appSettingsProvider);
    final notifier = ref.read(appSettingsProvider.notifier);
    final theme = Theme.of(context);
    final githubVersion = ref.watch(githubVersionProvider).value;
    final checking = ref.watch(githubUpdateBusyProvider);

    return SafeArea(
      key: ConversionKeys.settingsSheet,
      child: SingleChildScrollView(
        padding: const EdgeInsetsDirectional.fromSTEB(20, 12, 20, 24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    l10n.settingsTitle,
                    style: theme.textTheme.titleLarge?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
                IconButton(
                  onPressed: () => Navigator.of(context).pop(),
                  icon: const Icon(Icons.close),
                  tooltip: l10n.dismiss,
                ),
              ],
            ),
            const SizedBox(height: 16),
            Text(
              l10n.settingsLanguage,
              style: theme.textTheme.titleSmall?.copyWith(
                fontWeight: FontWeight.w600,
              ),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                ChoiceChip(
                  key: ConversionKeys.localeSystem,
                  label: Text(l10n.optionSystem),
                  selected: settings.localeMode == AppLocaleMode.system,
                  onSelected: (_) =>
                      notifier.setLocaleMode(AppLocaleMode.system),
                ),
                ChoiceChip(
                  key: ConversionKeys.localeEn,
                  label: Text(l10n.optionEnglish),
                  selected: settings.localeMode == AppLocaleMode.en,
                  onSelected: (_) => notifier.setLocaleMode(AppLocaleMode.en),
                ),
                ChoiceChip(
                  key: ConversionKeys.localeAr,
                  label: Text(l10n.optionArabic),
                  selected: settings.localeMode == AppLocaleMode.ar,
                  onSelected: (_) => notifier.setLocaleMode(AppLocaleMode.ar),
                ),
              ],
            ),
            const SizedBox(height: 20),
            Text(
              l10n.settingsTheme,
              style: theme.textTheme.titleSmall?.copyWith(
                fontWeight: FontWeight.w600,
              ),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                ChoiceChip(
                  key: ConversionKeys.themeSystem,
                  label: Text(l10n.optionSystem),
                  selected: settings.themeMode == ThemeMode.system,
                  onSelected: (_) => notifier.setThemeMode(ThemeMode.system),
                ),
                ChoiceChip(
                  key: ConversionKeys.themeLight,
                  label: Text(l10n.optionLight),
                  selected: settings.themeMode == ThemeMode.light,
                  onSelected: (_) => notifier.setThemeMode(ThemeMode.light),
                ),
                ChoiceChip(
                  key: ConversionKeys.themeDark,
                  label: Text(l10n.optionDark),
                  selected: settings.themeMode == ThemeMode.dark,
                  onSelected: (_) => notifier.setThemeMode(ThemeMode.dark),
                ),
              ],
            ),
            const SizedBox(height: 16),
            if (Theme.of(context).platform == TargetPlatform.android)
              TextButton(
                onPressed: () async {
                  const channel = MethodChannel(
                    BridgeContractConstants.methodChannelName,
                  );
                  try {
                    await channel.invokeMethod<void>(
                      'openConversionNotifications',
                    );
                  } on MissingPluginException {
                    // The settings sheet can also run on hosts without the plugin.
                  }
                },
                child: Text(
                  l10n.isArabic
                      ? 'إشعارات التحويل'
                      : 'Conversion notifications',
                ),
              ),
            if (theme.platform == TargetPlatform.android) ...[
              TextButton.icon(
                icon: const Icon(Icons.code),
                onPressed: () => openProjectPage(context, 'openSource'),
                label: Text(l10n.isArabic ? 'المشروع على GitHub' : 'Source on GitHub'),
              ),
              if (!fdroidDistribution)
                TextButton.icon(
                  icon: const Icon(Icons.open_in_new),
                  onPressed: () => openProjectPage(context, 'openReleases'),
                  label: Text(l10n.isArabic ? 'إصدارات GitHub' : 'GitHub Releases'),
                ),
            ],
            if (githubVersion != null) ...[
              TextButton.icon(
                icon: const Icon(Icons.system_update),
                onPressed: checking
                    ? null
                    : () => checkGithubUpdate(context, ref, githubVersion),
                label: Text(l10n.isArabic ? 'التحقق من تحديث' : 'Check for updates'),
              ),
              SwitchListTile(
                value: settings.automaticGithubUpdates,
                onChanged: notifier.setAutomaticGithubUpdates,
                title: Text(l10n.isArabic ? 'التحقق التلقائي من التحديثات' : 'Check for updates automatically'),
                subtitle: Text(l10n.isArabic ? 'عند فتح التطبيق، مرة يوميًا على الأكثر' : 'On launch, at most once per day'),
              ),
            ],
            TextButton(
              onPressed: () => showLicensePage(
                context: context,
                applicationName: l10n.appTitle,
              ),
              child: Text(l10n.isArabic ? 'التراخيص' : 'Licenses'),
            ),
          ],
        ),
      ),
    );
  }
}
