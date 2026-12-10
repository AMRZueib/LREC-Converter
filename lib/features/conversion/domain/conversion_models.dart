import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

const bothOutputFormats = 'both';

List<String> requestedOutputFormats(String selection) =>
    selection == bothOutputFormats ? const ['mp4', 'mp3'] : [selection];

final _pairedJobId = RegExp(r'^(both_[0-9a-z]+_[0-9a-z]+)_(mp4|mp3)$');

String? pairedJobPrefix(String jobId) =>
    _pairedJobId.firstMatch(jobId)?.group(1);

bool shareConversionGroup(AttemptSnapshot first, AttemptSnapshot second) {
  if (first.attemptId == second.attemptId) return true;
  final prefix = pairedJobPrefix(first.jobId);
  return prefix != null &&
      first.sourceRef == second.sourceRef &&
      prefix == pairedJobPrefix(second.jobId);
}

List<List<AttemptSnapshot>> groupConversionAttempts(
  Iterable<AttemptSnapshot> attempts,
) {
  final groups = <(String, String), List<AttemptSnapshot>>{};
  for (final attempt in attempts) {
    final key = (
      attempt.sourceRef,
      pairedJobPrefix(attempt.jobId) ?? attempt.attemptId,
    );
    (groups[key] ??= []).add(attempt);
  }
  return groups.values.toList(growable: false);
}

/// Known synthetic source references supported by the debug native bridge.
abstract final class SyntheticRefs {
  static const String tone = 'synthetic:tone';
  static const String slow = 'synthetic:slow';
  static const String missingTrack = 'synthetic:missingTrack';
  static const String privateDestination = 'synthetic:private';

  static const List<String> preferredSourceOrder = <String>[
    tone,
    slow,
    missingTrack,
  ];
}

/// Session-only language selection.
enum AppLocaleMode {
  system,
  en,
  ar;

  Locale? get locale => switch (this) {
    AppLocaleMode.system => null,
    AppLocaleMode.en => const Locale('en'),
    AppLocaleMode.ar => const Locale('ar'),
  };
}

enum AppSetupStatus { loading, welcome, complete }

/// Settings backed by the local Android preferences bridge.
@immutable
class AppSettingsState {
  const AppSettingsState({
    this.localeMode = AppLocaleMode.system,
    this.themeMode = ThemeMode.system,
    this.setupStatus = AppSetupStatus.loading,
    this.automaticGithubUpdates = false,
    this.lastGithubCheckMs = 0,
  });

  final AppLocaleMode localeMode;
  final ThemeMode themeMode;
  final AppSetupStatus setupStatus;
  final bool automaticGithubUpdates;
  final int lastGithubCheckMs;

  AppSettingsState copyWith({
    AppLocaleMode? localeMode,
    ThemeMode? themeMode,
    AppSetupStatus? setupStatus,
    bool? automaticGithubUpdates,
    int? lastGithubCheckMs,
  }) {
    return AppSettingsState(
      localeMode: localeMode ?? this.localeMode,
      themeMode: themeMode ?? this.themeMode,
      setupStatus: setupStatus ?? this.setupStatus,
      automaticGithubUpdates: automaticGithubUpdates ?? this.automaticGithubUpdates,
      lastGithubCheckMs: lastGithubCheckMs ?? this.lastGithubCheckMs,
    );
  }
}

/// Home screen sample and format selection state.
@immutable
class ConversionFormState {
  const ConversionFormState({
    this.selectedSources = const <String>[SyntheticRefs.tone],
    this.selectedFormat = 'mp4',
  });

  final List<String> selectedSources;
  final String selectedFormat;

  ConversionFormState copyWith({
    List<String>? selectedSources,
    String? selectedFormat,
  }) {
    return ConversionFormState(
      selectedSources: selectedSources ?? this.selectedSources,
      selectedFormat: selectedFormat ?? this.selectedFormat,
    );
  }
}

