import 'dart:async';

import 'package:flutter/foundation.dart' show SynchronousFuture;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/playback/playback_client.dart';
import 'package:lrecconverter/features/playback/playback_models.dart';
import 'package:lrecconverter/features/playback/playback_screen.dart';

class _FakePlaybackClient implements PlaybackClient {
  final StreamController<PlaybackState> _controller =
      StreamController<PlaybackState>.broadcast();

  int _seq = 0;
  PlaybackCapabilities capabilities = const PlaybackCapabilities(
    enabled: true,
    supportsPreview: true,
    supportsOutput: true,
  );

  Object? openError;
  Object? playError;
  Object? seekError;
  Object? closeError;
  Completer<PlaybackCapabilities>? capabilitiesCompleter;
  Completer<void>? closeCompleter;
  final List<String> openedPreviews = <String>[];
  final List<String> openedOutputs = <String>[];
  final List<String> playedSessions = <String>[];
  final List<String> pausedSessions = <String>[];
  final List<String> replayedSessions = <String>[];
  final List<String> closedSessions = <String>[];
  final List<(String, int)> seeks = <(String, int)>[];

  void emit(PlaybackState state) {
    _controller.add(state);
  }

  void emitError(Object error) {
    _controller.addError(error);
  }

  Future<void> dispose() => _controller.close();

  @override
  String createSessionId() {
    _seq += 1;
    return 'fake_session_$_seq';
  }

  @override
  Future<PlaybackCapabilities> getCapabilities() async {
    if (capabilitiesCompleter != null) {
      return capabilitiesCompleter!.future;
    }
    return capabilities;
  }

  @override
  Future<void> openPreview({
    required String sessionId,
    required String sourceRef,
  }) async {
    openedPreviews.add('$sessionId:$sourceRef');
    if (openError != null) {
      throw openError!;
    }
  }

  @override
  Future<void> openOutput({
    required String sessionId,
    required String outputRef,
  }) async {
    openedOutputs.add('$sessionId:$outputRef');
    if (openError != null) {
      throw openError!;
    }
  }

  @override
  Future<void> play(String sessionId) async {
    playedSessions.add(sessionId);
    if (playError != null) {
      throw playError!;
    }
  }

  @override
  Future<void> pause(String sessionId) async {
    pausedSessions.add(sessionId);
  }

  @override
  Future<void> seek(String sessionId, int positionMs) async {
    seeks.add((sessionId, positionMs));
    if (seekError != null) {
      throw seekError!;
    }
  }

  @override
  Future<void> replay(String sessionId) async {
    replayedSessions.add(sessionId);
  }

  @override
  Future<void> close(String sessionId) async {
    closedSessions.add(sessionId);
    if (closeCompleter != null) {
      await closeCompleter!.future;
    }
    if (closeError != null) {
      throw closeError!;
    }
  }

  @override
  Stream<PlaybackState> eventsForSession(String sessionId) {
    return _controller.stream.where(
      (PlaybackState state) => state.sessionId == sessionId,
    );
  }
}

class _TestConversionL10nDelegate
    extends LocalizationsDelegate<ConversionL10n> {
  const _TestConversionL10nDelegate();

  @override
  bool isSupported(Locale locale) =>
      locale.languageCode == 'en' || locale.languageCode == 'ar';

  @override
  Future<ConversionL10n> load(Locale locale) =>
      SynchronousFuture<ConversionL10n>(ConversionL10n(locale));

  @override
  bool shouldReload(_TestConversionL10nDelegate old) => false;
}

Widget _wrapWithLocale(Locale locale, Widget child) {
  return MaterialApp(
    locale: locale,
    supportedLocales: const <Locale>[Locale('en'), Locale('ar')],
    localizationsDelegates: const <LocalizationsDelegate<dynamic>>[
      _TestConversionL10nDelegate(),
      GlobalMaterialLocalizations.delegate,
      GlobalWidgetsLocalizations.delegate,
      GlobalCupertinoLocalizations.delegate,
    ],
    home: Directionality(
      textDirection: locale.languageCode == 'ar'
          ? TextDirection.rtl
          : TextDirection.ltr,
      child: child,
    ),
  );
}

