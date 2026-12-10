import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/importing/lrec_import_controller.dart';
import 'package:lrecconverter/features/importing/lrec_import_models.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

final conversionControllerProvider =
    NotifierProvider<ConversionController, ConversionState>(
      ConversionController.new,
    );

/// Coordinates native bridge subscription, monotonic reconciliation, batch
/// enqueueing, and cancellation without auto-retrying writes.
class ConversionController extends Notifier<ConversionState> {
  static const Duration _channelTimeout = Duration(seconds: 5);

  final BridgeReconciler _reconciler = BridgeReconciler();
  final List<String> _attemptOrder = <String>[];
  final Map<
    ({String sourceRef, String format}),
    ({String jobId, String attemptId})
  >
  _pendingIntentIds =
      <
        ({String sourceRef, String format}),
        ({String jobId, String attemptId})
      >{};

  StreamSubscription<BridgeStreamEvent>? _eventsSub;
  Future<void>? _inFlightRefresh;
  bool _disposed = false;
  bool _streamFailed = false;
  int _subscriptionEpoch = 0;
  int _idSequence = 0;

  @override
  ConversionState build() {
    _disposed = false;
    _streamFailed = false;
    final bridge = ref.watch(nativeBridgeClientProvider);

    ref.onDispose(() {
      _disposed = true;
      _subscriptionEpoch += 1;
      unawaited(_eventsSub?.cancel());
      _eventsSub = null;
    });

    // Schedule initial subscribe/read after build() returns so state is never
    // accessed during Notifier construction, while sharing one refresh future.
    final initialCompleter = Completer<void>();
    _inFlightRefresh = initialCompleter.future;
    Future.microtask(() async {
      try {
        if (_disposed) return;
        _subscribeToEvents(bridge);
        await _loadCapabilitiesAndSnapshot(bridge, isInitial: true);
      } finally {
        if (!initialCompleter.isCompleted) {
          initialCompleter.complete();
        }
        if (identical(_inFlightRefresh, initialCompleter.future)) {
          _inFlightRefresh = null;
        }
      }
    });

    return const ConversionState(isLoading: true);
  }

  void _subscribeToEvents(
    NativeBridgeClient bridge, {
    bool forceReconnect = false,
  }) {
    if (_disposed) return;
    if (_eventsSub != null && !forceReconnect) return;

    if (_eventsSub != null) {
      unawaited(_eventsSub?.cancel());
      _eventsSub = null;
    }

    _subscriptionEpoch += 1;
    final myEpoch = _subscriptionEpoch;
    _streamFailed = false;

    try {
      _eventsSub = bridge.watchEvents().listen(
        (event) {
          if (_disposed || myEpoch != _subscriptionEpoch) return;
          final changed = _reconciler.apply(event);
          if (changed || (state.streamWarningCode != null && !_streamFailed)) {
            _syncFromReconciler(clearStreamWarning: !_streamFailed);
          }
        },
        onError: (Object error, StackTrace stackTrace) {
          if (_disposed || myEpoch != _subscriptionEpoch) return;
          _streamFailed = true;
          final failedSub = _eventsSub;
          _eventsSub = null;
          unawaited(failedSub?.cancel());
          final code = error is BridgeRequestException
              ? error.code
              : 'BRIDGE_UNAVAILABLE';
          // Keep existing reconciled snapshot intact on stream errors.
          state = state.copyWith(streamWarningCode: code);
        },
        onDone: () {
          if (myEpoch != _subscriptionEpoch) return;
          _eventsSub = null;
        },
      );
    } catch (error) {
      if (_disposed || myEpoch != _subscriptionEpoch) return;
      _streamFailed = true;
      final code = error is BridgeRequestException
          ? error.code
          : 'BRIDGE_UNAVAILABLE';
      state = state.copyWith(streamWarningCode: code);
    }
  }

  Future<void> resumeHeldQueue() async {
    await ref
        .read(nativeBridgeClientProvider)
        .resumeQueue()
        .timeout(_channelTimeout);
    await refresh();
  }

  Future<void> removeHistoryRecord(
    String attemptId, {
    bool deleteOutput = false,
  }) async {
    await ref
        .read(nativeBridgeClientProvider)
        .removeHistoryRecord(attemptId, deleteOutput: deleteOutput)
        .timeout(_channelTimeout);
    await refresh();
  }

  /// User-triggered refresh/reconnect or app-resume refresh.
  Future<void> refresh() {
    final existing = _inFlightRefresh;
    if (existing != null) return existing;

    final bridge = ref.read(nativeBridgeClientProvider);
    _subscribeToEvents(
      bridge,
      forceReconnect: _streamFailed || state.streamWarningCode != null,
    );

    final future = _loadCapabilitiesAndSnapshot(bridge, isInitial: false)
        .whenComplete(() {
          _inFlightRefresh = null;
        });
    _inFlightRefresh = future;
    return future;
  }

