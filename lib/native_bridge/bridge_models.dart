/// Stable constants and typed models for the Batch 04 Android-Flutter bridge.
library;

class BridgeContractConstants {
  static const int contractVersion = 1;
  static const String methodChannelName =
      'com.example.lrecconverter/bridge/methods';
  static const String eventChannelName =
      'com.example.lrecconverter/bridge/events';

  // Method names
  static const String methodGetCapabilities = 'getCapabilities';
  static const String methodEnqueueConversion = 'enqueueConversion';
  static const String methodGetSnapshot = 'getSnapshot';
  static const String methodCancelOperation = 'cancelOperation';

  // Request error codes
  static const String errContractMismatch = 'CONTRACT_MISMATCH';
  static const String errInvalidRequest = 'INVALID_REQUEST';
  static const String errIdConflict = 'ID_CONFLICT';
  static const String errNotFound = 'NOT_FOUND';
  static const String errCapacityExceeded = 'CAPACITY_EXCEEDED';
  static const String errSyntheticDisabled = 'SYNTHETIC_DISABLED';
  static const String errBridgeUnavailable = 'BRIDGE_UNAVAILABLE';
  static const String errMissingRequiredTrack = 'MISSING_REQUIRED_TRACK';

  // Synthetic allowlist
  static const String sourceSyntheticTone = 'synthetic:tone';
  static const String sourceSyntheticSlow = 'synthetic:slow';
  static const String sourceSyntheticMissingTrack = 'synthetic:missingTrack';
  static const String destinationSyntheticPrivate = 'synthetic:private';

  static const String formatMp3 = 'mp3';
  static const String formatMp4 = 'mp4';
}

enum AttemptState {
  queued('queued', false),
  running('running', false),
  cancelling('cancelling', false),
  succeeded('succeeded', true),
  failed('failed', true),
  cancelled('cancelled', true);

  const AttemptState(this.wireName, this.isTerminal);

  final String wireName;
  final bool isTerminal;

  static AttemptState fromWire(Object? raw) {
    final value = _requireString(raw, 'state');
    for (final state in AttemptState.values) {
      if (state.wireName == value) {
        return state;
      }
    }
    throw FormatException('Unknown AttemptState: $value');
  }
}

class BridgeRequestException implements Exception {
  const BridgeRequestException({
    required this.code,
    required this.message,
    this.details,
  });

  final String code;
  final String message;
  final Object? details;

  @override
  String toString() => 'BridgeRequestException($code: $message)';
}

class AttemptError {
  const AttemptError({required this.code, required this.message, this.stage});

  final String code;
  final String message;
  final String? stage;

  factory AttemptError.fromMap(Map<Object?, Object?> map) {
    return AttemptError(
      code: _requireString(map['code'], 'error.code'),
      message: _requireString(map['message'], 'error.message'),
      stage: _optionalString(map['stage'], 'error.stage'),
    );
  }
}

class AttemptResult {
  const AttemptResult({
    required this.format,
    required this.durationMs,
    required this.sizeBytes,
    required this.outputRef,
  });

  final String format;
  final int durationMs;
  final int sizeBytes;
  final String outputRef;

  factory AttemptResult.fromMap(Map<Object?, Object?> map) {
    return AttemptResult(
      format: _requireString(map['format'], 'result.format'),
      durationMs: _requireInt(map['durationMs'], 'result.durationMs'),
      sizeBytes: _requireInt(map['sizeBytes'], 'result.sizeBytes'),
      outputRef: _requireString(map['outputRef'], 'result.outputRef'),
    );
  }
}

class AttemptSnapshot {
  const AttemptSnapshot({
    required this.jobId,
    required this.attemptId,
    required this.sourceRef,
    required this.destinationRef,
    required this.format,
    required this.state,
    required this.stage,
    required this.revision,
    required this.progress,
    required this.result,
    required this.error,
  });

