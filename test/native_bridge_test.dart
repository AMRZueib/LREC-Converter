import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:lrecconverter/native_bridge/native_bridge.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const methodChannel = MethodChannel(
    BridgeContractConstants.methodChannelName,
  );
  const eventChannel = EventChannel(BridgeContractConstants.eventChannelName);
  const codec = StandardMethodCodec();

  late NativeBridgeClient client;

  setUp(() {
    client = NativeBridgeClient(
      methodChannel: methodChannel,
      eventChannel: eventChannel,
    );
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(methodChannel, null);
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMessageHandler(eventChannel.name, null);
  });

  test('getCapabilities parses typed response', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(methodChannel, (MethodCall call) async {
          expect(call.method, BridgeContractConstants.methodGetCapabilities);
          expect(call.arguments, <String, Object?>{'version': 1});
          return <String, Object?>{
            'contractVersion': 1,
            'hostEpoch': 42,
            'syntheticEnabled': true,
            'supportedFormats': <String>['mp3', 'mp4'],
            'syntheticSources': <String>['synthetic:tone', 'synthetic:slow'],
            'syntheticDestinations': <String>['synthetic:private'],
            'maxRetainedAttempts': 32,
            'maxActiveAttempts': 1,
            'features': <String, bool>{
              'syntheticConversion': true,
              'restartPersistence': false,
            },
          };
        });

    final caps = await client.getCapabilities();
    expect(caps.contractVersion, 1);
    expect(caps.hostEpoch, 42);
    expect(caps.syntheticEnabled, isTrue);
    expect(caps.supportedFormats, <String>['mp3', 'mp4']);
    expect(caps.maxRetainedAttempts, 32);
    expect(caps.features['restartPersistence'], isFalse);
  });

  test(
    'enqueueConversion, getSnapshot, and cancelOperation parse typed responses',
    () async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(methodChannel, (MethodCall call) async {
            switch (call.method) {
              case BridgeContractConstants.methodEnqueueConversion:
                return <String, Object?>{
                  'jobId': 'job-1',
                  'attemptId': 'att-1',
                  'sourceRef': 'synthetic:tone',
                  'destinationRef': 'synthetic:private',
                  'format': 'mp3',
                  'state': 'queued',
                  'stage': 'queued',
                  'revision': 1,
                  'progress': null,
                  'result': null,
                  'error': null,
                };
              case BridgeContractConstants.methodGetSnapshot:
                return <String, Object?>{
                  'contractVersion': 1,
                  'hostEpoch': 42,
                  'revision': 2,
                  'attempts': <Object?>[
                    <String, Object?>{
                      'jobId': 'job-1',
                      'attemptId': 'att-1',
                      'sourceRef': 'synthetic:tone',
                      'destinationRef': 'synthetic:private',
                      'format': 'mp3',
                      'state': 'succeeded',
                      'stage': 'completed',
                      'revision': 2,
                      'progress': 100,
                      'result': <String, Object?>{
                        'format': 'mp3',
                        'durationMs': 500,
                        'sizeBytes': 4096,
                        'outputRef': 'out_abc',
                      },
                      'error': null,
                    },
                  ],
                };
              case BridgeContractConstants.methodCancelOperation:
                return <String, Object?>{
                  'status': 'succeeded',
                  'tooLate': true,
                  'attempt': <String, Object?>{
                    'jobId': 'job-1',
                    'attemptId': 'att-1',
                    'sourceRef': 'synthetic:tone',
                    'destinationRef': 'synthetic:private',
                    'format': 'mp3',
                    'state': 'succeeded',
                    'stage': 'completed',
                    'revision': 2,
                    'progress': 100,
                    'result': <String, Object?>{
                      'format': 'mp3',
                      'durationMs': 500,
                      'sizeBytes': 4096,
                      'outputRef': 'out_abc',
                    },
                    'error': null,
                  },
                };
            }
            return null;
          });

      final enqueued = await client.enqueueConversion(
        jobId: 'job-1',
        attemptId: 'att-1',
        sourceRef: BridgeContractConstants.sourceSyntheticTone,
        destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
        format: BridgeContractConstants.formatMp3,
      );
      expect(enqueued.state, AttemptState.queued);
      expect(enqueued.progress, isNull);

      final snapshot = await client.getSnapshot(
        jobId: 'job-1',
        attemptId: 'att-1',
      );
      expect(snapshot.attempts.length, 1);
      expect(snapshot.attempts.first.state, AttemptState.succeeded);
      expect(snapshot.attempts.first.result?.outputRef, 'out_abc');
      expect(snapshot.attempts.first.progress, 100);

      final cancel = await client.cancelOperation(
        jobId: 'job-1',
        attemptId: 'att-1',
      );
      expect(cancel.tooLate, isTrue);
      expect(cancel.status, 'succeeded');
    },
  );

  test('maps PlatformException to BridgeRequestException', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(methodChannel, (MethodCall call) async {
          throw PlatformException(
            code: BridgeContractConstants.errContractMismatch,
            message: 'Unsupported version',
          );
        });

    await expectLater(
      client.getCapabilities(),
      throwsA(
        isA<BridgeRequestException>().having(
          (e) => e.code,
          'code',
          BridgeContractConstants.errContractMismatch,
        ),
      ),
    );
  });

  test('maps MissingPluginException to BRIDGE_UNAVAILABLE', () async {
    await expectLater(
      client.getCapabilities(),
      throwsA(
        isA<BridgeRequestException>().having(
          (e) => e.code,
          'code',
          BridgeContractConstants.errBridgeUnavailable,
        ),
      ),
    );
  });

  test('AttemptError parses optional stage', () {
    final withStage = AttemptError.fromMap(<String, Object?>{
      'code': BridgeContractConstants.errMissingRequiredTrack,
      'message': 'No audio track found',
      'stage': 'demuxing',
    });
    expect(withStage.code, BridgeContractConstants.errMissingRequiredTrack);
    expect(withStage.stage, 'demuxing');

    final withoutStage = AttemptError.fromMap(<String, Object?>{
      'code': BridgeContractConstants.errMissingRequiredTrack,
      'message': 'No audio track found',
    });
    expect(withoutStage.stage, isNull);
  });

  test('watchEvents shares one channel subscription across observers and resets on cancel', () async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    var listenCount = 0;
    var cancelCount = 0;

    void sendEvent(Map<String, Object?> payload) {
      messenger.handlePlatformMessage(
        eventChannel.name,
        codec.encodeSuccessEnvelope(payload),
        (_) {},
      );
    }

    messenger.setMockMessageHandler(eventChannel.name, (
      ByteData? message,
    ) async {
      final call = codec.decodeMethodCall(message);
      if (call.method == 'listen') {
        listenCount += 1;
        final epoch = listenCount == 1 ? 10 : 11;
        final rev = listenCount == 1 ? 5 : 0;
        scheduleMicrotask(() {
          sendEvent(<String, Object?>{
            'type': 'snapshot',
            'contractVersion': 1,
            'hostEpoch': epoch,
            'revision': rev,
            'attempts': <Object?>[],
          });
        });
        return codec.encodeSuccessEnvelope(null);
      }
      if (call.method == 'cancel') {
        cancelCount += 1;
        return codec.encodeSuccessEnvelope(null);
      }
      return null;
    });

    final stream1 = client.watchEvents();
    final stream2 = client.watchEvents();
    expect(identical(stream1, stream2), isTrue);

    final events1 = <BridgeStreamEvent>[];
    final events2 = <BridgeStreamEvent>[];
    final sub1 = stream1.listen(events1.add);
    final sub2 = stream2.listen(events2.add);

    await pumpEventQueue();
    expect(listenCount, 1);
    expect(cancelCount, 0);
    expect(events1.length, 1);
    expect(events2.length, 1);

    sendEvent(<String, Object?>{
      'type': 'delta',
      'contractVersion': 1,
      'hostEpoch': 10,
      'revision': 6,
      'attempt': <String, Object?>{
        'jobId': 'j1',
        'attemptId': 'a1',
        'sourceRef': 'synthetic:tone',
        'destinationRef': 'synthetic:private',
        'format': 'mp3',
        'state': 'running',
        'stage': 'encoding',
        'revision': 6,
        'progress': 50,
        'result': null,
        'error': null,
      },
    });
    await pumpEventQueue();
    expect(events1.length, 2);
    expect(events2.length, 2);

    await sub1.cancel();
    expect(cancelCount, 0);

    await sub2.cancel();
    expect(cancelCount, 1);

    final relistenEvents = <BridgeStreamEvent>[];
    final sub3 = client.watchEvents().listen(relistenEvents.add);
    await pumpEventQueue();
    expect(listenCount, 2);
    expect(relistenEvents.length, 1);
    expect(relistenEvents.single, isA<BridgeSnapshotEvent>());
    expect(relistenEvents.single.hostEpoch, 11);
    await sub3.cancel();
    expect(cancelCount, 2);
  });

  test('watchEvents filters stale revisions and older hostEpoch', () async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

    messenger.setMockMessageHandler(eventChannel.name, (
      ByteData? message,
    ) async {
      final call = codec.decodeMethodCall(message);
      if (call.method == 'listen') {
        scheduleMicrotask(() {
          void send(Map<String, Object?> payload) {
            messenger.handlePlatformMessage(
              eventChannel.name,
              codec.encodeSuccessEnvelope(payload),
              (_) {},
            );
          }

          // Initial snapshot: epoch 10, revision 5
          send(<String, Object?>{
            'type': 'snapshot',
            'contractVersion': 1,
            'hostEpoch': 10,
            'revision': 5,
            'attempts': <Object?>[],
          });

          // Stale revision (<= 5) -> must be ignored
          send(<String, Object?>{
            'type': 'delta',
            'contractVersion': 1,
            'hostEpoch': 10,
            'revision': 5,
            'attempt': <String, Object?>{
              'jobId': 'j1',
              'attemptId': 'a1',
              'sourceRef': 'synthetic:tone',
              'destinationRef': 'synthetic:private',
              'format': 'mp3',
              'state': 'queued',
              'stage': 'queued',
              'revision': 5,
              'progress': null,
              'result': null,
              'error': null,
            },
          });

          // Older epoch (9 < 10) -> must be ignored
          send(<String, Object?>{
            'type': 'delta',
            'contractVersion': 1,
            'hostEpoch': 9,
            'revision': 99,
            'attempt': <String, Object?>{
              'jobId': 'j-old',
              'attemptId': 'a-old',
              'sourceRef': 'synthetic:tone',
              'destinationRef': 'synthetic:private',
              'format': 'mp3',
              'state': 'running',
              'stage': 'encoding',
              'revision': 99,
              'progress': 50,
              'result': null,
              'error': null,
            },
          });

          // Valid newer revision (6 > 5) -> must be emitted
          send(<String, Object?>{
            'type': 'delta',
            'contractVersion': 1,
            'hostEpoch': 10,
            'revision': 6,
            'attempt': <String, Object?>{
              'jobId': 'j1',
              'attemptId': 'a1',
              'sourceRef': 'synthetic:tone',
              'destinationRef': 'synthetic:private',
              'format': 'mp3',
              'state': 'running',
              'stage': 'encoding',
              'revision': 6,
              'progress': 42,
              'result': null,
              'error': null,
            },
          });
        });
        return codec.encodeSuccessEnvelope(null);
      }
      if (call.method == 'cancel') {
        return codec.encodeSuccessEnvelope(null);
      }
      return null;
    });

    final received = await client.watchEvents().take(2).toList();
    expect(received.length, 2);
    expect(received[0], isA<BridgeSnapshotEvent>());
    expect(received[1], isA<BridgeDeltaEvent>());
    final delta = received[1] as BridgeDeltaEvent;
    expect(delta.revision, 6);
    expect(delta.attempt.progress, 42);
  });

  test('BridgeReconciler reconciles snapshot, delta, and newer epoch', () {
    final reconciler = BridgeReconciler();

    final snap1 = BridgeSnapshotEvent(
      snapshot: const BridgeSnapshot(
        contractVersion: 1,
        hostEpoch: 100,
        revision: 1,
        attempts: <AttemptSnapshot>[],
      ),
    );
    expect(reconciler.apply(snap1), isTrue);
    expect(reconciler.hostEpoch, 100);
    expect(reconciler.revision, 1);

    // Duplicate revision ignored
    final staleDelta = BridgeDeltaEvent(
      contractVersion: 1,
      hostEpoch: 100,
      revision: 1,
      attempt: const AttemptSnapshot(
        jobId: 'j1',
        attemptId: 'a1',
        sourceRef: 'synthetic:tone',
        destinationRef: 'synthetic:private',
        format: 'mp3',
        state: AttemptState.queued,
        stage: 'queued',
        revision: 1,
        progress: null,
        result: null,
        error: null,
      ),
    );
    expect(reconciler.apply(staleDelta), isFalse);

    // Newer revision accepted
    final validDelta = BridgeDeltaEvent(
      contractVersion: 1,
      hostEpoch: 100,
      revision: 2,
      attempt: const AttemptSnapshot(
        jobId: 'j1',
        attemptId: 'a1',
        sourceRef: 'synthetic:tone',
        destinationRef: 'synthetic:private',
        format: 'mp3',
        state: AttemptState.failed,
        stage: 'failed',
        revision: 2,
        progress: null,
        result: null,
        error: AttemptError(
          code: BridgeContractConstants.errMissingRequiredTrack,
          message: 'Missing track',
          stage: 'preparing',
        ),
      ),
    );
    expect(reconciler.apply(validDelta), isTrue);
    expect(
      reconciler.attempts['a1']?.error?.code,
      BridgeContractConstants.errMissingRequiredTrack,
    );
    expect(reconciler.attempts['a1']?.error?.stage, 'preparing');

    // New epoch snapshot resets attempts
    final snap2 = BridgeSnapshotEvent(
      snapshot: const BridgeSnapshot(
        contractVersion: 1,
        hostEpoch: 200,
        revision: 0,
        attempts: <AttemptSnapshot>[],
      ),
    );
    expect(reconciler.apply(snap2), isTrue);
    expect(reconciler.hostEpoch, 200);
    expect(reconciler.attempts, isEmpty);
  });

  test('BridgeReconciler command responses respect per-attempt revisions and preserve other tasks', () {
    AttemptSnapshot makeAttempt(
      String id,
      AttemptState state,
      int revision, {
      int? progress,
    }) {
      return AttemptSnapshot(
        jobId: 'job-$id',
        attemptId: id,
        sourceRef: BridgeContractConstants.sourceSyntheticTone,
        destinationRef: BridgeContractConstants.destinationSyntheticPrivate,
        format: BridgeContractConstants.formatMp3,
        state: state,
        stage: state.wireName,
        revision: revision,
        progress: progress,
        result: null,
        error: null,
      );
    }

    final reconciler = BridgeReconciler();
    expect(
      reconciler.apply(
        BridgeSnapshotEvent(
          snapshot: BridgeSnapshot(
            contractVersion: 1,
            hostEpoch: 50,
            revision: 5,
            attempts: <AttemptSnapshot>[
              makeAttempt('a1', AttemptState.running, 5, progress: 40),
              makeAttempt('a2', AttemptState.queued, 4),
            ],
          ),
        ),
      ),
      isTrue,
    );

    // Delayed command response for a1 must not overwrite newer state
    expect(
      reconciler.applyAttempt(
        makeAttempt('a1', AttemptState.queued, 3),
        hostEpoch: 50,
      ),
      isFalse,
    );
    expect(reconciler.attempts['a1']?.state, AttemptState.running);
    expect(reconciler.attempts['a1']?.progress, 40);

    // Delayed command response from older hostEpoch must be ignored
    expect(
      reconciler.applyAttempt(
        makeAttempt('a1', AttemptState.failed, 99),
        hostEpoch: 49,
      ),
      isFalse,
    );
    expect(reconciler.attempts['a1']?.state, AttemptState.running);

    // Filtered getSnapshot for a1 at rev 9 must not clear a2 or advance global watermark
    expect(
      reconciler.applySnapshot(
        BridgeSnapshot(
          contractVersion: 1,
          hostEpoch: 50,
          revision: 9,
          attempts: <AttemptSnapshot>[
            makeAttempt('a1', AttemptState.succeeded, 9, progress: 100),
          ],
        ),
        isFiltered: true,
      ),
      isTrue,
    );
    expect(reconciler.attempts.containsKey('a2'), isTrue);
    expect(reconciler.revision, 5);
    expect(reconciler.attempts['a1']?.state, AttemptState.succeeded);

    // Stream delta for a2 at rev 7 (> 5) must still be accepted
    expect(
      reconciler.apply(
        BridgeDeltaEvent(
          contractVersion: 1,
          hostEpoch: 50,
          revision: 7,
          attempt: makeAttempt('a2', AttemptState.running, 7, progress: 25),
        ),
      ),
      isTrue,
    );
    expect(reconciler.attempts['a2']?.progress, 25);
    expect(reconciler.revision, 7);

    // Delayed unfiltered getSnapshot at rev 6 (< 7) must be ignored
    expect(
      reconciler.applySnapshot(
        BridgeSnapshot(
          contractVersion: 1,
          hostEpoch: 50,
          revision: 6,
          attempts: <AttemptSnapshot>[
            makeAttempt('a2', AttemptState.queued, 6),
          ],
        ),
      ),
      isFalse,
    );
    expect(reconciler.attempts['a2']?.progress, 25);
  });
}
