import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'playback_client.dart';
import 'playback_l10n.dart';
import 'playback_models.dart';

/// Target descriptor for [PlaybackScreen].
class PlaybackTarget {
  const PlaybackTarget.preview(this.ref) : isPreview = true;
  const PlaybackTarget.output(this.ref) : isPreview = false;

  final bool isPreview;
  final String ref;
}

/// In-app media player screen supporting synthetic MP4 previews and committed
/// MP4/MP3 outputs via [PlaybackClient].
class PlaybackScreen extends StatefulWidget {
  const PlaybackScreen({
    super.key,
    required this.target,
    required this.title,
    this.client,
    this.readyTimeout = defaultReadyTimeout,
  });

  static const Duration defaultReadyTimeout = Duration(seconds: 10);

  final PlaybackTarget target;
  final String title;
  final PlaybackClient? client;
  final Duration readyTimeout;

  static Future<void> openPreview(
    BuildContext context, {
    required String sourceRef,
    required String title,
    PlaybackClient? client,
  }) {
    return Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        builder: (_) => PlaybackScreen(
          target: PlaybackTarget.preview(sourceRef),
          title: title,
          client: client,
        ),
      ),
    );
  }

  static Future<void> openOutput(
    BuildContext context, {
    required String outputRef,
    required String title,
    PlaybackClient? client,
  }) {
    return Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        builder: (_) => PlaybackScreen(
          target: PlaybackTarget.output(outputRef),
          title: title,
          client: client,
        ),
      ),
    );
  }

  @override
  State<PlaybackScreen> createState() => _PlaybackScreenState();
}

class _PlaybackScreenState extends State<PlaybackScreen> {
  late final PlaybackClient _client;
  late String _sessionId;
  late PlaybackState _state;
  StreamSubscription<PlaybackState>? _subscription;
  Timer? _readyTimeoutTimer;
  int _sessionGeneration = 0;
  bool _retrying = false;
  bool _disposed = false;
  double? _scrubPositionMs;

  @override
  void initState() {
    super.initState();
    _client = widget.client ?? MethodChannelPlaybackClient.instance;
    _startSession();
  }

  bool _isActiveSession(String sessionId, int generation) {
    return !_disposed &&
        mounted &&
        sessionId == _sessionId &&
        generation == _sessionGeneration;
  }

  PlaybackErrorCode _mapErrorToCode(Object error) {
    if (error is PlaybackException) {
      return error.code;
    }
    if (error is MissingPluginException) {
      return PlaybackErrorCode.playbackDisabled;
    }
    if (error is PlatformException) {
      return PlaybackErrorCode.fromWire(error.code);
    }
    return PlaybackErrorCode.playbackFailed;
  }

  Future<void> _closeSessionSafely(String sessionId) async {
    try {
      await _client.close(sessionId);
    } catch (_) {
      // Closing a session during retry or dispose is best-effort.
    }
  }

  void _startSession() {
    _readyTimeoutTimer?.cancel();
    _readyTimeoutTimer = null;
    _subscription?.cancel();
    _subscription = null;

    _sessionGeneration += 1;
    final generation = _sessionGeneration;
    final sessionId = _client.createSessionId();
    _sessionId = sessionId;
    _state = PlaybackState(
      sessionId: sessionId,
      status: PlaybackStatus.loading,
    );
    _scrubPositionMs = null;

    _readyTimeoutTimer = Timer(widget.readyTimeout, () {
      if (!_isActiveSession(sessionId, generation)) return;
      if (_state.status != PlaybackStatus.loading) return;
      setState(() {
        _state = _state.copyWith(
          status: PlaybackStatus.error,
          errorCode: PlaybackErrorCode.playbackFailed,
        );
      });
    });

    _subscription = _client
        .eventsForSession(sessionId)
        .listen(
          (PlaybackState event) =>
              _onPlaybackEvent(event, sessionId, generation),
          onError: (Object error) =>
              _onPlaybackStreamError(error, sessionId, generation),
        );

    unawaited(_openMedia(sessionId, generation));
  }