void main() {
  group('PlaybackScreen widget tests', () {
    late _FakePlaybackClient client;

    setUp(() {
      client = _FakePlaybackClient();
    });

    tearDown(() async {
      await client.dispose();
    });

    testWidgets('renders video Texture, aspect ratio, and controls', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:tone'),
            title: 'Tone Preview',
            client: client,
          ),
        ),
      );

      expect(
        find.byKey(const ValueKey<String>('playback_loading')),
        findsOneWidget,
      );
      expect(client.openedPreviews, <String>['fake_session_1:synthetic:tone']);

      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.video,
          textureId: 42,
          durationMs: 2000,
          positionMs: 0,
          videoWidth: 160,
          videoHeight: 120,
        ),
      );
      await tester.pump();

      final texture = tester.widget<Texture>(find.byType(Texture));
      expect(texture.textureId, 42);
      final aspectRatio = tester.widget<AspectRatio>(find.byType(AspectRatio));
      expect(aspectRatio.aspectRatio, closeTo(160 / 120, 0.001));

      await tester.tap(
        find.byKey(const ValueKey<String>('playback_play_pause')),
      );
      await tester.pump();
      expect(client.playedSessions, <String>['fake_session_1']);

      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.playing,
          mediaType: PlaybackMediaType.video,
          textureId: 42,
          durationMs: 2000,
          positionMs: 500,
          videoWidth: 160,
          videoHeight: 120,
        ),
      );
      await tester.pump();

      await tester.tap(
        find.byKey(const ValueKey<String>('playback_play_pause')),
      );
      await tester.pump();
      expect(client.pausedSessions, <String>['fake_session_1']);

      await tester.tap(
        find.byKey(const ValueKey<String>('playback_seek_forward_10s')),
      );
      await tester.pump();
      expect(client.seeks.last, ('fake_session_1', 2000));

      await tester.tap(
        find.byKey(const ValueKey<String>('playback_seek_back_10s')),
      );
      await tester.pump();
      expect(client.seeks.last, ('fake_session_1', 0));

      await tester.tap(find.byKey(const ValueKey<String>('playback_replay')));
      await tester.pump();
      expect(client.replayedSessions, <String>['fake_session_1']);
    });

    testWidgets('renders audio card for MP3 without Texture', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.output(
              'out_0123456789abcdef0123456789abcdef',
            ),
            title: 'Audio Output',
            client: client,
          ),
        ),
      );

      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.audio,
          textureId: null,
          durationMs: 15000,
          positionMs: 0,
        ),
      );
      await tester.pump();

      expect(
        find.byKey(const ValueKey<String>('playback_audio_card')),
        findsOneWidget,
      );
      expect(find.byType(Texture), findsNothing);
    });

    testWidgets('Arabic localization keeps timeline LTR inside RTL layout', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('ar'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:slow'),
            title: 'معاينة',
            client: client,
          ),
        ),
      );

      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.video,
          textureId: 7,
          durationMs: 2000,
          positionMs: 0,
          videoWidth: 160,
          videoHeight: 120,
        ),
      );
      await tester.pump();

      expect(find.text('تشغيل'), findsOneWidget);
      final sliderDirectionality = tester.widget<Directionality>(
        find
            .ancestor(
              of: find.byKey(const ValueKey<String>('playback_slider')),
              matching: find.byType(Directionality),
            )
            .first,
      );
      expect(sliderDirectionality.textDirection, TextDirection.ltr);
    });

    testWidgets('shows error and retries with a new session', (
      WidgetTester tester,
    ) async {
      client.openError = const PlaybackException(
        PlaybackErrorCode.outputUnavailable,
      );

      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.output(
              'out_0123456789abcdef0123456789abcdef',
            ),
            title: 'Output',
            client: client,
          ),
        ),
      );
      await tester.pump();

      expect(
        find.byKey(const ValueKey<String>('playback_error')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey<String>('playback_retry')),
        findsOneWidget,
      );

      client.openError = null;
      await tester.tap(find.byKey(const ValueKey<String>('playback_retry')));
      await tester.pump();
      await tester.pump();
      await tester.pump();

      expect(client.closedSessions, <String>['fake_session_1']);
      expect(client.openedOutputs.length, 2);
      expect(client.openedOutputs.last, startsWith('fake_session_2:'));
    });

    testWidgets('shows disabled state without retry when playback disabled', (
      WidgetTester tester,
    ) async {
      client.capabilities = const PlaybackCapabilities(
        enabled: false,
        supportsPreview: false,
        supportsOutput: false,
      );

      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:tone'),
            title: 'Preview',
            client: client,
          ),
        ),
      );
      await tester.pump();

      expect(
        find.byKey(const ValueKey<String>('playback_error')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey<String>('playback_retry')),
        findsNothing,
      );
    });

    testWidgets('dispose closes active session and ignores stale events', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:tone'),
            title: 'Preview',
            client: client,
          ),
        ),
      );

      // Emit event for a different session ID -> ignored.
      client.emit(
        const PlaybackState(
          sessionId: 'stale_session_999',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.video,
          textureId: 99,
          durationMs: 2000,
        ),
      );
      await tester.pump();
      expect(
        find.byKey(const ValueKey<String>('playback_loading')),
        findsOneWidget,
      );

      // Unmount during loading -> immediately closes fake_session_1.
      await tester.pumpWidget(const SizedBox.shrink());
      expect(client.closedSessions, <String>['fake_session_1']);

      // Emitting after dispose does not throw.
      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.playing,
        ),
      );
      await tester.pump();
    });

    testWidgets('after dispose releases matching ID and ignores stale state', (
      WidgetTester tester,
    ) async {
      final capsCompleter = Completer<PlaybackCapabilities>();
      client.capabilitiesCompleter = capsCompleter;
      client.closeError = MissingPluginException('missing');

      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:tone'),
            title: 'Preview',
            client: client,
          ),
        ),
      );

      expect(
        find.byKey(const ValueKey<String>('playback_loading')),
        findsOneWidget,
      );

      // Unmount before capabilities complete; close receives matching ID and
      // swallows MissingPluginException without throwing unhandled.
      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump();
      expect(client.closedSessions, <String>['fake_session_1']);

      // Late capabilities resolution and stale state/error emissions are ignored.
      capsCompleter.complete(client.capabilities);
      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.video,
          textureId: 12,
          durationMs: 2000,
        ),
      );
      client.emitError(
        const PlaybackException(PlaybackErrorCode.playbackFailed),
      );
      await tester.pump();

      expect(client.openedPreviews, isEmpty);
    });

    testWidgets('ready timeout transitions loading to retryable error', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        _wrapWithLocale(
          const Locale('en'),
          PlaybackScreen(
            target: const PlaybackTarget.preview('synthetic:tone'),
            title: 'Preview',
            client: client,
            readyTimeout: const Duration(milliseconds: 50),
          ),
        ),
      );

      expect(
        find.byKey(const ValueKey<String>('playback_loading')),
        findsOneWidget,
      );

      await tester.pump(const Duration(milliseconds: 60));
      await tester.pump();

      expect(
        find.byKey(const ValueKey<String>('playback_error')),
        findsOneWidget,
      );
      expect(
        find.byKey(const ValueKey<String>('playback_retry')),
        findsOneWidget,
      );
    });

    testWidgets(
      'retry double tap opens single new session and ignores stale responses',
      (WidgetTester tester) async {
        client.openError = const PlaybackException(
          PlaybackErrorCode.outputUnavailable,
        );

        await tester.pumpWidget(
          _wrapWithLocale(
            const Locale('en'),
            PlaybackScreen(
              target: const PlaybackTarget.output(
                'out_0123456789abcdef0123456789abcdef',
              ),
              title: 'Output',
              client: client,
            ),
          ),
        );
        await tester.pump();

        expect(
          find.byKey(const ValueKey<String>('playback_retry')),
          findsOneWidget,
        );

        final closeCompleter = Completer<void>();
        client.closeCompleter = closeCompleter;
        client.openError = null;

        await tester.tap(find.byKey(const ValueKey<String>('playback_retry')));
        await tester.tap(find.byKey(const ValueKey<String>('playback_retry')));
        await tester.pump();

        expect(client.closedSessions, <String>['fake_session_1']);

        // Stale stream error for old session does not override retry.
        client.emitError(
          const PlaybackException(PlaybackErrorCode.playbackFailed),
        );
        closeCompleter.complete();
        await tester.pump();
        await tester.pump();

        expect(client.openedOutputs.length, 2);
        expect(client.openedOutputs.last, startsWith('fake_session_2:'));
        expect(
          find.byKey(const ValueKey<String>('playback_loading')),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'relative seek failure shows readable feedback without breaking controls',
      (WidgetTester tester) async {
        await tester.pumpWidget(
          _wrapWithLocale(
            const Locale('en'),
            PlaybackScreen(
              target: const PlaybackTarget.preview('synthetic:tone'),
              title: 'Preview',
              client: client,
            ),
          ),
        );

        client.emit(
          const PlaybackState(
            sessionId: 'fake_session_1',
            status: PlaybackStatus.ready,
            mediaType: PlaybackMediaType.audio,
            durationMs: 5000,
            positionMs: 1000,
          ),
        );
        await tester.pump();

        client.seekError = const PlaybackException(
          PlaybackErrorCode.playbackFailed,
        );
        await tester.tap(
          find.byKey(const ValueKey<String>('playback_seek_forward_10s')),
        );
        await tester.pump();

        expect(find.byType(SnackBar), findsOneWidget);
        expect(find.text('Unable to play media.'), findsOneWidget);
        expect(
          find.byKey(const ValueKey<String>('playback_play_pause')),
          findsOneWidget,
        );
      },
    );

    testWidgets('renders safely under MediaQueryData(size: Size.zero)', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(
        MediaQuery(
          data: const MediaQueryData(size: Size.zero),
          child: _wrapWithLocale(
            const Locale('en'),
            PlaybackScreen(
              target: const PlaybackTarget.preview('synthetic:tone'),
              title: 'Preview',
              client: client,
            ),
          ),
        ),
      );
      await tester.pump();

      client.emit(
        const PlaybackState(
          sessionId: 'fake_session_1',
          status: PlaybackStatus.ready,
          mediaType: PlaybackMediaType.audio,
          durationMs: 2000,
          positionMs: 0,
        ),
      );
      await tester.pump();

      expect(tester.takeException(), isNull);
    });
  });
}
