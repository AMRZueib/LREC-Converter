import 'dart:async';

import 'package:flutter/services.dart';

import 'bridge_models.dart';

/// Reconciles [BridgeStreamEvent]s into an authoritative view of retained attempts,
/// ignoring older [hostEpoch]s and duplicate or out-of-order [revision]s.
class BridgeReconciler {
  int? _hostEpoch;
  int _revision = -1;
  final Map<String, AttemptSnapshot> _attempts = <String, AttemptSnapshot>{};

  int? get hostEpoch => _hostEpoch;
  int get revision => _revision;
  Map<String, AttemptSnapshot> get attempts =>
      Map<String, AttemptSnapshot>.unmodifiable(_attempts);

  /// Applies [event] if it is authoritative or newer than the current epoch/revision.
  /// Returns `true` if state was updated, `false` if the event was stale/ignored.
  bool apply(BridgeStreamEvent event) {
    final currentEpoch = _hostEpoch;
    if (currentEpoch != null && event.hostEpoch < currentEpoch) {
      return false;
    }

    if (event is BridgeSnapshotEvent) {
      return _reconcileFullSnapshot(event.snapshot);
    }

    if (event is BridgeDeltaEvent) {
      if (currentEpoch != null &&
          event.hostEpoch == currentEpoch &&
          event.revision <= _revision) {
        return false;
      }
      if (currentEpoch != null && event.hostEpoch > currentEpoch) {
        // New host epoch started without a preceding snapshot: clear stale attempts.
        _attempts.clear();
      }
      _hostEpoch = event.hostEpoch;
      _revision = event.revision;
      final existing = _attempts[event.attempt.attemptId];
      if (existing == null || event.attempt.revision >= existing.revision) {
        _attempts[event.attempt.attemptId] = event.attempt;
      }
      return true;
    }

    return false;
  }

  /// Reconciles a [BridgeSnapshot] returned by `getSnapshot`.
  ///
  /// When [isFiltered] is `true` (partial/focused query by `jobId` or
  /// `attemptId`), unrelated attempts are preserved and the global event
  /// watermark [revision] is not advanced so other tasks' events remain visible.
  bool applySnapshot(BridgeSnapshot snapshot, {bool isFiltered = false}) {
    if (!isFiltered) {
      return _reconcileFullSnapshot(snapshot);
    }

    final currentEpoch = _hostEpoch;
    if (currentEpoch != null && snapshot.hostEpoch < currentEpoch) {
      return false;
    }

    var changed = false;
    if (currentEpoch == null || snapshot.hostEpoch > currentEpoch) {
      if (currentEpoch != null) {
        _attempts.clear();
        _revision = -1;
      }
      _hostEpoch = snapshot.hostEpoch;
      changed = true;
    }

    for (final attempt in snapshot.attempts) {
      final existing = _attempts[attempt.attemptId];
      if (existing == null || attempt.revision > existing.revision) {
        _attempts[attempt.attemptId] = attempt;
        changed = true;
      }
    }
    return changed;
  }

  /// Reconciles a single [AttemptSnapshot] from a command result (such as
  /// `enqueueConversion` or `cancelOperation`) without advancing the global
  /// event watermark [revision].
  bool applyAttempt(AttemptSnapshot attempt, {int? hostEpoch}) {
    final currentEpoch = _hostEpoch;
    if (hostEpoch != null) {
      if (currentEpoch != null && hostEpoch < currentEpoch) {
        return false;
      }
      if (currentEpoch != null && hostEpoch > currentEpoch) {
        _attempts.clear();
        _revision = -1;
      }
      _hostEpoch = hostEpoch;
    }

    final existing = _attempts[attempt.attemptId];
    if (existing != null && attempt.revision <= existing.revision) {
      return false;
    }
    _attempts[attempt.attemptId] = attempt;
    return true;
  }

