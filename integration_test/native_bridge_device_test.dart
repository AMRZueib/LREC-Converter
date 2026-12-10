import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'package:lrecconverter/native_bridge/native_bridge.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  final client = NativeBridgeClient();
  final runPrefix = DateTime.now().microsecondsSinceEpoch.toString();
  var counter = 0;

  String nextId(String label) {
    counter += 1;
    return '${label}_${runPrefix}_$counter';
  }

  Future<BridgeSnapshotEvent> waitForInitialSnapshot(
    Stream<BridgeStreamEvent> stream, {
    Duration timeout = const Duration(seconds: 10),
  }) async {
    final completer = Completer<BridgeSnapshotEvent>();
    late final StreamSubscription<BridgeStreamEvent> sub;

    sub = stream.listen(
      (event) {
        if (event is BridgeSnapshotEvent && !completer.isCompleted) {
          completer.complete(event);
        }
      },
      onError: (Object e, StackTrace st) {
        if (!completer.isCompleted) {
          completer.completeError(e, st);
        }
      },
    );

    try {
      return await completer.future.timeout(timeout);
    } finally {
      await sub.cancel();
    }
  }

  Future<AttemptSnapshot> collectAttemptUntilTerminal(
    Stream<BridgeStreamEvent> stream,
    String attemptId, {
    Duration timeout = const Duration(seconds: 25),
  }) async {
    final completer = Completer<AttemptSnapshot>();
    int? lastProgress;
    late final StreamSubscription<BridgeStreamEvent> sub;

    void handleAttempt(AttemptSnapshot attempt) {
      if (attempt.attemptId != attemptId || completer.isCompleted) {
        return;
      }
      final progress = attempt.progress;
      if (progress != null) {
        if (progress < 0 || progress > 100) {
          completer.completeError(
            StateError('Out-of-range progress $progress for $attemptId'),
          );
          return;
        }
        if (lastProgress != null && progress < lastProgress!) {
          completer.completeError(
            StateError(
              'Non-monotonic progress $progress < $lastProgress for $attemptId',
            ),
          );
          return;
        }
        if (attempt.state != AttemptState.succeeded && progress == 100) {
          completer.completeError(
            StateError(
              'Progress reached 100 in non-succeeded state ${attempt.state}',
            ),
          );
          return;
        }
        lastProgress = progress;
      }
      if (attempt.state.isTerminal) {
        completer.complete(attempt);
      }
    }

    sub = stream.listen(
      (event) {
        if (event is BridgeSnapshotEvent) {
          for (final a in event.snapshot.attempts) {
            handleAttempt(a);
          }
        } else if (event is BridgeDeltaEvent) {
          handleAttempt(event.attempt);
        }
      },
      onError: (Object e, StackTrace st) {
        if (!completer.isCompleted) {
          completer.completeError(e, st);
        }
      },
    );

    try {
      return await completer.future.timeout(timeout);
    } finally {
      await sub.cancel();
    }
  }

  Future<AttemptSnapshot> waitForAttemptState(
    Stream<BridgeStreamEvent> stream,
    String attemptId,
    bool Function(AttemptSnapshot) predicate, {
    Duration timeout = const Duration(seconds: 25),
  }) async {
    final completer = Completer<AttemptSnapshot>();
    late final StreamSubscription<BridgeStreamEvent> sub;

    sub = stream.listen(
      (event) {
        if (event is BridgeSnapshotEvent) {
          for (final a in event.snapshot.attempts) {
            if (a.attemptId == attemptId &&
                predicate(a) &&
                !completer.isCompleted) {
              completer.complete(a);
            }
          }
        } else if (event is BridgeDeltaEvent) {
          if (event.attempt.attemptId == attemptId &&
              predicate(event.attempt) &&
              !completer.isCompleted) {
            completer.complete(event.attempt);
          }
        }
      },
      onError: (Object e, StackTrace st) {
        if (!completer.isCompleted) {
          completer.completeError(e, st);
        }
      },
    );

    try {
      return await completer.future.timeout(timeout);
    } finally {
      await sub.cancel();
    }
  }

  testWidgets('getCapabilities reports honest debuggable Batch 04 subset', (
    WidgetTester tester,
  ) async {
    final caps = await client.getCapabilities().timeout(
      const Duration(seconds: 10),
    );
    expect(caps.contractVersion, 1);
    expect(caps.syntheticEnabled, isTrue);
    expect(caps.supportedFormats, containsAll(<String>['mp3', 'mp4']));
    expect(caps.features['restartPersistence'], isTrue);
    expect(caps.features['backgroundService'], isTrue);
    expect(caps.features['saf'], isTrue);
  });

  testWidgets(
    'real MP3 synthetic:tone conversion succeeds with opaque result',
    (WidgetTester tester) async {
      final jobId = nextId('job_mp3');
      final attemptId = nextId('att_mp3');
      final events = client.watchEvents();

      final initial = await waitForInitialSnapshot(events);
      expect(initial, isA<BridgeSnapshotEvent>());

      final terminalFuture = collectAttemptUntilTerminal(events, attemptId);

      final enqueued = await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticTone,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp3,
          )
          .timeout(const Duration(seconds: 10));
      expect(enqueued.attemptId, attemptId);

      final terminal = await terminalFuture;
      expect(terminal.state, AttemptState.succeeded);
      expect(terminal.progress, 100);
      expect(terminal.result, isNotNull);
      expect(terminal.result!.format, 'mp3');
      expect(terminal.result!.sizeBytes, greaterThan(0));
      expect(terminal.result!.durationMs, greaterThan(0));
      expect(terminal.result!.outputRef, isNotEmpty);
      expect(terminal.result!.outputRef.contains('/'), isFalse);
      expect(terminal.result!.outputRef.contains('\\'), isFalse);
    },
  );

  testWidgets(
    'real MP4 synthetic:tone conversion succeeds with positive size and duration',
    (WidgetTester tester) async {
      final jobId = nextId('job_mp4');
      final attemptId = nextId('att_mp4');
      final events = client.watchEvents();

      final terminalFuture = collectAttemptUntilTerminal(events, attemptId);

      await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticTone,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp4,
          )
          .timeout(const Duration(seconds: 10));

      final terminal = await terminalFuture;
      expect(terminal.state, AttemptState.succeeded);
      expect(terminal.progress, 100);
      expect(terminal.result, isNotNull);
      expect(terminal.result!.format, 'mp4');
      expect(terminal.result!.sizeBytes, greaterThan(0));
      expect(terminal.result!.durationMs, greaterThan(0));
      expect(terminal.result!.outputRef, isNotEmpty);
    },
  );

  testWidgets(
    'duplicate enqueue is idempotent and conflicting enqueue throws ID_CONFLICT',
    (WidgetTester tester) async {
      final jobId = nextId('job_dup');
      final attemptId = nextId('att_dup');

      final first = await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticTone,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp3,
          )
          .timeout(const Duration(seconds: 10));

      final dup = await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticTone,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp3,
          )
          .timeout(const Duration(seconds: 10));
      expect(dup.attemptId, first.attemptId);

      await expectLater(
        client
            .enqueueConversion(
              jobId: jobId,
              attemptId: attemptId,
              sourceRef: BridgeContractConstants.sourceSyntheticTone,
              destinationRef:
                  BridgeContractConstants.destinationSyntheticPrivate,
              format: BridgeContractConstants.formatMp4,
            )
            .timeout(const Duration(seconds: 10)),
        throwsA(
          isA<BridgeRequestException>().having(
            (e) => e.code,
            'code',
            BridgeContractConstants.errIdConflict,
          ),
        ),
      );
    },
  );

  testWidgets(
    'running cancellation on synthetic:slow transitions to cancelled',
    (WidgetTester tester) async {
      final jobId = nextId('job_slow');
      final attemptId = nextId('att_slow');
      final events = client.watchEvents();

      final runningFuture = waitForAttemptState(
        events,
        attemptId,
        (a) =>
            a.state == AttemptState.running &&
            (a.stage == 'encoding' || (a.progress != null && a.progress! > 0)),
      );
      final terminalFuture = collectAttemptUntilTerminal(events, attemptId);

      await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticSlow,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp4,
          )
          .timeout(const Duration(seconds: 10));

      await runningFuture;

      final cancelResp = await client
          .cancelOperation(jobId: jobId, attemptId: attemptId)
          .timeout(const Duration(seconds: 10));
      expect(cancelResp.tooLate, isFalse);

      final terminal = await terminalFuture;
      expect(terminal.state, AttemptState.cancelled);
    },
  );

  testWidgets('synthetic:missingTrack fails with MISSING_REQUIRED_TRACK', (
    WidgetTester tester,
  ) async {
    final jobId = nextId('job_fail');
    final attemptId = nextId('att_fail');
    final events = client.watchEvents();

    final terminalFuture = collectAttemptUntilTerminal(events, attemptId);

    await client
        .enqueueConversion(
          jobId: jobId,
          attemptId: attemptId,
          sourceRef: BridgeContractConstants.sourceSyntheticMissingTrack,
          destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
          format: BridgeContractConstants.formatMp4,
        )
        .timeout(const Duration(seconds: 10));

    final terminal = await terminalFuture;
    expect(terminal.state, AttemptState.failed);
    expect(
      terminal.error?.code,
      BridgeContractConstants.errMissingRequiredTrack,
    );
  });

  testWidgets(
    'rejects invalid requests and contract mismatch with typed PlatformException',
    (WidgetTester tester) async {
      await expectLater(
        client
            .enqueueConversion(
              jobId: nextId('job_bad'),
              attemptId: nextId('att_bad'),
              sourceRef: '../secret.mp3',
              destinationRef:
                  BridgeContractConstants.destinationSyntheticPrivate,
              format: BridgeContractConstants.formatMp3,
            )
            .timeout(const Duration(seconds: 10)),
        throwsA(
          isA<BridgeRequestException>().having(
            (e) => e.code,
            'code',
            BridgeContractConstants.errInvalidRequest,
          ),
        ),
      );

      final badVersionClient = NativeBridgeClient(contractVersion: 999);
      await expectLater(
        badVersionClient.getCapabilities().timeout(const Duration(seconds: 10)),
        throwsA(
          isA<BridgeRequestException>().having(
            (e) => e.code,
            'code',
            BridgeContractConstants.errContractMismatch,
          ),
        ),
      );
    },
  );

  testWidgets(
    'relisten receives authoritative initial snapshot including prior terminal attempt',
    (WidgetTester tester) async {
      final jobId = nextId('job_relisten');
      final attemptId = nextId('att_relisten');
      final events = client.watchEvents();

      final terminalFuture = collectAttemptUntilTerminal(events, attemptId);

      await client
          .enqueueConversion(
            jobId: jobId,
            attemptId: attemptId,
            sourceRef: BridgeContractConstants.sourceSyntheticTone,
            destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
            format: BridgeContractConstants.formatMp3,
          )
          .timeout(const Duration(seconds: 10));

      final terminal = await terminalFuture;
      expect(terminal.state, AttemptState.succeeded);

      // Re-subscribe after previous subscription was cancelled and verify
      // the fresh initial snapshot includes the prior terminal attempt.
      final firstRelisten = await waitForInitialSnapshot(events);
      expect(
        firstRelisten.snapshot.attempts.any(
          (a) => a.attemptId == attemptId && a.state == AttemptState.succeeded,
        ),
        isTrue,
      );

      // Re-subscribe a second time to confirm clean cancel/relisten lifecycle.
      final secondRelisten = await waitForInitialSnapshot(events);
      expect(
        secondRelisten.snapshot.attempts.any(
          (a) => a.attemptId == attemptId && a.state == AttemptState.succeeded,
        ),
        isTrue,
      );
    },
  );
}