  /// Called when the Android host app resumes to reconcile any missed updates.
  Future<void> onAppResumed() {
    if (_disposed) return Future<void>.value();
    return refresh();
  }

  Future<void> _loadCapabilitiesAndSnapshot(
    NativeBridgeClient bridge, {
    required bool isInitial,
  }) async {
    if (_disposed) return;
    if (!isInitial) {
      state = state.copyWith(isRefreshing: true);
    }

    try {
      final caps = await bridge.getCapabilities().timeout(_channelTimeout);
      if (_disposed) return;

      final currentEpoch = _reconciler.hostEpoch;
      if (currentEpoch != null && caps.hostEpoch < currentEpoch) {
        state = state.copyWith(isLoading: false, isRefreshing: false);
        return;
      }

      ref.read(conversionFormProvider.notifier).syncWithCapabilities(caps);

      final snapshot = await bridge.getSnapshot().timeout(_channelTimeout);
      if (_disposed) return;

      final latestEpoch = _reconciler.hostEpoch;
      if (snapshot.hostEpoch < caps.hostEpoch ||
          (latestEpoch != null && snapshot.hostEpoch < latestEpoch)) {
        state = state.copyWith(isLoading: false, isRefreshing: false);
        return;
      }

      _reconciler.applySnapshot(snapshot);
      _syncAttemptOrder();
      _pruneAcceptedPendingIntents();
      _streamFailed = false;
      final canConvert = caps.syntheticEnabled || caps.features['saf'] == true;

      state = state.copyWith(
        capabilities: caps,
        attempts: Map<String, AttemptSnapshot>.unmodifiable(
          _reconciler.attempts,
        ),
        attemptOrder: List<String>.unmodifiable(_attemptOrder),
        isLoading: false,
        isRefreshing: false,
        bridgeUnavailable: !canConvert,
        bridgeErrorCode: canConvert ? null : 'BRIDGE_UNAVAILABLE',
        clearBridgeErrorCode: canConvert,
        clearStreamWarningCode: true,
      );
    } catch (error) {
      if (_disposed) return;
      final code = error is BridgeRequestException
          ? error.code
          : 'BRIDGE_UNAVAILABLE';
      state = state.copyWith(
        isLoading: false,
        isRefreshing: false,
        bridgeUnavailable: true,
        bridgeErrorCode: code,
      );
    }
  }