  bool _reconcileFullSnapshot(BridgeSnapshot snapshot) {
    final currentEpoch = _hostEpoch;
    if (currentEpoch != null && snapshot.hostEpoch < currentEpoch) {
      return false;
    }
    if (currentEpoch != null &&
        snapshot.hostEpoch == currentEpoch &&
        snapshot.revision < _revision) {
      return false;
    }

    final sameEpoch = currentEpoch == snapshot.hostEpoch;
    _hostEpoch = snapshot.hostEpoch;
    _revision = snapshot.revision;

    final nextAttempts = <String, AttemptSnapshot>{};
    if (sameEpoch) {
      for (final entry in _attempts.entries) {
        if (entry.value.revision > snapshot.revision) {
          nextAttempts[entry.key] = entry.value;
        }
      }
    }
    for (final attempt in snapshot.attempts) {
      final existing =
          nextAttempts[attempt.attemptId] ??
          (sameEpoch ? _attempts[attempt.attemptId] : null);
      if (existing == null || attempt.revision >= existing.revision) {
        nextAttempts[attempt.attemptId] = attempt;
      } else {
        nextAttempts[attempt.attemptId] = existing;
      }
    }
    _attempts
      ..clear()
      ..addAll(nextAttempts);
    return true;
  }
}

/// Typed Flutter client for the Batch 04 Android conversion bridge.
///
/// Only one default [NativeBridgeClient] owner should be active per
/// `FlutterEngine`, because [EventChannel] registers a single native stream
/// handler per channel name on a `FlutterEngine`. Multiple observers within the
/// same engine should share [watchEvents] on that single client instance.
class NativeBridgeClient {
  NativeBridgeClient({
    MethodChannel? methodChannel,
    EventChannel? eventChannel,
    this.contractVersion = BridgeContractConstants.contractVersion,
  }) : _methodChannel =
           methodChannel ??
           const MethodChannel(BridgeContractConstants.methodChannelName),
       _eventChannel =
           eventChannel ??
           const EventChannel(BridgeContractConstants.eventChannelName);

  final MethodChannel _methodChannel;
  final EventChannel _eventChannel;
  final int contractVersion;

  Stream<BridgeStreamEvent>? _sharedEvents;
  StreamSubscription<dynamic>? _upstreamSub;
  int? _seenEpoch;
  int _seenRevision = -1;

  Future<BridgeCapabilities> getCapabilities() async {
    final result = await _invokeMap(
      BridgeContractConstants.methodGetCapabilities,
      <String, Object?>{'version': contractVersion},
    );
    return BridgeCapabilities.fromMap(result);
  }

  Future<AttemptSnapshot> enqueueConversion({
    required String jobId,
    required String attemptId,
    required String sourceRef,
    required String destinationRef,
    required String format,
  }) async {
    final result = await _invokeMap(
      BridgeContractConstants.methodEnqueueConversion,
      <String, Object?>{
        'version': contractVersion,
        'jobId': jobId,
        'attemptId': attemptId,
        'sourceRef': sourceRef,
        'destinationRef': destinationRef,
        'format': format,
      },
    );
    return AttemptSnapshot.fromMap(result);
  }

  Future<BridgeSnapshot> getSnapshot({String? jobId, String? attemptId}) async {
    final result = await _invokeMap(
      BridgeContractConstants.methodGetSnapshot,
      <String, Object?>{
        'version': contractVersion,
        'jobId': ?jobId,
        'attemptId': ?attemptId,
      },
    );
    return BridgeSnapshot.fromMap(result);
  }

  Future<CancelResult> cancelOperation({
    required String jobId,
    required String attemptId,
  }) async {
    final result = await _invokeMap(
      BridgeContractConstants.methodCancelOperation,
      <String, Object?>{
        'version': contractVersion,
        'jobId': jobId,
        'attemptId': attemptId,
      },
    );
    return CancelResult.fromMap(result);
  }

  Future<void> resumeQueue() async {
    await _invokeMap('resumeQueue', {'version': contractVersion});
  }

