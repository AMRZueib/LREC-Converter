import 'dart:async';

import 'package:flutter/services.dart';

import 'playback_models.dart';

/// Client interface for controlling in-app media playback.
///
/// Injectable in tests via [PlaybackScreen] and its static route helpers.
abstract class PlaybackClient {
  String createSessionId();

  Future<PlaybackCapabilities> getCapabilities();

  Future<void> openPreview({
    required String sessionId,
    required String sourceRef,
  });

  Future<void> openOutput({
    required String sessionId,
    required String outputRef,
  });

  Future<void> play(String sessionId);

  Future<void> pause(String sessionId);

  Future<void> seek(String sessionId, int positionMs);

  Future<void> replay(String sessionId);

  Future<void> close(String sessionId);

  Stream<PlaybackState> eventsForSession(String sessionId);
}

/// Default [PlaybackClient] backed by Android MethodChannel / EventChannel v1.
class MethodChannelPlaybackClient implements PlaybackClient {
  MethodChannelPlaybackClient._();

  static final MethodChannelPlaybackClient instance =
      MethodChannelPlaybackClient._();

  static const int _protocolVersion = 1;
  static const Duration _commandTimeout = Duration(seconds: 10);
  static const Duration _closeTimeout = Duration(seconds: 5);
  static const MethodChannel _methodChannel = MethodChannel(
    'com.example.lrecconverter/playback',
  );
  static const EventChannel _eventChannel = EventChannel(
    'com.example.lrecconverter/playback_events',
  );

  int _sessionCounter = 0;
  Stream<PlaybackState>? _broadcastEvents;

  @override
  String createSessionId() {
    _sessionCounter += 1;
    final micros = DateTime.now().microsecondsSinceEpoch.toRadixString(36);
    final seq = _sessionCounter.toRadixString(36);
    return 'pb_${micros}_$seq';
  }

  @override
  Future<PlaybackCapabilities> getCapabilities() async {
    try {
      final result = await _methodChannel
          .invokeMapMethod<Object?, Object?>(
            'getCapabilities',
            <String, Object?>{'version': _protocolVersion},
          )
          .timeout(_commandTimeout);
      if (result == null) {
        return const PlaybackCapabilities(
          enabled: false,
          supportsPreview: false,
          supportsOutput: false,
        );
      }
      return PlaybackCapabilities.fromMap(result);
    } on MissingPluginException catch (e) {
      throw PlaybackException(PlaybackErrorCode.playbackDisabled, e.message);
    } on PlatformException catch (e) {
      throw PlaybackException(PlaybackErrorCode.fromWire(e.code), e.message);
    } on TimeoutException catch (e) {
      throw PlaybackException(PlaybackErrorCode.playbackFailed, e.message);
    }
  }

  @override
  Future<void> openPreview({
    required String sessionId,
    required String sourceRef,
  }) async {
    await _invokeVoid('openPreview', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
      'sourceRef': sourceRef,
    });
  }

  @override
  Future<void> openOutput({
    required String sessionId,
    required String outputRef,
  }) async {
    await _invokeVoid('openOutput', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
      'outputRef': outputRef,
    });
  }

  @override
  Future<void> play(String sessionId) async {
    await _invokeVoid('play', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
    });
  }

  @override
  Future<void> pause(String sessionId) async {
    await _invokeVoid('pause', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
    });
  }

  @override
  Future<void> seek(String sessionId, int positionMs) async {
    await _invokeVoid('seek', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
      'positionMs': positionMs < 0 ? 0 : positionMs,
    });
  }

  @override
  Future<void> replay(String sessionId) async {
    await _invokeVoid('replay', <String, Object?>{
      'version': _protocolVersion,
      'sessionId': sessionId,
    });
  }

  @override
  Future<void> close(String sessionId) async {
    try {
      await _methodChannel
          .invokeMethod<Object?>('close', <String, Object?>{
            'version': _protocolVersion,
            'sessionId': sessionId,
          })
          .timeout(_closeTimeout);
    } on MissingPluginException {
      // Closing a session during dispose is best-effort.
    } on PlatformException {
      // Closing a session during dispose is best-effort.
    } on TimeoutException {
      // Closing a session during dispose is best-effort.
    }
  }

  @override
  Stream<PlaybackState> eventsForSession(String sessionId) {
    _broadcastEvents ??= _eventChannel
        .receiveBroadcastStream()
        .where((dynamic event) => event is Map)
        .map((dynamic event) => PlaybackState.fromMap(event as Map));
    return _broadcastEvents!.where(
      (PlaybackState state) => state.sessionId == sessionId,
    );
  }

  Future<void> _invokeVoid(
    String method,
    Map<String, Object?> arguments,
  ) async {
    try {
      await _methodChannel
          .invokeMethod<Object?>(method, arguments)
          .timeout(_commandTimeout);
    } on MissingPluginException catch (e) {
      throw PlaybackException(PlaybackErrorCode.playbackDisabled, e.message);
    } on PlatformException catch (e) {
      throw PlaybackException(PlaybackErrorCode.fromWire(e.code), e.message);
    } on TimeoutException catch (e) {
      throw PlaybackException(PlaybackErrorCode.playbackFailed, e.message);
    }
  }
}
