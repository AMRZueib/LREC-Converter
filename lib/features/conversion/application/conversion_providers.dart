import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Single [NativeBridgeClient] instance per root [ProviderScope].
final nativeBridgeClientProvider = Provider<NativeBridgeClient>((ref) {
  return NativeBridgeClient();
});

/// Settings shared with Android's local DataStore.
final appSettingsProvider =
    NotifierProvider<AppSettingsNotifier, AppSettingsState>(
      AppSettingsNotifier.new,
    );

class AppSettingsNotifier extends Notifier<AppSettingsState> {
  static const _channel = MethodChannel(
    BridgeContractConstants.methodChannelName,
  );
  int _languageRevision = 0;
  int _themeRevision = 0;

  @override
  AppSettingsState build() {
    Future.microtask(_load);
    return const AppSettingsState();
  }

  Future<void> _load() async {
    try {
      final preferences = await _channel.invokeMapMethod<String, Object?>(
        'getPreferences',
        const <String, Object?>{},
      ).timeout(const Duration(seconds: 2));
      if (!ref.mounted || preferences == null) return;
      state = state.copyWith(
        localeMode: _languageRevision != 0
            ? null
            : switch (preferences['language']) {
                'ar' => AppLocaleMode.ar,
                'en' => AppLocaleMode.en,
                _ => AppLocaleMode.system,
              },
        themeMode: _themeRevision != 0
            ? null
            : switch (preferences['appearance']) {
                'dark' => ThemeMode.dark,
                'light' => ThemeMode.light,
                _ => ThemeMode.system,
              },
        setupStatus:
            preferences['setupComplete'] == false &&
                preferences['setupSkipped'] == false
            ? AppSetupStatus.welcome
            : AppSetupStatus.complete,
        automaticGithubUpdates: preferences['automaticGithubUpdates'] == true,
        lastGithubCheckMs: preferences['lastGithubCheckMs'] as int? ?? 0,
      );
    } on MissingPluginException {
      // The settings controls remain usable on hosts without the Android plugin.
    } on PlatformException {
      // Keep the current settings if local storage is unavailable.
    } on TimeoutException {
      // Make the app available if the preferences channel is slow.
    } finally {
      if (ref.mounted && state.setupStatus == AppSetupStatus.loading) {
        state = state.copyWith(setupStatus: AppSetupStatus.complete);
      }
    }
  }

  Future<bool> _save(String key, Object value) async {
    try {
      await _channel.invokeMethod<void>('updatePreferences', {key: value})
          .timeout(const Duration(seconds: 3));
      return true;
    } on MissingPluginException {
      // There is no persistent settings store on this host.
      return true;
    } on PlatformException {
      // Retain the user's current in-session choice.
      return false;
    } on TimeoutException {
      return false;
    }
  }

  Future<bool> finishSetup({required bool skipped}) async {
    final stored = await _save(skipped ? 'setupSkipped' : 'setupComplete', true);
    if (stored && ref.mounted) {
      state = state.copyWith(setupStatus: AppSetupStatus.complete);
    }
    return stored;
  }

  Future<void> setAutomaticGithubUpdates(bool enabled) async {
    if (await _save('automaticGithubUpdates', enabled) && ref.mounted) {
      state = state.copyWith(automaticGithubUpdates: enabled);
    }
  }

  Future<bool> recordGithubCheck(int timestamp) async {
    if (!await _save('lastGithubCheckMs', timestamp) || !ref.mounted) {
      return false;
    }
    state = state.copyWith(lastGithubCheckMs: timestamp);
    return true;
  }

  Future<void> setLocaleMode(AppLocaleMode mode) async {
    final revision = ++_languageRevision;
    if (await _save('language', mode.name) &&
        ref.mounted &&
        revision == _languageRevision) {
      state = state.copyWith(localeMode: mode);
    }
  }

  Future<void> setThemeMode(ThemeMode mode) async {
    final revision = ++_themeRevision;
    if (await _save('appearance', mode.name) &&
        ref.mounted &&
        revision == _themeRevision) {
      state = state.copyWith(themeMode: mode);
    }
  }
}

/// Active bottom navigation tab index (0: Home, 1: Queue, 2: History).
final selectedTabProvider = NotifierProvider<SelectedTabNotifier, int>(
  SelectedTabNotifier.new,
);

class SelectedTabNotifier extends Notifier<int> {
  @override
  int build() => 0;

  void selectTab(int index) {
    if (index < 0 || index > 2) return;
    state = index;
  }
}

/// Home screen sample and format selection state.
final conversionFormProvider =
    NotifierProvider<ConversionFormNotifier, ConversionFormState>(
      ConversionFormNotifier.new,
    );

class ConversionFormNotifier extends Notifier<ConversionFormState> {
  @override
  ConversionFormState build() => const ConversionFormState();

  void toggleSource(String sourceRef) {
    final current = List<String>.from(state.selectedSources);
    if (current.contains(sourceRef)) {
      current.remove(sourceRef);
    } else {
      current.add(sourceRef);
    }
    state = state.copyWith(selectedSources: current);
  }

  void selectFormat(String format) {
    final normalized = format.toLowerCase();
    if (normalized != 'mp4' &&
        normalized != 'mp3' &&
        normalized != bothOutputFormats) {
      return;
    }
    state = state.copyWith(selectedFormat: normalized);
  }

  void syncWithCapabilities(BridgeCapabilities caps) {
    final availableSources = caps.syntheticSources.toSet();
    final filtered = state.selectedSources
        .where(availableSources.contains)
        .toList(growable: false);

    final formats = caps.supportedFormats
        .map((f) => f.toLowerCase())
        .where((f) => f == 'mp4' || f == 'mp3')
        .toList();

    var nextFormat = state.selectedFormat;
    if (caps.features['saf'] == true &&
        formats.contains('mp4') &&
        formats.contains('mp3')) {
      formats.add(bothOutputFormats);
    }
    if (formats.isNotEmpty && !formats.contains(nextFormat)) {
      nextFormat = formats.first;
    }

    if (nextFormat != state.selectedFormat ||
        filtered.length != state.selectedSources.length) {
      state = state.copyWith(
        selectedSources: filtered,
        selectedFormat: nextFormat,
      );
    }
  }
}

/// History screen filter state.
final historyFilterProvider =
    NotifierProvider<HistoryFilterNotifier, HistoryFilterState>(
      HistoryFilterNotifier.new,
    );

class HistoryFilterNotifier extends Notifier<HistoryFilterState> {
  @override
  HistoryFilterState build() => const HistoryFilterState();

  void setFormat(HistoryFormatFilter format) {
    state = state.copyWith(format: format);
  }

  void setStatus(HistoryStatusFilter status) {
    state = state.copyWith(status: status);
  }
}