/// Format filter options for History.
enum HistoryFormatFilter { all, mp4, mp3 }

/// Status filter options for History.
enum HistoryStatusFilter { all, succeeded, failed, cancelled }

/// History filter state.
@immutable
class HistoryFilterState {
  const HistoryFilterState({
    this.format = HistoryFormatFilter.all,
    this.status = HistoryStatusFilter.all,
  });

  final HistoryFormatFilter format;
  final HistoryStatusFilter status;

  HistoryFilterState copyWith({
    HistoryFormatFilter? format,
    HistoryStatusFilter? status,
  }) {
    return HistoryFilterState(
      format: format ?? this.format,
      status: status ?? this.status,
    );
  }
}

/// Per-item rejection recorded when starting a batch.
@immutable
class BatchItemError {
  const BatchItemError({required this.sourceRef, required this.errorCode});

  final String sourceRef;
  final String errorCode;
}

/// Transient feedback banner message key for user-visible outcomes.
enum ConversionNoticeType { lateCancel, cancelFailed, bridgeUnavailable }

/// Main conversion feature state synchronized with [BridgeReconciler].
@immutable
class ConversionState {
  const ConversionState({
    this.capabilities,
    this.attempts = const <String, AttemptSnapshot>{},
    this.attemptOrder = const <String>[],
    this.isLoading = true,
    this.isRefreshing = false,
    this.isStartingBatch = false,
    this.cancellingAttemptKeys = const <String>{},
    this.bridgeUnavailable = false,
    this.bridgeErrorCode,
    this.streamWarningCode,
    this.batchErrors = const <BatchItemError>[],
    this.notice,
  });

  final BridgeCapabilities? capabilities;
  final Map<String, AttemptSnapshot> attempts;
  final List<String> attemptOrder;
  final bool isLoading;
  final bool isRefreshing;
  final bool isStartingBatch;
  final Set<String> cancellingAttemptKeys;
  final bool bridgeUnavailable;
  final String? bridgeErrorCode;
  final String? streamWarningCode;
  final List<BatchItemError> batchErrors;
  final ConversionNoticeType? notice;

  bool get isSyntheticAvailable =>
      !bridgeUnavailable && (capabilities?.syntheticEnabled ?? false);

  bool get isImportAvailable =>
      !bridgeUnavailable && capabilities?.features['saf'] == true;

  List<String> get availableSources {
    final caps = capabilities;
    if (caps == null || !caps.syntheticEnabled) {
      return const <String>[];
    }
    final available = caps.syntheticSources.toSet();
    final ordered = <String>[
      for (final ref in SyntheticRefs.preferredSourceOrder)
        if (available.contains(ref)) ref,
      for (final ref in caps.syntheticSources)
        if (!SyntheticRefs.preferredSourceOrder.contains(ref)) ref,
    ];
    return ordered;
  }

  List<String> get availableFormats {
    final caps = capabilities;
    if (caps == null || (!isSyntheticAvailable && !isImportAvailable)) {
      return const <String>[];
    }
    final formats = caps.supportedFormats
        .map((f) => f.toLowerCase())
        .where((f) => f == 'mp4' || f == 'mp3')
        .toList(growable: false);
    return isImportAvailable &&
            formats.contains('mp4') &&
            formats.contains('mp3')
        ? [...formats, bothOutputFormats]
        : formats;
  }

  List<AttemptSnapshot> get orderedAttempts {
    final list = <AttemptSnapshot>[];
    final seen = <String>{};
    for (final key in attemptOrder.reversed) {
      final item = attempts[key];
      if (item != null && seen.add(key)) {
        list.add(item);
      }
    }
    for (final entry in attempts.entries) {
      if (seen.add(entry.key)) {
        list.add(entry.value);
      }
    }
    return capabilities?.syntheticEnabled == true
        ? list
        : list
              .where(
                (attempt) => !SyntheticRefs.preferredSourceOrder.contains(
                  attempt.sourceRef,
                ),
              )
              .toList(growable: false);
  }

