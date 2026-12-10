import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

const Duration _commandTimeout = Duration(seconds: 10);
const Duration _jobTerminalTimeout = Duration(seconds: 30);
const Duration _runningStageTimeout = Duration(seconds: 15);
const Duration _boundedPollInterval = Duration(milliseconds: 15);
const int _declaredToneDurationMs = 500;
const String _timingMethodology = 'polling_15ms';

class _IdGenerator {
  _IdGenerator()
    : _runTag = DateTime.now().microsecondsSinceEpoch.toRadixString(36);

  final String _runTag;
  int _counter = 0;

  String nextId(String prefix) {
    _counter += 1;
    final id = 'b07_${prefix}_${_runTag}_$_counter';
    if (id.length > 64) {
      throw StateError('Generated ID exceeds 64 chars: ${id.length}');
    }
    return id;
  }
}

bool _isEncodingStageOrProgress(AttemptSnapshot snapshot) {
  if (snapshot.state != AttemptState.running) {
    return false;
  }
  if (snapshot.stage.toLowerCase().contains('encoding')) {
    return true;
  }
  final progress = snapshot.progress;
  return progress != null && progress > 0;
}

int? _tryReadProcessRssBytes() {
  try {
    final rss = ProcessInfo.currentRss;
    return rss > 0 ? rss : null;
  } catch (_) {
    return null;
  }
}

double _elapsedMs(Stopwatch sw) =>
    double.parse((sw.elapsedMicroseconds / 1000.0).toStringAsFixed(3));

