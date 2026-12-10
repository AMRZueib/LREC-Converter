import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:lrecconverter/app/app.dart';
import 'package:lrecconverter/features/playback/playback_client.dart';
import 'package:lrecconverter/features/playback/playback_models.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

import 'fixtures/open_conversion_shell.dart';

Future<void> _pumpUntil(
  WidgetTester tester,
  bool Function() condition, {
  Duration timeout = const Duration(seconds: 20),
  Duration step = const Duration(milliseconds: 100),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (!condition()) {
    if (DateTime.now().isAfter(deadline)) {
      throw TimeoutException('Timed out waiting for condition', timeout);
    }
    await tester.pump(step);
  }
}

Future<void> _ensureVisibleAndTap(WidgetTester tester, Finder finder) async {
  await _pumpUntil(tester, () => finder.evaluate().isNotEmpty);
  await tester.ensureVisible(finder.first);
  await tester.pump(const Duration(milliseconds: 100));
  await _pumpUntil(tester, () => finder.hitTestable().evaluate().isNotEmpty);
  await tester.tap(finder.first);
  await tester.pump();
}

double _sliderValue(WidgetTester tester) {
  return tester.widget<Slider>(find.byType(Slider).first).value;
}

double _sliderMax(WidgetTester tester) {
  return tester.widget<Slider>(find.byType(Slider).first).max;
}

Future<void> _waitForSliderReady(WidgetTester tester) async {
  await _pumpUntil(
    tester,
    () => find.byType(Slider).evaluate().isNotEmpty && _sliderMax(tester) > 0,
  );
}

Future<void> _verifyPlaybackControls(
  WidgetTester tester, {
  required bool verifyReplay,
}) async {
  await _waitForSliderReady(tester);
  final max = _sliderMax(tester);
  final initialPos = _sliderValue(tester);

  // Play and verify numeric slider position advances.
  final playPauseFinder = find.byKey(
    const ValueKey<String>('playback_play_pause'),
  );
  await _ensureVisibleAndTap(tester, playPauseFinder);
  await _pumpUntil(
    tester,
    () =>
        find.byType(Slider).evaluate().isNotEmpty &&
        _sliderValue(tester) > initialPos,
    timeout: const Duration(seconds: 5),
  );

  // Pause and verify position holds within tolerance.
  await _ensureVisibleAndTap(tester, playPauseFinder);
  await tester.pump(const Duration(milliseconds: 150));
  final pausedPos = _sliderValue(tester);
  await tester.pump(const Duration(milliseconds: 500));
  final heldPos = _sliderValue(tester);
  expect((heldPos - pausedPos).abs(), lessThanOrEqualTo(max * 0.05));

  // Seek near midpoint of the short clip.
  final sliderFinder = find.byType(Slider).first;
  await tester.ensureVisible(sliderFinder);
  await tester.pump(const Duration(milliseconds: 100));
  await tester.tap(sliderFinder);
  await tester.pump();
  await _pumpUntil(
    tester,
    () =>
        find.byType(Slider).evaluate().isNotEmpty &&
        (_sliderValue(tester) - (max * 0.5)).abs() <= max * 0.2,
    timeout: const Duration(seconds: 5),
  );

  if (verifyReplay) {
    // Play toward the end and replay from the beginning.
    await _ensureVisibleAndTap(tester, playPauseFinder);
    await _pumpUntil(
      tester,
      () =>
          find.byType(Slider).evaluate().isNotEmpty &&
          _sliderValue(tester) >= max * 0.9,
      timeout: const Duration(seconds: 10),
    );
    await _ensureVisibleAndTap(
      tester,
      find.byKey(const ValueKey<String>('playback_replay')),
    );
    await _pumpUntil(
      tester,
      () =>
          find.byType(Slider).evaluate().isNotEmpty &&
          _sliderValue(tester) < max * 0.3,
      timeout: const Duration(seconds: 5),
    );
  }
}

void _popPlaybackRoute(WidgetTester tester) {
  final playbackElement = tester.element(
    find.byKey(const ValueKey<String>('playback_play_pause')).first,
  );
  Navigator.of(playbackElement).pop();
}

Future<String> _produceOutput({
  required NativeBridgeClient bridge,
  required String format,
}) async {
  final ts = DateTime.now().microsecondsSinceEpoch;
  final jobId = 'b06_job_${format}_$ts';
  final attemptId = 'b06_att_${format}_$ts';

  await bridge.enqueueConversion(
    jobId: jobId,
    attemptId: attemptId,
    sourceRef: 'synthetic:slow',
    destinationRef: 'synthetic:private',
    format: format,
  );

  final deadline = DateTime.now().add(const Duration(seconds: 30));
  while (DateTime.now().isBefore(deadline)) {
    final snapshot = await bridge.getSnapshot(
      jobId: jobId,
      attemptId: attemptId,
    );
    if (snapshot.attempts.isNotEmpty) {
      final attempt = snapshot.attempts.first;
      if (attempt.state == AttemptState.succeeded && attempt.result != null) {
        return attemptId;
      }
      if (attempt.state == AttemptState.failed ||
          attempt.state == AttemptState.cancelled) {
        throw StateError('Conversion failed for $format: ${attempt.state}');
      }
    }
    await Future<void>.delayed(const Duration(milliseconds: 150));
  }
  throw TimeoutException('Timed out waiting for $format conversion');
}

class _TerminalErrorWaiter {
  _TerminalErrorWaiter(MethodChannelPlaybackClient client, String sessionId) {
    _sub = client.eventsForSession(sessionId).listen((PlaybackState state) {
      final code = state.errorCode;
      if (code != null && !_completer.isCompleted) {
        _completer.complete(code);
      }
    });
  }

  final Completer<PlaybackErrorCode> _completer =
      Completer<PlaybackErrorCode>();
  late final StreamSubscription<PlaybackState> _sub;

  Future<PlaybackErrorCode> awaitCode({
    Duration timeout = const Duration(seconds: 10),
  }) {
    return _completer.future.timeout(timeout);
  }

  Future<void> cancel() => _sub.cancel();
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  group('Android real playback integration tests', () {
    testWidgets('synthetic preview plays video, seeks, replays, and cleans up', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(const ProviderScope(child: LrecConverterApp()));
      await openConversionShell(tester);

      final previewKey = find.byKey(
        const ValueKey<String>('preview_synthetic:tone'),
      );
      await _ensureVisibleAndTap(tester, previewKey);

      await _pumpUntil(
        tester,
        () => find
            .byKey(const ValueKey<String>('playback_play_pause'))
            .evaluate()
            .isNotEmpty,
      );

      // Rapid preview close/reopen to verify session cleanup under quick churn:
      // pop as soon as the newly pushed PlaybackScreen exists (during loading),
      // then wait for the route exit to finish and Home preview to be hit-testable.
      _popPlaybackRoute(tester);
      await _pumpUntil(
        tester,
        () =>
            find
                .byKey(const ValueKey<String>('playback_play_pause'))
                .evaluate()
                .isEmpty &&
            previewKey.hitTestable().evaluate().isNotEmpty,
      );
      await _ensureVisibleAndTap(tester, previewKey);

      await _pumpUntil(
        tester,
        () => find
            .byKey(const ValueKey<String>('playback_play_pause'))
            .evaluate()
            .isNotEmpty,
      );

      expect(find.byType(Texture), findsOneWidget);
      final aspect = tester.widget<AspectRatio>(find.byType(AspectRatio));
      expect(aspect.aspectRatio, closeTo(160 / 120, 0.05));

      await _verifyPlaybackControls(tester, verifyReplay: true);

      // Close route and verify cleanup completes.
      _popPlaybackRoute(tester);
      await tester.pump(const Duration(milliseconds: 300));
      await _pumpUntil(tester, () => previewKey.evaluate().isNotEmpty);
    });

    testWidgets('committed MP4 and MP3 outputs play, seek, and pause cleanly', (
      WidgetTester tester,
    ) async {
      await tester.pumpWidget(const ProviderScope(child: LrecConverterApp()));
      await openConversionShell(tester);
      await _pumpUntil(
        tester,
        () => find
            .byKey(const ValueKey<String>('nav_history'))
            .evaluate()
            .isNotEmpty,
      );

      final bridge = NativeBridgeClient();
      final mp4AttemptId = await _produceOutput(bridge: bridge, format: 'mp4');
      final mp3AttemptId = await _produceOutput(bridge: bridge, format: 'mp3');

      await _ensureVisibleAndTap(
        tester,
        find.byKey(const ValueKey<String>('nav_history')),
      );

      // 1. Committed MP4 output from History
      await _ensureVisibleAndTap(
        tester,
        find.byKey(ValueKey<String>('play_$mp4AttemptId')),
      );
      await _pumpUntil(
        tester,
        () => find
            .byKey(const ValueKey<String>('playback_play_pause'))
            .evaluate()
            .isNotEmpty,
      );
      expect(find.byType(Texture), findsOneWidget);
      await _verifyPlaybackControls(tester, verifyReplay: true);

      _popPlaybackRoute(tester);
      await tester.pump(const Duration(milliseconds: 300));

      // 2. Committed MP3 output from History
      await _ensureVisibleAndTap(
        tester,
        find.byKey(ValueKey<String>('play_$mp3AttemptId')),
      );
      await _pumpUntil(
        tester,
        () => find
            .byKey(const ValueKey<String>('playback_audio_card'))
            .evaluate()
            .isNotEmpty,
      );
      expect(find.byType(Texture), findsNothing);
      await _verifyPlaybackControls(tester, verifyReplay: false);

      _popPlaybackRoute(tester);
      await tester.pump(const Duration(milliseconds: 300));
    });

    testWidgets('forged outputRef and missingTrack fail safely', (
      WidgetTester tester,
    ) async {
      final client = MethodChannelPlaybackClient.instance;

      // 1. Malformed outputRef is rejected synchronously with INVALID_REQUEST.
      final malformedSession = client.createSessionId();
      try {
        await expectLater(
          () => client.openOutput(
            sessionId: malformedSession,
            outputRef: 'invalid://opaque-ref',
          ),
          throwsA(
            isA<PlaybackException>().having(
              (PlaybackException e) => e.code,
              'code',
              PlaybackErrorCode.invalidRequest,
            ),
          ),
        );
      } finally {
        await client.close(malformedSession);
      }

      // 2. Valid-looking but unknown outputRef opens with loading ack, then
      // raises EventChannel PlaybackState.errorCode outputUnavailable.
      final missingOutputSession = client.createSessionId();
      final missingOutputWaiter = _TerminalErrorWaiter(
        client,
        missingOutputSession,
      );
      try {
        await client.openOutput(
          sessionId: missingOutputSession,
          outputRef: 'out_00000000000000000000000000000000',
        );
        final eventCode = await missingOutputWaiter.awaitCode();
        expect(eventCode, PlaybackErrorCode.outputUnavailable);
      } finally {
        await missingOutputWaiter.cancel();
        await client.close(missingOutputSession);
      }

      // 3. missingTrack may fail synchronously or via EventChannel; accept
      // either only when it reports missingRequiredTrack.
      final missingTrackSession = client.createSessionId();
      final missingTrackWaiter = _TerminalErrorWaiter(
        client,
        missingTrackSession,
      );
      try {
        var failedSynchronously = false;
        try {
          await client.openPreview(
            sessionId: missingTrackSession,
            sourceRef: 'synthetic:missingTrack',
          );
        } on PlaybackException catch (e) {
          expect(e.code, PlaybackErrorCode.missingRequiredTrack);
          failedSynchronously = true;
        }

        if (!failedSynchronously) {
          final eventCode = await missingTrackWaiter.awaitCode();
          expect(eventCode, PlaybackErrorCode.missingRequiredTrack);
        }
      } finally {
        await missingTrackWaiter.cancel();
        await client.close(missingTrackSession);
      }
    });
  });
}