  /// Enqueues one independent job per selected source with the chosen format.
  /// Returns `true` if at least one item was accepted.
  Future<bool> startBatch({
    required List<String> selectedSources,
    required String format,
  }) async {
    if (_disposed || state.isStartingBatch) return false;
    final caps = state.capabilities;
    if (caps == null ||
        (!state.isSyntheticAvailable && !state.isImportAvailable)) {
      state = state.copyWith(notice: ConversionNoticeType.bridgeUnavailable);
      return false;
    }

    final selection = format.toLowerCase();
    final requestedFormats = requestedOutputFormats(selection);
    final validFormats = caps.supportedFormats
        .map((f) => f.toLowerCase())
        .toSet();
    final imports = state.isImportAvailable
        ? ref.read(lrecImportControllerProvider).importedItems
        : const <LrecImportedItem>[];
    final validDestinations = caps.syntheticDestinations.toSet();

    if (!requestedFormats.every(validFormats.contains) ||
        (!state.isImportAvailable &&
            !validDestinations.contains(SyntheticRefs.privateDestination))) {
      state = state.copyWith(
        batchErrors: const <BatchItemError>[
          BatchItemError(
            sourceRef: SyntheticRefs.tone,
            errorCode: 'UNSUPPORTED_FORMAT',
          ),
        ],
      );
      return false;
    }

    final requests = <({String sourceRef, String format, String? group})>[];
    for (final sourceRef in selectedSources.toSet()) {
      final item = imports
          .where((item) => item.sourceRef == sourceRef)
          .firstOrNull;
      final formats = requestedFormats
          .where(
            (format) =>
                caps.syntheticSources.contains(sourceRef) ||
                (item?.supportsFormat(format) == true),
          )
          .toList();
      final group = formats.length == 2
          ? formats
                    .map(
                      (format) => pairedJobPrefix(
                        _pendingIntentIds[(
                                  sourceRef: sourceRef,
                                  format: format,
                                )]
                                ?.jobId ??
                            '',
                      ),
                    )
                    .nonNulls
                    .firstOrNull ??
                'both_${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}_${(++_idSequence).toRadixString(36)}'
          : null;
      for (final format in formats) {
        if (group != null &&
            _reconciler.attempts.values.any(
              (attempt) =>
                  attempt.jobId == '${group}_$format' &&
                  attempt.sourceRef == sourceRef,
            )) {
          continue;
        }
        requests.add((sourceRef: sourceRef, format: format, group: group));
      }
    }
    if (requests.isEmpty) {
      return false;
    }

    state = state.copyWith(
      isStartingBatch: true,
      batchErrors: const <BatchItemError>[],
      clearNotice: true,
    );

    final bridge = ref.read(nativeBridgeClientProvider);
    final errors = <BatchItemError>[];
    var acceptedCount = 0;

    for (final request in requests) {
      if (_disposed) return false;

      final sourceRef = request.sourceRef;
      final normalizedFormat = request.format;
      final intentKey = (sourceRef: sourceRef, format: normalizedFormat);
      final existingIntent = _pendingIntentIds[intentKey];
      final String jobId;
      final String attemptId;
      if (existingIntent != null) {
        jobId = existingIntent.jobId;
        attemptId = existingIntent.attemptId;
      } else {
        _idSequence += 1;
        jobId = request.group == null
            ? generateOpaqueAsciiId('job', _idSequence)
            : '${request.group}_$normalizedFormat';
        attemptId = generateOpaqueAsciiId('att', _idSequence);
        _pendingIntentIds[intentKey] = (jobId: jobId, attemptId: attemptId);
      }

      final capturedEpoch = _reconciler.hostEpoch ?? caps.hostEpoch;

      try {
        final reply = await bridge
            .enqueueConversion(
              jobId: jobId,
              attemptId: attemptId,
              sourceRef: sourceRef,
              destinationRef: SyntheticRefs.privateDestination,
              format: normalizedFormat,
            )
            .timeout(_channelTimeout);
        if (_disposed) return false;

        final latestEpoch = _reconciler.hostEpoch;
        if (latestEpoch != null && latestEpoch > capturedEpoch) {
          errors.add(
            BatchItemError(
              sourceRef: sourceRef,
              errorCode: 'BRIDGE_UNAVAILABLE',
            ),
          );
          continue;
        }

        _pendingIntentIds.remove(intentKey);
        _reconciler.applyAttempt(reply, hostEpoch: capturedEpoch);
        _syncFromReconciler();
        acceptedCount += 1;
      } on BridgeRequestException catch (error) {
        if (_disposed) return false;
        if (_isDefiniteRejection(error.code)) {
          _pendingIntentIds.remove(intentKey);
          errors.add(
            BatchItemError(sourceRef: sourceRef, errorCode: error.code),
          );
        } else {
          final recovered = await _recoverMissingReply(
            bridge: bridge,
            jobId: jobId,
            attemptId: attemptId,
          );
          if (_disposed) return false;
          if (recovered) {
            _pendingIntentIds.remove(intentKey);
            acceptedCount += 1;
          } else {
            errors.add(
              BatchItemError(sourceRef: sourceRef, errorCode: error.code),
            );
          }
        }
      } catch (_) {
        if (_disposed) return false;
        final recovered = await _recoverMissingReply(
          bridge: bridge,
          jobId: jobId,
          attemptId: attemptId,
        );
        if (_disposed) return false;
        if (recovered) {
          _pendingIntentIds.remove(intentKey);
          acceptedCount += 1;
        } else {
          errors.add(
            BatchItemError(
              sourceRef: sourceRef,
              errorCode: 'BRIDGE_UNAVAILABLE',
            ),
          );
        }
      }
    }

    if (_disposed) return false;
    state = state.copyWith(
      isStartingBatch: false,
      batchErrors: List<BatchItemError>.unmodifiable(errors),
    );
    return acceptedCount > 0;
  }

  /// Recovers a potentially accepted job using original stable IDs instead of
  /// blindly creating a duplicate job, checking reconciler state even if lookup fails.
  Future<bool> _recoverMissingReply({
    required NativeBridgeClient bridge,
    required String jobId,
    required String attemptId,
  }) async {
    bool isPresentInReconciler() => _reconciler.attempts.values.any(
      (a) => a.jobId == jobId && a.attemptId == attemptId,
    );

    if (isPresentInReconciler()) {
      return true;
    }

    try {
      final snapshot = await bridge
          .getSnapshot(jobId: jobId, attemptId: attemptId)
          .timeout(_channelTimeout);
      if (_disposed) return false;

      _reconciler.applySnapshot(snapshot, isFiltered: true);
      _syncFromReconciler();
    } catch (_) {
      // Even when lookup fails, stream events may have reconciled the attempt.
    }

    return isPresentInReconciler();
  }