/// Polls [NativeBridgeClient.getSnapshot] every [_boundedPollInterval] until
/// [predicate] matches the target [AttemptSnapshot] or [timeout] expires.
Future<AttemptSnapshot> _awaitCondition({
  required NativeBridgeClient client,
  required String jobId,
  required String attemptId,
  required bool Function(AttemptSnapshot snapshot) predicate,
  required Duration timeout,
  AttemptSnapshot? initialSnapshot,
}) async {
  if (initialSnapshot != null &&
      initialSnapshot.jobId == jobId &&
      initialSnapshot.attemptId == attemptId &&
      predicate(initialSnapshot)) {
    return initialSnapshot;
  }

  final deadline = Stopwatch()..start();
  while (deadline.elapsed < timeout) {
    try {
      final bridgeSnap = await client
          .getSnapshot(jobId: jobId, attemptId: attemptId)
          .timeout(_commandTimeout);
      for (final attempt in bridgeSnap.attempts) {
        if (attempt.jobId == jobId &&
            attempt.attemptId == attemptId &&
            predicate(attempt)) {
          return attempt;
        }
      }
    } catch (_) {
      // Ignore transient poll errors until the overall timeout expires.
    }
    await Future<void>.delayed(_boundedPollInterval);
  }

  throw TimeoutException(
    'Timed out waiting for condition on $jobId/$attemptId',
    timeout,
  );
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('Batch 07 synthetic conversion and cancellation measurements', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(
      const Directionality(
        textDirection: TextDirection.ltr,
        child: SizedBox.shrink(),
      ),
    );

    final client = NativeBridgeClient();
    final ids = _IdGenerator();

    await client.getCapabilities().timeout(_commandTimeout);

    final mp4Runs = <Map<String, Object?>>[];
    final mp3Runs = <Map<String, Object?>>[];

    for (final format in const <String>['mp4', 'mp3']) {
      final targetList = format == 'mp4' ? mp4Runs : mp3Runs;
      for (var i = 0; i < 3; i++) {
        final jobId = ids.nextId('${format}_job');
        final attemptId = ids.nextId('${format}_att');
        final stopwatch = Stopwatch()..start();

        await client
            .enqueueConversion(
              jobId: jobId,
              attemptId: attemptId,
              sourceRef: 'synthetic:tone',
              destinationRef: 'synthetic:private',
              format: format,
            )
            .timeout(_commandTimeout);

        final snapshot = await _awaitCondition(
          client: client,
          jobId: jobId,
          attemptId: attemptId,
          predicate: (snap) => snap.state.isTerminal,
          timeout: _jobTerminalTimeout,
        );
        stopwatch.stop();

        expect(
          snapshot.state,
          AttemptState.succeeded,
          reason: 'Expected $format job to succeed, got ${snapshot.state}',
        );
        expect(snapshot.state.isTerminal, isTrue);

        final result = snapshot.result;
        expect(result, isNotNull, reason: 'Missing result for $format run');
        expect(result!.sizeBytes, greaterThan(0));
        expect(result.outputRef, isNotEmpty);
        expect(result.durationMs, greaterThan(0));

        final elapsedMs = _elapsedMs(stopwatch);
        final ratio = double.parse(
          (elapsedMs / _declaredToneDurationMs).toStringAsFixed(4),
        );

        targetList.add(<String, Object?>{
          'format': format,
          'state': snapshot.state.name,
          'elapsedMs': elapsedMs,
          'timingMethodology': _timingMethodology,
          'pollIntervalMs': _boundedPollInterval.inMilliseconds,
          'declaredDurationMs': _declaredToneDurationMs,
          'ratioToDeclaredDuration': ratio,
          'sizeBytes': result.sizeBytes,
          'durationMs': result.durationMs,
        });
      }
    }

    // Synthetic slow MP4 cancellation measurement.
    final cancelJobId = ids.nextId('slow_job');
    final cancelAttemptId = ids.nextId('slow_att');

    await client
        .enqueueConversion(
          jobId: cancelJobId,
          attemptId: cancelAttemptId,
          sourceRef: 'synthetic:slow',
          destinationRef: 'synthetic:private',
          format: 'mp4',
        )
        .timeout(_commandTimeout);

    final runningSnapshot = await _awaitCondition(
      client: client,
      jobId: cancelJobId,
      attemptId: cancelAttemptId,
      predicate: (snap) =>
          snap.state.isTerminal || _isEncodingStageOrProgress(snap),
      timeout: _runningStageTimeout,
    );

    expect(
      runningSnapshot.state,
      AttemptState.running,
      reason: 'Expected synthetic:slow MP4 to reach running before cancel',
    );
    expect(
      _isEncodingStageOrProgress(runningSnapshot),
      isTrue,
      reason: 'Expected encoding stage or progress > 0 before cancel',
    );

    final cancelTotalSw = Stopwatch()..start();
    final cancelRttSw = Stopwatch()..start();
    final cancelResult = await client
        .cancelOperation(jobId: cancelJobId, attemptId: cancelAttemptId)
        .timeout(_commandTimeout);
    cancelRttSw.stop();

    expect(
      cancelResult.tooLate,
      isFalse,
      reason: 'Expected synthetic:slow MP4 to be cancellable',
    );

    final cancelledSnapshot = await _awaitCondition(
      client: client,
      jobId: cancelJobId,
      attemptId: cancelAttemptId,
      initialSnapshot: cancelResult.attempt,
      predicate: (snap) => snap.state.isTerminal,
      timeout: _jobTerminalTimeout,
    );
    cancelTotalSw.stop();

    expect(cancelledSnapshot.state, AttemptState.cancelled);
    expect(cancelledSnapshot.state.isTerminal, isTrue);
    expect(cancelledSnapshot.result, isNull);

    final metrics = <String, Object?>{
      'mp4': mp4Runs,
      'mp3': mp3Runs,
      'cancellation': <String, Object?>{
        'format': 'mp4',
        'sourceRef': 'synthetic:slow',
        'tooLate': cancelResult.tooLate,
        'state': cancelledSnapshot.state.name,
        'cancelRttMs': _elapsedMs(cancelRttSw),
        'cancelToTerminalMs': _elapsedMs(cancelTotalSw),
        'timingMethodology': _timingMethodology,
        'pollIntervalMs': _boundedPollInterval.inMilliseconds,
        'hasResult': cancelledSnapshot.result != null,
      },
    };

    final rssBytes = _tryReadProcessRssBytes();
    if (rssBytes != null) {
      metrics['processRssBytes'] = rssBytes;
    }

    // ignore: avoid_print
    print('LREC_B07_METRICS ${jsonEncode(metrics)}');
  });
}