  final String jobId;
  final String attemptId;
  final String sourceRef;
  final String destinationRef;
  final String format;
  final AttemptState state;
  final String stage;
  final int revision;
  final int? progress;
  final AttemptResult? result;
  final AttemptError? error;

  factory AttemptSnapshot.fromMap(Map<Object?, Object?> map) {
    final rawResult = map['result'];
    final rawError = map['error'];
    return AttemptSnapshot(
      jobId: _requireString(map['jobId'], 'jobId'),
      attemptId: _requireString(map['attemptId'], 'attemptId'),
      sourceRef: _requireString(map['sourceRef'], 'sourceRef'),
      destinationRef: _requireString(map['destinationRef'], 'destinationRef'),
      format: _requireString(map['format'], 'format'),
      state: AttemptState.fromWire(map['state']),
      stage: _requireString(map['stage'], 'stage'),
      revision: _requireInt(map['revision'], 'revision'),
      progress: _optionalInt(map['progress'], 'progress'),
      result: rawResult is Map<Object?, Object?>
          ? AttemptResult.fromMap(rawResult)
          : null,
      error: rawError is Map<Object?, Object?>
          ? AttemptError.fromMap(rawError)
          : null,
    );
  }
}

class BridgeCapabilities {
  const BridgeCapabilities({
    required this.contractVersion,
    required this.hostEpoch,
    required this.syntheticEnabled,
    required this.supportedFormats,
    required this.syntheticSources,
    required this.syntheticDestinations,
    required this.maxRetainedAttempts,
    required this.maxActiveAttempts,
    required this.features,
  });

  final int contractVersion;
  final int hostEpoch;
  final bool syntheticEnabled;
  final List<String> supportedFormats;
  final List<String> syntheticSources;
  final List<String> syntheticDestinations;
  final int maxRetainedAttempts;
  final int maxActiveAttempts;
  final Map<String, bool> features;

  factory BridgeCapabilities.fromMap(Map<Object?, Object?> map) {
    final rawFeatures = map['features'];
    final features = <String, bool>{};
    if (rawFeatures is Map<Object?, Object?>) {
      for (final entry in rawFeatures.entries) {
        if (entry.key is String && entry.value is bool) {
          features[entry.key as String] = entry.value as bool;
        }
      }
    }

    return BridgeCapabilities(
      contractVersion: _requireInt(map['contractVersion'], 'contractVersion'),
      hostEpoch: _requireInt(map['hostEpoch'], 'hostEpoch'),
      syntheticEnabled: _requireBool(
        map['syntheticEnabled'],
        'syntheticEnabled',
      ),
      supportedFormats: _requireStringList(
        map['supportedFormats'],
        'supportedFormats',
      ),
      syntheticSources: _requireStringList(
        map['syntheticSources'],
        'syntheticSources',
      ),
      syntheticDestinations: _requireStringList(
        map['syntheticDestinations'],
        'syntheticDestinations',
      ),
      maxRetainedAttempts: _requireInt(
        map['maxRetainedAttempts'],
        'maxRetainedAttempts',
      ),
      maxActiveAttempts: _requireInt(
        map['maxActiveAttempts'],
        'maxActiveAttempts',
      ),
      features: Map<String, bool>.unmodifiable(features),
    );
  }
}

class BridgeSnapshot {
  const BridgeSnapshot({
    required this.contractVersion,
    required this.hostEpoch,
    required this.revision,
    required this.attempts,
  });

  final int contractVersion;
  final int hostEpoch;
  final int revision;
  final List<AttemptSnapshot> attempts;