  Future<void> _openMedia(String sessionId, int generation) async {
    try {
      final caps = await _client.getCapabilities();
      if (!_isActiveSession(sessionId, generation)) return;
      if (!caps.enabled) {
        _readyTimeoutTimer?.cancel();
        _readyTimeoutTimer = null;
        setState(() {
          _state = _state.copyWith(
            status: PlaybackStatus.disabled,
            errorCode: PlaybackErrorCode.playbackDisabled,
          );
        });
        return;
      }

      if (widget.target.isPreview) {
        await _client.openPreview(
          sessionId: sessionId,
          sourceRef: widget.target.ref,
        );
      } else {
        await _client.openOutput(
          sessionId: sessionId,
          outputRef: widget.target.ref,
        );
      }
    } catch (error) {
      if (!_isActiveSession(sessionId, generation)) return;
      _readyTimeoutTimer?.cancel();
      _readyTimeoutTimer = null;
      final code = _mapErrorToCode(error);
      setState(() {
        _state = _state.copyWith(
          status: code == PlaybackErrorCode.playbackDisabled
              ? PlaybackStatus.disabled
              : PlaybackStatus.error,
          errorCode: code,
        );
      });
    }
  }

  void _onPlaybackEvent(PlaybackState event, String sessionId, int generation) {
    if (!_isActiveSession(sessionId, generation)) return;
    if (event.sessionId != sessionId) return;
    if (event.status != PlaybackStatus.loading) {
      _readyTimeoutTimer?.cancel();
      _readyTimeoutTimer = null;
    }
    setState(() {
      _state = event;
    });
  }

  void _onPlaybackStreamError(Object error, String sessionId, int generation) {
    if (!_isActiveSession(sessionId, generation)) return;
    _readyTimeoutTimer?.cancel();
    _readyTimeoutTimer = null;
    final code = _mapErrorToCode(error);
    setState(() {
      _state = _state.copyWith(
        status: code == PlaybackErrorCode.playbackDisabled
            ? PlaybackStatus.disabled
            : PlaybackStatus.error,
        errorCode: code,
      );
    });
  }

  Future<void> _retry() async {
    if (_disposed || !mounted || _retrying) return;
    _retrying = true;
    _sessionGeneration += 1;
    final oldSessionId = _sessionId;
    _readyTimeoutTimer?.cancel();
    _readyTimeoutTimer = null;
    final oldSubscription = _subscription;
    _subscription = null;
    if (oldSubscription != null) {
      unawaited(oldSubscription.cancel());
    }
    await _closeSessionSafely(oldSessionId);
    if (_disposed || !mounted) {
      _retrying = false;
      return;
    }
    _retrying = false;
    setState(_startSession);
  }

  Future<void> _togglePlayPause() async {
    if (!_state.isPrepared) return;
    final sessionId = _sessionId;
    final generation = _sessionGeneration;
    try {
      if (_state.status == PlaybackStatus.playing) {
        await _client.pause(sessionId);
      } else {
        await _client.play(sessionId);
      }
    } catch (error) {
      if (!mounted || !_isActiveSession(sessionId, generation)) return;
      final code = _mapErrorToCode(error);
      setState(() {
        _state = _state.copyWith(
          status: code == PlaybackErrorCode.playbackDisabled
              ? PlaybackStatus.disabled
              : PlaybackStatus.error,
          errorCode: code,
        );
      });
    }
  }

  Future<void> _replay() async {
    if (!_state.isPrepared) return;
    final sessionId = _sessionId;
    final generation = _sessionGeneration;
    try {
      await _client.replay(sessionId);
    } catch (error) {
      if (!mounted || !_isActiveSession(sessionId, generation)) return;
      final code = _mapErrorToCode(error);
      setState(() {
        _state = _state.copyWith(
          status: code == PlaybackErrorCode.playbackDisabled
              ? PlaybackStatus.disabled
              : PlaybackStatus.error,
          errorCode: code,
        );
      });
    }
  }

  Future<void> _seekRelative(int deltaMs) async {
    if (!_state.isPrepared) return;
    final maxMs = math.max(0, _state.durationMs);
    final target = (_state.positionMs + deltaMs).clamp(0, maxMs);
    await _performSeek(target);
  }

  Future<void> _performSeek(int targetMs) async {
    final sessionId = _sessionId;
    final generation = _sessionGeneration;
    try {
      await _client.seek(sessionId, targetMs);
    } catch (error) {
      if (!mounted || !_isActiveSession(sessionId, generation)) return;
      final code = _mapErrorToCode(error);
      final l10n = PlaybackL10n.of(context);
      final messenger = ScaffoldMessenger.maybeOf(context);
      messenger?.hideCurrentSnackBar();
      messenger?.showSnackBar(
        SnackBar(
          content: Text(l10n.errorMessage(code)),
          behavior: SnackBarBehavior.floating,
        ),
      );
    }
  }

