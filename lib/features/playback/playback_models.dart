/// Playback lifecycle states emitted by the native playback engine.
enum PlaybackStatus {
  loading,
  ready,
  playing,
  paused,
  completed,
  error,
  disabled,
  closed;

  static PlaybackStatus fromWire(String? raw) {
    switch (raw) {
      case 'loading':
        return PlaybackStatus.loading;
      case 'ready':
        return PlaybackStatus.ready;
      case 'playing':
        return PlaybackStatus.playing;
      case 'paused':
        return PlaybackStatus.paused;
      case 'completed':
        return PlaybackStatus.completed;
      case 'error':
        return PlaybackStatus.error;
      case 'disabled':
        return PlaybackStatus.disabled;
      case 'closed':
      default:
        return PlaybackStatus.closed;
    }
  }
}

/// Media kind determined by native resolver or preview generator.
enum PlaybackMediaType {
  video,
  audio;

  static PlaybackMediaType? fromWire(String? raw) {
    switch (raw) {
      case 'video':
        return PlaybackMediaType.video;
      case 'audio':
        return PlaybackMediaType.audio;
      default:
        return null;
    }
  }
}

/// Safe, sanitized error codes exposed across the playback bridge.
enum PlaybackErrorCode {
  playbackDisabled,
  invalidRequest,
  outputUnavailable,
  missingRequiredTrack,
  previewFailed,
  playbackFailed;

  static PlaybackErrorCode fromWire(String? raw) {
    switch (raw) {
      case 'PLAYBACK_DISABLED':
        return PlaybackErrorCode.playbackDisabled;
      case 'INVALID_REQUEST':
        return PlaybackErrorCode.invalidRequest;
      case 'OUTPUT_UNAVAILABLE':
        return PlaybackErrorCode.outputUnavailable;
      case 'MISSING_REQUIRED_TRACK':
        return PlaybackErrorCode.missingRequiredTrack;
      case 'PREVIEW_FAILED':
        return PlaybackErrorCode.previewFailed;
      case 'PLAYBACK_FAILED':
      default:
        return PlaybackErrorCode.playbackFailed;
    }
  }
}

/// Typed exception raised by [PlaybackClient] operations.
class PlaybackException implements Exception {
  const PlaybackException(this.code, [this.message]);

  final PlaybackErrorCode code;
  final String? message;

  @override
  String toString() => 'PlaybackException(${code.name})';
}

/// Capabilities reported by the native playback plugin.
class PlaybackCapabilities {
  const PlaybackCapabilities({
    required this.enabled,
    required this.supportsPreview,
    required this.supportsOutput,
  });

  final bool enabled;
  final bool supportsPreview;
  final bool supportsOutput;

  factory PlaybackCapabilities.fromMap(Map<Object?, Object?> map) {
    return PlaybackCapabilities(
      enabled: map['enabled'] == true,
      supportsPreview: map['supportsPreview'] == true,
      supportsOutput: map['supportsOutput'] == true,
    );
  }
}

/// Immutable playback state snapshot for a single [sessionId].
class PlaybackState {
  const PlaybackState({
    required this.sessionId,
    required this.status,
    this.mediaType,
    this.textureId,
    this.durationMs = 0,
    this.positionMs = 0,
    this.videoWidth = 0,
    this.videoHeight = 0,
    this.errorCode,
  });

  final String sessionId;
  final PlaybackStatus status;
  final PlaybackMediaType? mediaType;
  final int? textureId;
  final int durationMs;
  final int positionMs;
  final int videoWidth;
  final int videoHeight;
  final PlaybackErrorCode? errorCode;

  bool get isPrepared =>
      status == PlaybackStatus.ready ||
      status == PlaybackStatus.playing ||
      status == PlaybackStatus.paused ||
      status == PlaybackStatus.completed;

  double get aspectRatio =>
      (videoWidth > 0 && videoHeight > 0) ? videoWidth / videoHeight : 16 / 9;

  factory PlaybackState.fromMap(Map<Object?, Object?> map) {
    final rawError = map['errorCode'] as String?;
    return PlaybackState(
      sessionId: (map['sessionId'] as String?) ?? '',
      status: PlaybackStatus.fromWire(map['state'] as String?),
      mediaType: PlaybackMediaType.fromWire(map['mediaType'] as String?),
      textureId: (map['textureId'] as num?)?.toInt(),
      durationMs: ((map['durationMs'] as num?)?.toInt() ?? 0).clamp(0, 1 << 30),
      positionMs: ((map['positionMs'] as num?)?.toInt() ?? 0).clamp(0, 1 << 30),
      videoWidth: ((map['videoWidth'] as num?)?.toInt() ?? 0).clamp(0, 16384),
      videoHeight: ((map['videoHeight'] as num?)?.toInt() ?? 0).clamp(0, 16384),
      errorCode: rawError == null ? null : PlaybackErrorCode.fromWire(rawError),
    );
  }

  PlaybackState copyWith({
    PlaybackStatus? status,
    PlaybackMediaType? mediaType,
    int? textureId,
    int? durationMs,
    int? positionMs,
    int? videoWidth,
    int? videoHeight,
    PlaybackErrorCode? errorCode,
    bool clearError = false,
  }) {
    return PlaybackState(
      sessionId: sessionId,
      status: status ?? this.status,
      mediaType: mediaType ?? this.mediaType,
      textureId: textureId ?? this.textureId,
      durationMs: durationMs ?? this.durationMs,
      positionMs: positionMs ?? this.positionMs,
      videoWidth: videoWidth ?? this.videoWidth,
      videoHeight: videoHeight ?? this.videoHeight,
      errorCode: clearError ? null : (errorCode ?? this.errorCode),
    );
  }
}