  Future<void> removeHistoryRecord(
    String attemptId, {
    bool deleteOutput = false,
  }) async {
    await _invokeMap('removeHistoryRecord', {
      'version': contractVersion,
      'attemptId': attemptId,
      'deleteOutput': deleteOutput,
    });
  }

  /// Returns the shared broadcast stream of [BridgeStreamEvent]s for this
  /// client, filtering out older [hostEpoch]s and duplicate/stale [revision]s.
  ///
  /// All observers of this client share a single underlying [EventChannel]
  /// subscription so listeners do not steal native events from each other.
  /// When all listeners cancel or the upstream stream ends, watermark state
  /// resets so the next listener receives a fresh initial snapshot.
  Stream<BridgeStreamEvent> watchEvents() {
    return _sharedEvents ??= _createSharedEventStream();
  }

  Stream<BridgeStreamEvent> _createSharedEventStream() {
    late final StreamController<BridgeStreamEvent> controller;
    controller = StreamController<BridgeStreamEvent>.broadcast(
      sync: true,
      onListen: () {
        if (_upstreamSub != null) {
          return;
        }
        _seenEpoch = null;
        _seenRevision = -1;
        _upstreamSub = _eventChannel.receiveBroadcastStream().listen(
          (dynamic raw) => _handleRawEvent(raw, controller),
          onError: (Object error, StackTrace stackTrace) {
            if (error is MissingPluginException) {
              controller.addError(
                BridgeRequestException(
                  code: BridgeContractConstants.errBridgeUnavailable,
                  message: error.message ?? 'Native bridge is unavailable.',
                ),
                stackTrace,
              );
              return;
            }
            controller.addError(error, stackTrace);
          },
          onDone: _resetEventStreamState,
        );
      },
      onCancel: () async {
        final sub = _upstreamSub;
        _resetEventStreamState();
        await sub?.cancel();
      },
    );
    return controller.stream;
  }

  void _resetEventStreamState() {
    _upstreamSub = null;
    _seenEpoch = null;
    _seenRevision = -1;
  }

  void _handleRawEvent(
    dynamic raw,
    StreamController<BridgeStreamEvent> controller,
  ) {
    if (raw is! Map<Object?, Object?>) {
      controller.addError(
        const FormatException('Bridge event payload must be a Map.'),
      );
      return;
    }
    try {
      final event = BridgeStreamEvent.fromMap(raw);
      if (_seenEpoch != null && event.hostEpoch < _seenEpoch!) {
        return;
      }
      if (event is BridgeSnapshotEvent) {
        if (_seenEpoch != null &&
            event.hostEpoch == _seenEpoch &&
            event.revision < _seenRevision) {
          return;
        }
        _seenEpoch = event.hostEpoch;
        _seenRevision = event.revision;
        controller.add(event);
        return;
      }
      if (event is BridgeDeltaEvent) {
        if (_seenEpoch != null &&
            event.hostEpoch == _seenEpoch &&
            event.revision <= _seenRevision) {
          return;
        }
        _seenEpoch = event.hostEpoch;
        _seenRevision = event.revision;
        controller.add(event);
      }
    } on FormatException catch (e, st) {
      controller.addError(e, st);
    }
  }

  Future<Map<Object?, Object?>> _invokeMap(
    String method,
    Map<String, Object?> arguments,
  ) async {
    try {
      final raw = await _methodChannel.invokeMethod<Object?>(method, arguments);
      if (raw is! Map<Object?, Object?>) {
        throw FormatException('Expected Map response for $method.');
      }
      return raw;
    } on MissingPluginException catch (e) {
      throw BridgeRequestException(
        code: BridgeContractConstants.errBridgeUnavailable,
        message: e.message ?? 'Native bridge is unavailable.',
      );
    } on PlatformException catch (e) {
      throw BridgeRequestException(
        code: e.code,
        message: e.message ?? 'Native bridge request failed.',
        details: e.details,
      );
    }
  }
}