  Future<void> _openFullscreen(BuildContext context) async {
    final textureId = _state.textureId;
    if (textureId == null) return;
    await Navigator.of(context).push<void>(
      MaterialPageRoute<void>(
        fullscreenDialog: true,
        builder: (BuildContext fsContext) {
          final l10n = PlaybackL10n.of(fsContext);
          return Scaffold(
            backgroundColor: Colors.black,
            appBar: AppBar(
              backgroundColor: Colors.black54,
              foregroundColor: Colors.white,
              title: Text(l10n.isolate(widget.title)),
              leading: IconButton(
                key: const ValueKey<String>('playback_exit_fullscreen'),
                icon: const Icon(Icons.fullscreen_exit),
                tooltip: l10n.exitFullscreenLabel,
                onPressed: () => Navigator.of(fsContext).pop(),
              ),
            ),
            body: Center(
              child: AspectRatio(
                aspectRatio: _state.aspectRatio,
                child: Texture(textureId: textureId),
              ),
            ),
          );
        },
      ),
    );
  }

  @override
  void dispose() {
    _disposed = true;
    _sessionGeneration += 1;
    _readyTimeoutTimer?.cancel();
    _readyTimeoutTimer = null;
    unawaited(_subscription?.cancel());
    _subscription = null;
    unawaited(_closeSessionSafely(_sessionId));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = PlaybackL10n.of(context);
    return Scaffold(
      appBar: AppBar(
        title: Text(l10n.isolate(widget.title)),
        actions: [
          if (_state.isPrepared &&
              _state.mediaType == PlaybackMediaType.video &&
              _state.textureId != null)
            IconButton(
              key: const ValueKey<String>('playback_fullscreen'),
              icon: const Icon(Icons.fullscreen),
              tooltip: l10n.fullscreenLabel,
              onPressed: () => _openFullscreen(context),
            ),
        ],
      ),
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: _buildBody(context, l10n),
        ),
      ),
    );
  }

  Widget _buildBody(BuildContext context, PlaybackL10n l10n) {
    switch (_state.status) {
      case PlaybackStatus.loading:
        return Center(
          key: const ValueKey<String>('playback_loading'),
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const CircularProgressIndicator(),
                const SizedBox(height: 16),
                Text(l10n.loadingMedia),
              ],
            ),
          ),
        );
      case PlaybackStatus.disabled:
      case PlaybackStatus.error:
        final isDisabled =
            _state.status == PlaybackStatus.disabled ||
            _state.errorCode == PlaybackErrorCode.playbackDisabled;
        final canRetry =
            !isDisabled &&
            _state.errorCode != PlaybackErrorCode.missingRequiredTrack &&
            _state.errorCode != PlaybackErrorCode.invalidRequest;
        return Center(
          key: const ValueKey<String>('playback_error'),
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  isDisabled ? Icons.block : Icons.error_outline,
                  size: 48,
                  color: Theme.of(context).colorScheme.error,
                ),
                const SizedBox(height: 12),
                Text(
                  l10n.errorMessage(_state.errorCode),
                  textAlign: TextAlign.center,
                  style: Theme.of(context).textTheme.bodyLarge,
                ),
                if (canRetry) ...[
                  const SizedBox(height: 16),
                  FilledButton.icon(
                    key: const ValueKey<String>('playback_retry'),
                    onPressed: _retry,
                    icon: const Icon(Icons.refresh),
                    label: Text(l10n.retryLabel),
                  ),
                ],
              ],
            ),
          ),
        );
      case PlaybackStatus.closed:
        return Center(
          key: const ValueKey<String>('playback_empty'),
          child: Text(l10n.emptyStateLabel),
        );
      case PlaybackStatus.ready:
      case PlaybackStatus.playing:
      case PlaybackStatus.paused:
      case PlaybackStatus.completed:
        return LayoutBuilder(
          builder: (BuildContext context, BoxConstraints constraints) {
            if (constraints.maxHeight < 220) {
              return SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    ConstrainedBox(
                      constraints: BoxConstraints(
                        maxHeight: math.max(0, constraints.maxHeight * 0.5),
                      ),
                      child: Center(child: _buildMediaViewport(context, l10n)),
                    ),
                    const SizedBox(height: 16),
                    _buildTimeline(context, l10n),
                    const SizedBox(height: 12),
                    _buildControls(context, l10n),
                  ],
                ),
              );
            }
            return Column(
              children: [
                Expanded(
                  child: Center(child: _buildMediaViewport(context, l10n)),
                ),
                const SizedBox(height: 16),
                _buildTimeline(context, l10n),
                const SizedBox(height: 12),
                _buildControls(context, l10n),
              ],
            );
          },
        );
    }
  }

  Widget _buildMediaViewport(BuildContext context, PlaybackL10n l10n) {
    final textureId = _state.textureId;
    if (_state.mediaType == PlaybackMediaType.video && textureId != null) {
      return Container(
        key: const ValueKey<String>('playback_video_viewport'),
        decoration: BoxDecoration(
          color: Colors.black,
          borderRadius: BorderRadius.circular(12),
        ),
        clipBehavior: Clip.antiAlias,
        child: AspectRatio(
          aspectRatio: _state.aspectRatio,
          child: Texture(textureId: textureId),
        ),
      );
    }

    return FittedBox(
      fit: BoxFit.scaleDown,
      child: Card(
        key: const ValueKey<String>('playback_audio_card'),
        elevation: 1,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                Icons.audiotrack_rounded,
                size: 56,
                color: Theme.of(context).colorScheme.primary,
              ),
              const SizedBox(height: 12),
              Text(
                l10n.audioCardTitle,
                style: Theme.of(context).textTheme.titleMedium,
              ),
              const SizedBox(height: 4),
              Text(
                l10n.audioCardSubtitle,
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildTimeline(BuildContext context, PlaybackL10n l10n) {
    final durationMs = math.max(0, _state.durationMs);
    final sliderMax = math.max(1, durationMs).toDouble();
    final effectivePos = (_scrubPositionMs ?? _state.positionMs.toDouble())
        .clamp(0.0, sliderMax);

    return Directionality(
      textDirection: TextDirection.ltr,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Semantics(
            label: l10n.timelineLabel,
            child: Slider(
              key: const ValueKey<String>('playback_slider'),
              min: 0.0,
              max: sliderMax,
              value: effectivePos,
              onChanged: durationMs > 0
                  ? (double value) {
                      setState(() {
                        _scrubPositionMs = value;
                      });
                    }
                  : null,
              onChangeEnd: durationMs > 0
                  ? (double value) {
                      setState(() {
                        _scrubPositionMs = null;
                      });
                      unawaited(_performSeek(value.round()));
                    }
                  : null,
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Text(
                  l10n.formatDurationMs(effectivePos.round()),
                  key: const ValueKey<String>('playback_position_text'),
                  style: Theme.of(context).textTheme.labelMedium,
                ),
                Text(
                  l10n.formatDurationMs(durationMs),
                  key: const ValueKey<String>('playback_duration_text'),
                  style: Theme.of(context).textTheme.labelMedium,
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildControls(BuildContext context, PlaybackL10n l10n) {
    final isPlaying = _state.status == PlaybackStatus.playing;
    return Wrap(
      alignment: WrapAlignment.center,
      crossAxisAlignment: WrapCrossAlignment.center,
      spacing: 12,
      runSpacing: 8,
      children: [
        IconButton(
          key: const ValueKey<String>('playback_seek_back_10s'),
          tooltip: l10n.seekBackward10sLabel,
          icon: const Icon(Icons.replay_10),
          iconSize: 32,
          onPressed: () => _seekRelative(-10000),
        ),
        FilledButton.icon(
          key: const ValueKey<String>('playback_play_pause'),
          onPressed: _togglePlayPause,
          icon: Icon(isPlaying ? Icons.pause : Icons.play_arrow),
          label: Text(isPlaying ? l10n.pauseLabel : l10n.playLabel),
        ),
        IconButton(
          key: const ValueKey<String>('playback_seek_forward_10s'),
          tooltip: l10n.seekForward10sLabel,
          icon: const Icon(Icons.forward_10),
          iconSize: 32,
          onPressed: () => _seekRelative(10000),
        ),
        OutlinedButton.icon(
          key: const ValueKey<String>('playback_replay'),
          onPressed: _replay,
          icon: const Icon(Icons.replay),
          label: Text(l10n.replayLabel),
        ),
      ],
    );
  }
}