  factory BridgeSnapshot.fromMap(Map<Object?, Object?> map) {
    final rawAttempts = map['attempts'];
    if (rawAttempts is! List<Object?>) {
      throw const FormatException('Missing or invalid attempts list.');
    }
    final attempts = <AttemptSnapshot>[];
    for (final item in rawAttempts) {
      if (item is! Map<Object?, Object?>) {
        throw const FormatException('Invalid attempt entry in snapshot.');
      }
      attempts.add(AttemptSnapshot.fromMap(item));
    }
    return BridgeSnapshot(
      contractVersion: _requireInt(map['contractVersion'], 'contractVersion'),
      hostEpoch: _requireInt(map['hostEpoch'], 'hostEpoch'),
      revision: _requireInt(map['revision'], 'revision'),
      attempts: List<AttemptSnapshot>.unmodifiable(attempts),
    );
  }
}

class CancelResult {
  const CancelResult({
    required this.status,
    required this.tooLate,
    required this.attempt,
  });

  final String status;
  final bool tooLate;
  final AttemptSnapshot attempt;

  factory CancelResult.fromMap(Map<Object?, Object?> map) {
    final rawAttempt = map['attempt'];
    if (rawAttempt is! Map<Object?, Object?>) {
      throw const FormatException(
        'Missing or invalid attempt in cancel result.',
      );
    }
    return CancelResult(
      status: _requireString(map['status'], 'status'),
      tooLate: _requireBool(map['tooLate'], 'tooLate'),
      attempt: AttemptSnapshot.fromMap(rawAttempt),
    );
  }
}

sealed class BridgeStreamEvent {
  const BridgeStreamEvent({
    required this.contractVersion,
    required this.hostEpoch,
    required this.revision,
  });

  final int contractVersion;
  final int hostEpoch;
  final int revision;

  static BridgeStreamEvent fromMap(Map<Object?, Object?> map) {
    final type = _requireString(map['type'], 'type');
    if (type == 'snapshot') {
      final snapshot = BridgeSnapshot.fromMap(map);
      return BridgeSnapshotEvent(snapshot: snapshot);
    }
    if (type == 'delta') {
      final rawAttempt = map['attempt'];
      if (rawAttempt is! Map<Object?, Object?>) {
        throw const FormatException(
          'Missing or invalid attempt in delta event.',
        );
      }
      return BridgeDeltaEvent(
        contractVersion: _requireInt(map['contractVersion'], 'contractVersion'),
        hostEpoch: _requireInt(map['hostEpoch'], 'hostEpoch'),
        revision: _requireInt(map['revision'], 'revision'),
        attempt: AttemptSnapshot.fromMap(rawAttempt),
      );
    }
    throw FormatException('Unknown stream event type: $type');
  }
}

final class BridgeSnapshotEvent extends BridgeStreamEvent {
  BridgeSnapshotEvent({required this.snapshot})
    : super(
        contractVersion: snapshot.contractVersion,
        hostEpoch: snapshot.hostEpoch,
        revision: snapshot.revision,
      );

  final BridgeSnapshot snapshot;
}

final class BridgeDeltaEvent extends BridgeStreamEvent {
  const BridgeDeltaEvent({
    required super.contractVersion,
    required super.hostEpoch,
    required super.revision,
    required this.attempt,
  });

  final AttemptSnapshot attempt;
}

String _requireString(Object? value, String field) {
  if (value is String) return value;
  throw FormatException('Expected String for $field.');
}

String? _optionalString(Object? value, String field) {
  if (value == null) return null;
  return _requireString(value, field);
}

int _requireInt(Object? value, String field) {
  if (value is int) return value;
  if (value is num) return value.toInt();
  throw FormatException('Expected int for $field.');
}

int? _optionalInt(Object? value, String field) {
  if (value == null) return null;
  return _requireInt(value, field);
}

bool _requireBool(Object? value, String field) {
  if (value is bool) return value;
  throw FormatException('Expected bool for $field.');
}

List<String> _requireStringList(Object? value, String field) {
  if (value is! List<Object?>) {
    throw FormatException('Expected List for $field.');
  }
  return List<String>.unmodifiable(
    value.map((item) => _requireString(item, '$field[]')),
  );
}