  bool _isDefiniteRejection(String code) {
    switch (code.trim().toUpperCase()) {
      case 'INVALID_REQUEST':
      case 'INVALID_ARGUMENT':
      case 'INVALID_SOURCE':
      case 'INVALID_FORMAT':
      case 'UNSUPPORTED_FORMAT':
      case 'ID_CONFLICT':
      case 'CONTRACT_MISMATCH':
      case 'CAPACITY_EXCEEDED':
      case 'SYNTHETIC_DISABLED':
      case 'OUTPUT_CONFLICT':
      case 'BRIDGE_UNAVAILABLE':
        return true;
      default:
        return false;
    }
  }

  /// Requests cancellation for a queued or running attempt.
  Future<void> cancelConversion(AttemptSnapshot attempt) async {
    final active = state.activeAttempts.where(
      (candidate) => shareConversionGroup(attempt, candidate),
    );
    await Future.wait(active.map(cancelAttempt));
  }

  Future<void> cancelAttempt(AttemptSnapshot attempt) async {
    if (_disposed || attempt.state.isTerminal) return;
    if (state.cancellingAttemptKeys.contains(attempt.attemptId)) return;

    final nextCancelling = Set<String>.from(state.cancellingAttemptKeys)
      ..add(attempt.attemptId);
    state = state.copyWith(
      cancellingAttemptKeys: Set<String>.unmodifiable(nextCancelling),
      clearNotice: true,
    );

    final bridge = ref.read(nativeBridgeClientProvider);
    final capturedEpoch =
        _reconciler.hostEpoch ?? state.capabilities?.hostEpoch;

    try {
      final result = await bridge
          .cancelOperation(jobId: attempt.jobId, attemptId: attempt.attemptId)
          .timeout(_channelTimeout);
      if (_disposed) return;

      final latestEpoch = _reconciler.hostEpoch;
      if (capturedEpoch != null &&
          latestEpoch != null &&
          latestEpoch > capturedEpoch) {
        return;
      }

      _reconciler.applyAttempt(result.attempt, hostEpoch: capturedEpoch);
      _syncFromReconciler();
      if (result.tooLate) {
        state = state.copyWith(notice: ConversionNoticeType.lateCancel);
      }
    } catch (_) {
      if (_disposed) return;
      try {
        final snapshot = await bridge
            .getSnapshot(jobId: attempt.jobId, attemptId: attempt.attemptId)
            .timeout(_channelTimeout);
        if (_disposed) return;
        _reconciler.applySnapshot(snapshot, isFiltered: true);
        _syncFromReconciler();

        final updated = _reconciler.attempts[attempt.attemptId];
        if (updated?.state == AttemptState.cancelling ||
            updated?.state == AttemptState.cancelled) {
          return;
        }
        if (updated?.state == AttemptState.succeeded ||
            updated?.state == AttemptState.failed) {
          state = state.copyWith(notice: ConversionNoticeType.lateCancel);
        } else {
          state = state.copyWith(notice: ConversionNoticeType.cancelFailed);
        }
      } catch (_) {
        if (_disposed) return;
        final current = _reconciler.attempts[attempt.attemptId];
        if (current?.state != AttemptState.cancelling &&
            current?.state != AttemptState.cancelled) {
          state = state.copyWith(notice: ConversionNoticeType.cancelFailed);
        }
      }
    } finally {
      if (!_disposed) {
        final remaining = Set<String>.from(state.cancellingAttemptKeys)
          ..remove(attempt.attemptId);
        state = state.copyWith(
          cancellingAttemptKeys: Set<String>.unmodifiable(remaining),
        );
      }
    }
  }

  void clearNotice() {
    if (_disposed) return;
    state = state.copyWith(clearNotice: true);
  }

  void clearBatchErrors() {
    if (_disposed) return;
    state = state.copyWith(batchErrors: const <BatchItemError>[]);
  }

  void _syncAttemptOrder() {
    final currentKeys = _reconciler.attempts.keys.toSet();
    _attemptOrder.removeWhere((k) => !currentKeys.contains(k));
    for (final key in _reconciler.attempts.keys) {
      if (!_attemptOrder.contains(key)) {
        _attemptOrder.add(key);
      }
    }
  }

  void _pruneAcceptedPendingIntents() {
    if (_pendingIntentIds.isEmpty) return;
    _pendingIntentIds.removeWhere((_, ids) {
      return _reconciler.attempts.values.any(
        (a) => a.jobId == ids.jobId && a.attemptId == ids.attemptId,
      );
    });
  }

  void _syncFromReconciler({bool clearStreamWarning = false}) {
    _syncAttemptOrder();
    _pruneAcceptedPendingIntents();
    state = state.copyWith(
      attempts: Map<String, AttemptSnapshot>.unmodifiable(_reconciler.attempts),
      attemptOrder: List<String>.unmodifiable(_attemptOrder),
      clearStreamWarningCode: clearStreamWarning,
    );
  }
}