  List<AttemptSnapshot> get activeAttempts =>
      orderedAttempts.where((a) => !a.state.isTerminal).toList(growable: false);

  List<AttemptSnapshot> get queueAttempts {
    final ordered = orderedAttempts;
    return <AttemptSnapshot>[
      ...ordered.reversed.where(
        (a) =>
            a.state == AttemptState.running ||
            a.state == AttemptState.cancelling,
      ),
      ...ordered.reversed.where((a) => a.state == AttemptState.queued),
      ...ordered.where((a) => a.state == AttemptState.failed),
    ];
  }

  List<AttemptSnapshot> get terminalAttempts =>
      orderedAttempts.where((a) => a.state.isTerminal).toList(growable: false);

  AttemptSnapshot? get lastSucceededAttempt {
    for (final attempt in orderedAttempts) {
      if (attempt.state == AttemptState.succeeded) {
        return attempt;
      }
    }
    return null;
  }

  ConversionState copyWith({
    BridgeCapabilities? capabilities,
    bool clearCapabilities = false,
    Map<String, AttemptSnapshot>? attempts,
    List<String>? attemptOrder,
    bool? isLoading,
    bool? isRefreshing,
    bool? isStartingBatch,
    Set<String>? cancellingAttemptKeys,
    bool? bridgeUnavailable,
    String? bridgeErrorCode,
    bool clearBridgeErrorCode = false,
    String? streamWarningCode,
    bool clearStreamWarningCode = false,
    List<BatchItemError>? batchErrors,
    ConversionNoticeType? notice,
    bool clearNotice = false,
  }) {
    return ConversionState(
      capabilities: clearCapabilities
          ? null
          : (capabilities ?? this.capabilities),
      attempts: attempts ?? this.attempts,
      attemptOrder: attemptOrder ?? this.attemptOrder,
      isLoading: isLoading ?? this.isLoading,
      isRefreshing: isRefreshing ?? this.isRefreshing,
      isStartingBatch: isStartingBatch ?? this.isStartingBatch,
      cancellingAttemptKeys:
          cancellingAttemptKeys ?? this.cancellingAttemptKeys,
      bridgeUnavailable: bridgeUnavailable ?? this.bridgeUnavailable,
      bridgeErrorCode: clearBridgeErrorCode
          ? null
          : (bridgeErrorCode ?? this.bridgeErrorCode),
      streamWarningCode: clearStreamWarningCode
          ? null
          : (streamWarningCode ?? this.streamWarningCode),
      batchErrors: batchErrors ?? this.batchErrors,
      notice: clearNotice ? null : (notice ?? this.notice),
    );
  }
}

/// Generates an opaque, ASCII-safe unique identifier with length <= 64.
String generateOpaqueAsciiId(String prefix, int sequence) {
  final cleanPrefix = prefix.replaceAll(RegExp(r'[^a-zA-Z0-9_-]'), '');
  final ts = DateTime.now().microsecondsSinceEpoch.toRadixString(36);
  final rand = math.Random().nextInt(0xFFFFFF).toRadixString(36);
  final raw = '${cleanPrefix}_${ts}_${sequence.toRadixString(36)}_$rand';
  if (raw.length <= 64) {
    return raw;
  }
  return raw.substring(0, 64);
}

/// Normalizes integer wire progress (0..100) to [0.0, 1.0].
/// When [state] is provided and not [AttemptState.succeeded], progress is
/// capped below 100% to uphold the native status invariant.
double? normalizeProgress(int? progress, {AttemptState? state}) {
  if (progress == null) {
    return null;
  }
  final maxPercent = (state != null && state != AttemptState.succeeded)
      ? 99
      : 100;
  final clamped = progress.clamp(0, maxPercent);
  return clamped / 100.0;
}
