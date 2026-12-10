import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lrecconverter/app/app.dart';
import 'package:lrecconverter/app/github_update_actions.dart';
import 'package:lrecconverter/app/github_updates.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

class FakeNativeBridgeClient implements NativeBridgeClient {
  @override
  Future<void> resumeQueue() async {}

  @override
  Future<void> removeHistoryRecord(
    String attemptId, {
    bool deleteOutput = false,
  }) async {}

  FakeNativeBridgeClient({
    BridgeCapabilities? capabilities,
    this.failCapabilities = false,
    this.throwAmbiguousEnqueueOnce = false,
    this.failEnqueueWithoutAcceptingOnce = false,
    this.failCancel = false,
    this.failSnapshot = false,
  }) : _capabilities = capabilities ?? _defaultCapabilities();

  @override
  int get contractVersion => 1;

  static BridgeCapabilities _defaultCapabilities() => const BridgeCapabilities(
    contractVersion: 1,
    hostEpoch: 1,
    syntheticEnabled: true,
    supportedFormats: <String>['mp4', 'mp3'],
    syntheticSources: <String>[
      SyntheticRefs.tone,
      SyntheticRefs.slow,
      SyntheticRefs.missingTrack,
    ],
    syntheticDestinations: <String>[SyntheticRefs.privateDestination],
    maxRetainedAttempts: 32,
    maxActiveAttempts: 4,
    features: <String, bool>{'synthetic': true},
  );

  BridgeCapabilities _capabilities;
  bool failCapabilities;
  bool throwAmbiguousEnqueueOnce;
  bool failEnqueueWithoutAcceptingOnce;
  bool failCancel;
  bool failSnapshot;

  int revision = 1;
  int enqueueCalls = 0;
  final List<({String jobId, String attemptId})> recordedEnqueueIds =
      <({String jobId, String attemptId})>[];
  final Map<String, AttemptSnapshot> store = <String, AttemptSnapshot>{};
  final StreamController<BridgeStreamEvent> _events =
      StreamController<BridgeStreamEvent>.broadcast();

  set capabilities(BridgeCapabilities value) {
    _capabilities = value;
  }

  @override
  Future<BridgeCapabilities> getCapabilities() async {
    if (failCapabilities) {
      throw const BridgeRequestException(
        code: 'BRIDGE_UNAVAILABLE',
        message: 'Bridge not ready',
        details: null,
      );
    }
    return _capabilities;
  }

  @override
  Future<BridgeSnapshot> getSnapshot({String? jobId, String? attemptId}) async {
    if (failSnapshot) {
      throw const BridgeRequestException(
        code: 'BRIDGE_UNAVAILABLE',
        message: 'Snapshot failed',
      );
    }
    final list = store.values
        .where((a) {
          if (jobId != null && a.jobId != jobId) return false;
          if (attemptId != null && a.attemptId != attemptId) return false;
          return true;
        })
        .toList(growable: false);

    return BridgeSnapshot(
      contractVersion: _capabilities.contractVersion,
      hostEpoch: _capabilities.hostEpoch,
      revision: revision,
      attempts: list,
    );
  }

  @override
  Future<AttemptSnapshot> enqueueConversion({
    required String jobId,
    required String attemptId,
    required String sourceRef,
    required String destinationRef,
    required String format,
  }) async {
    enqueueCalls += 1;
    recordedEnqueueIds.add((jobId: jobId, attemptId: attemptId));

    if (failEnqueueWithoutAcceptingOnce) {
      failEnqueueWithoutAcceptingOnce = false;
      throw const BridgeRequestException(
        code: 'INTERNAL_TIMEOUT',
        message: 'Reply lost before accept',
      );
    }

    revision += 1;
    final queued = AttemptSnapshot(
      jobId: jobId,
      attemptId: attemptId,
      sourceRef: sourceRef,
      destinationRef: destinationRef,
      format: format,
      state: AttemptState.queued,
      stage: 'queued',
      revision: revision,
      progress: 0,
      result: null,
      error: null,
    );
    store[attemptId] = queued;

    if (throwAmbiguousEnqueueOnce) {
      throwAmbiguousEnqueueOnce = false;
      throw const BridgeRequestException(
        code: 'INTERNAL_TIMEOUT',
        message: 'Reply lost',
        details: null,
      );
    }

    _events.add(
      BridgeDeltaEvent(
        contractVersion: _capabilities.contractVersion,
        hostEpoch: _capabilities.hostEpoch,
        revision: queued.revision,
        attempt: queued,
      ),
    );
    return queued;
  }

  @override
  Future<CancelResult> cancelOperation({
    required String jobId,
    required String attemptId,
  }) async {
    if (failCancel) {
      throw const BridgeRequestException(
        code: 'INTERNAL_TIMEOUT',
        message: 'Cancel timed out',
      );
    }
    final existing = store[attemptId];
    if (existing == null) {
      throw const BridgeRequestException(
        code: 'JOB_NOT_FOUND',
        message: 'Attempt not found',
      );
    }
    if (existing.state.isTerminal) {
      return CancelResult(status: 'too_late', tooLate: true, attempt: existing);
    }
    revision += 1;
    final cancelled = AttemptSnapshot(
      jobId: existing.jobId,
      attemptId: existing.attemptId,
      sourceRef: existing.sourceRef,
      destinationRef: existing.destinationRef,
      format: existing.format,
      state: AttemptState.cancelled,
      stage: 'cancelled',
      revision: revision,
      progress: existing.progress,
      result: null,
      error: null,
    );
    store[attemptId] = cancelled;
    _events.add(
      BridgeDeltaEvent(
        contractVersion: _capabilities.contractVersion,
        hostEpoch: _capabilities.hostEpoch,
        revision: cancelled.revision,
        attempt: cancelled,
      ),
    );
    return CancelResult(
      status: 'cancelled',
      tooLate: false,
      attempt: cancelled,
    );
  }

  @override
  Stream<BridgeStreamEvent> watchEvents() => _events.stream;

  void emitDelta(AttemptSnapshot attempt) {
    revision = attempt.revision > revision ? attempt.revision : revision + 1;
    store[attempt.attemptId] = attempt;
    _events.add(
      BridgeDeltaEvent(
        contractVersion: _capabilities.contractVersion,
        hostEpoch: _capabilities.hostEpoch,
        revision: attempt.revision,
        attempt: attempt,
      ),
    );
  }

  Future<void> dispose() => _events.close();
}

void usePhoneViewport(
  WidgetTester tester, {
  Size size = const Size(412, 1000),
}) {
  tester.view.physicalSize = size;
  tester.view.devicePixelRatio = 1.0;
  addTearDown(() {
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  });
}

Future<void> scrollToAndEnsureVisible(
  WidgetTester tester,
  Finder finder, {
  Finder? scrollable,
  double delta = 200,
}) async {
  if (finder.evaluate().isEmpty) {
    final targetScrollable = scrollable ?? find.byType(Scrollable).first;
    await tester.scrollUntilVisible(
      finder,
      delta,
      scrollable: targetScrollable,
    );
  }
  await tester.ensureVisible(finder);
  await tester.pumpAndSettle();
}

Future<void> tapVisible(
  WidgetTester tester,
  Finder finder, {
  Finder? scrollable,
  double delta = 200,
}) async {
  await scrollToAndEnsureVisible(
    tester,
    finder,
    scrollable: scrollable,
    delta: delta,
  );
  expect(finder.hitTestable(), findsOneWidget);
  await tester.tap(finder);
}

void main() {
  setUp(() {
    const settings = MethodChannel(BridgeContractConstants.methodChannelName);
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(settings, (call) async =>
        call.method == 'getPreferences' ? {'setupComplete': true} : null);
    addTearDown(() => messenger.setMockMethodCallHandler(settings, null));
    final previousHitTestWarning = WidgetController.hitTestWarningShouldBeFatal;
    WidgetController.hitTestWarningShouldBeFatal = true;
    addTearDown(() {
      WidgetController.hitTestWarningShouldBeFatal = previousHitTestWarning;
    });
  });

  testWidgets('navigates tabs and links back from empty queue', (tester) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.startConversionButton),
    );
    expect(find.byKey(ConversionKeys.startConversionButton), findsOneWidget);

    await tapVisible(tester, find.byKey(ConversionKeys.navQueue));
    await tester.pumpAndSettle();
    expect(find.byKey(ConversionKeys.queueEmptyState), findsOneWidget);

    await tapVisible(tester, find.byKey(ConversionKeys.queueGoHomeButton));
    await tester.pumpAndSettle();
    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.startConversionButton),
    );
    expect(find.byKey(ConversionKeys.startConversionButton), findsOneWidget);

    await tapVisible(tester, find.byKey(ConversionKeys.navHistory));
    await tester.pumpAndSettle();
    expect(find.byKey(ConversionKeys.historyEmptyState), findsOneWidget);
  });

  testWidgets('shows the welcome only until first-run setup is saved', (
    tester,
  ) async {
    usePhoneViewport(tester, size: const Size(320, 568));
    tester.platformDispatcher.textScaleFactorTestValue = 2.0;
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    const settings = MethodChannel(BridgeContractConstants.methodChannelName);
    final flags = <String, Object?>{'setupComplete': false, 'setupSkipped': false};
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(settings, (call) async {
      if (call.method == 'updatePreferences') {
        flags.addAll(Map<String, Object?>.from(call.arguments as Map));
      }
      return flags;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(settings, null));
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();
    expect(find.text('Get started'), findsOneWidget);
    expect(find.byKey(ConversionKeys.navHome), findsNothing);
    await tapVisible(tester, find.text('Get started'));
    await tester.pumpAndSettle();
    expect(flags['setupComplete'], isTrue);
    expect(find.byKey(ConversionKeys.navHome), findsOneWidget);

    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();
    expect(find.text('Get started'), findsNothing);
    expect(find.byKey(ConversionKeys.navHome), findsOneWidget);
  });

  testWidgets('manual GitHub check shows the update above settings', (tester) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);
    const projectChannel = MethodChannel('com.example.lrecconverter/project');
    final messenger = tester.binding.defaultBinaryMessenger;
    var opened = false;
    messenger.setMockMethodCallHandler(projectChannel, (call) async {
      if (call.method == 'installedGithubVersion') return '1.0.0';
      opened = call.method == 'openReleases';
      return opened;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(projectChannel, null));
    final checker = GithubUpdateChecker(transport: (_, _) async => (
      statusCode: 200,
      body: '{"draft":false,"prerelease":false,"tag_name":"v1.1.0","assets":[{"name":"LREC-Converter-Android.apk","state":"uploaded"}]}',
    ));
    await tester.pumpWidget(ProviderScope(
      overrides: [githubUpdateCheckerProvider.overrideWithValue(checker)],
      child: LrecConverterApp(bridgeClient: bridge),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(ConversionKeys.settingsButton));
    await tester.pumpAndSettle();
    await tapVisible(tester, find.text('Check for updates'));
    await tester.pumpAndSettle();
    expect(find.text('Update 1.1.0 is available'), findsOneWidget);
    await tester.tap(find.text('View release'));
    await tester.pumpAndSettle();
    expect(opened, isTrue);
  });

  testWidgets('supports theme switching and Arabic RTL at narrow scale', (
    tester,
  ) async {
    const settings = MethodChannel(BridgeContractConstants.methodChannelName);
    final values = <String, Object?>{
      'language': 'system',
      'appearance': 'system',
    };
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(settings, (call) async {
      if (call.method == 'updatePreferences') {
        values.addAll(Map<String, Object?>.from(call.arguments as Map));
      }
      return values;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(settings, null));
    usePhoneViewport(tester, size: const Size(320, 568));
    tester.platformDispatcher.textScaleFactorTestValue = 2.0;
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    await tapVisible(tester, find.byKey(ConversionKeys.settingsButton));
    await tester.pumpAndSettle();
    expect(find.byKey(ConversionKeys.settingsSheet), findsOneWidget);

    final sheetScrollable = find.descendant(
      of: find.byKey(ConversionKeys.settingsSheet),
      matching: find.byType(Scrollable),
    );
    final settingsScrollable = sheetScrollable.evaluate().isNotEmpty
        ? sheetScrollable.first
        : null;

    await tapVisible(
      tester,
      find.byKey(ConversionKeys.localeAr),
      scrollable: settingsScrollable,
    );
    await tester.pumpAndSettle();
    await tapVisible(
      tester,
      find.byKey(ConversionKeys.themeDark),
      scrollable: settingsScrollable,
    );
    await tester.pumpAndSettle();

    final scaffoldContext = tester.element(find.byType(Scaffold).first);
    expect(MediaQuery.of(scaffoldContext).textScaler.scale(14), 28);
    expect(Directionality.of(scaffoldContext), TextDirection.rtl);
    expect(Theme.of(scaffoldContext).brightness, Brightness.dark);
    expect(values, {'language': 'ar', 'appearance': 'dark'});
    expect(tester.takeException(), isNull);
  });

  testWidgets('shows unavailable bridge state and recovers on retry', (
    tester,
  ) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient(failCapabilities: true);
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    expect(find.byKey(ConversionKeys.unavailableBanner), findsOneWidget);
    expect(find.byKey(ConversionKeys.startConversionButton), findsNothing);

    bridge.failCapabilities = false;
    await tapVisible(tester, find.byKey(ConversionKeys.retryBridgeButton));
    await tester.pumpAndSettle();

    expect(find.byKey(ConversionKeys.unavailableBanner), findsNothing);
    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.startConversionButton),
    );
    expect(find.byKey(ConversionKeys.startConversionButton), findsOneWidget);
  });

  testWidgets('keeps file import available when samples are disabled', (
    tester,
  ) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient(
      capabilities: const BridgeCapabilities(
        contractVersion: 1,
        hostEpoch: 1,
        syntheticEnabled: false,
        supportedFormats: ['mp4', 'mp3'],
        syntheticSources: [],
        syntheticDestinations: [],
        maxRetainedAttempts: 32,
        maxActiveAttempts: 1,
        features: {'saf': true},
      ),
    );
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    expect(find.text('Select LREC files'), findsOneWidget);
    expect(find.text('Synthetic media converter'), findsNothing);
    expect(find.text('Tone sample'), findsNothing);
    expect(find.byKey(ConversionKeys.unavailableBanner), findsNothing);
  });

  testWidgets(
    'enqueues paired formats and saves both results with the edited name',
    (tester) async {
      usePhoneViewport(tester);
      final bridge = FakeNativeBridgeClient(
        capabilities: const BridgeCapabilities(
          contractVersion: 1,
          hostEpoch: 1,
          syntheticEnabled: false,
          supportedFormats: ['mp4', 'mp3'],
          syntheticSources: [],
          syntheticDestinations: [],
          maxRetainedAttempts: 32,
          maxActiveAttempts: 1,
          features: {'saf': true},
        ),
      );
      addTearDown(bridge.dispose);
      final messenger = tester.binding.defaultBinaryMessenger;
      const importChannel = MethodChannel('com.example.lrecconverter/import');
      const exportChannel = MethodChannel('com.example.lrecconverter/export');
      messenger.setMockMethodCallHandler(
        importChannel,
        (_) async => {
          'status': 'completed',
          'items': [
            {
              'sourceRef': 'src_example',
              'displayName': 'Lecture.lrec',
              'isAudioCandidate': true,
              'hasScreen': true,
            },
          ],
        },
      );
      MethodCall? saveCall;
      messenger.setMockMethodCallHandler(exportChannel, (call) async {
        if (call.method != 'saveOutputs') return null;
        saveCall = call;
        return {
          'savedCount': 2,
          'failedCount': 0,
          'folderLabel': 'Downloads/LREC',
        };
      });
      addTearDown(() {
        messenger.setMockMethodCallHandler(importChannel, null);
        messenger.setMockMethodCallHandler(exportChannel, null);
      });

      await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
      await tester.pumpAndSettle();
      await tapVisible(tester, find.text('Select LREC files'));
      await tester.pumpAndSettle();
      await tapVisible(tester, find.byKey(ConversionKeys.formatOption('both')));
      await tapVisible(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await tester.pumpAndSettle();
      final pair = bridge.store.values.toList();
      expect(
        pair.map((attempt) => attempt.format),
        unorderedEquals(['mp4', 'mp3']),
      );
      expect(
        pair.map((attempt) => pairedJobPrefix(attempt.jobId)).toSet(),
        hasLength(1),
      );
      expect(pairedJobPrefix(pair.first.jobId), isNotNull);

      for (final attempt in pair) {
        bridge.emitDelta(
          AttemptSnapshot(
            jobId: attempt.jobId,
            attemptId: attempt.attemptId,
            sourceRef: attempt.sourceRef,
            destinationRef: attempt.destinationRef,
            format: attempt.format,
            state: AttemptState.succeeded,
            stage: 'completed',
            revision: bridge.revision + 1,
            progress: 100,
            error: null,
            result: AttemptResult(
              format: attempt.format,
              durationMs: 1000,
              sizeBytes: 10000,
              outputRef: 'out_${attempt.format}',
            ),
          ),
        );
      }
      await tester.pumpAndSettle();
      await tapVisible(tester, find.byKey(ConversionKeys.navHistory));
      await tester.pumpAndSettle();
      await tapVisible(tester, find.text('Save results'));
      await tester.pumpAndSettle();
      expect(find.text('Lecture'), findsOneWidget);
      await tester.enterText(find.byType(TextField), 'Renamed lecture');
      await tapVisible(tester, find.text('Save'));
      await tester.pumpAndSettle();
      expect(saveCall?.arguments['baseName'], 'Renamed lecture');
      expect(
        saveCall?.arguments['outputRefs'],
        unorderedEquals(['out_mp4', 'out_mp3']),
      );
      expect(find.text('Open folder'), findsOneWidget);
    },
  );

  testWidgets(
    'starts batch, tracks progress, cancels, shows failed row, and filters history',
    (tester) async {
      usePhoneViewport(tester);
      final bridge = FakeNativeBridgeClient();
      addTearDown(bridge.dispose);

      await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
      await tester.pumpAndSettle();

      // Select slow and missingTrack in addition to tone, and choose MP3.
      await tapVisible(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.slow)),
      );
      await tapVisible(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.missingTrack)),
      );
      await tapVisible(tester, find.byKey(ConversionKeys.formatOption('mp3')));
      await tester.pumpAndSettle();

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await tester.pumpAndSettle();

      expect(bridge.enqueueCalls, 3);
      expect(bridge.store.length, 3);

      final toneAttempt = bridge.store.values.firstWhere(
        (a) => a.sourceRef == SyntheticRefs.tone,
      );
      final slowAttempt = bridge.store.values.firstWhere(
        (a) => a.sourceRef == SyntheticRefs.slow,
      );
      final missingAttempt = bridge.store.values.firstWhere(
        (a) => a.sourceRef == SyntheticRefs.missingTrack,
      );

      // Emit running progress on tone, then complete it.
      bridge.emitDelta(
        AttemptSnapshot(
          jobId: toneAttempt.jobId,
          attemptId: toneAttempt.attemptId,
          sourceRef: toneAttempt.sourceRef,
          destinationRef: toneAttempt.destinationRef,
          format: 'mp3',
          state: AttemptState.running,
          stage: 'encoding',
          revision: 20,
          progress: 50,
          result: null,
          error: null,
        ),
      );
      await tester.pumpAndSettle();
      expect(find.byKey(ConversionKeys.navQueue), findsOneWidget);
      final toneProgressFinder = find.byKey(
        ConversionKeys.queueProgress(toneAttempt.attemptId),
      );
      await scrollToAndEnsureVisible(tester, toneProgressFinder);
      expect(toneProgressFinder, findsOneWidget);
      expect(find.textContaining('50%'), findsOneWidget);

      bridge.emitDelta(
        AttemptSnapshot(
          jobId: toneAttempt.jobId,
          attemptId: toneAttempt.attemptId,
          sourceRef: toneAttempt.sourceRef,
          destinationRef: toneAttempt.destinationRef,
          format: 'mp3',
          state: AttemptState.succeeded,
          stage: 'completed',
          revision: 21,
          progress: 100,
          result: const AttemptResult(
            format: 'mp3',
            durationMs: 3000,
            sizeBytes: 65536,
            outputRef: 'synthetic:private/out_1.mp3',
          ),
          error: null,
        ),
      );

      // Emit deterministic failure for missingTrack.
      bridge.emitDelta(
        AttemptSnapshot(
          jobId: missingAttempt.jobId,
          attemptId: missingAttempt.attemptId,
          sourceRef: missingAttempt.sourceRef,
          destinationRef: missingAttempt.destinationRef,
          format: 'mp3',
          state: AttemptState.failed,
          stage: 'failed',
          revision: 22,
          progress: 0,
          result: null,
          error: const AttemptError(
            code: 'MISSING_REQUIRED_TRACK',
            message: 'raw technical message should not appear',
            stage: 'decode',
          ),
        ),
      );
      await tester.pumpAndSettle();

      // Raw technical error message or internal output path must never appear.
      expect(find.textContaining('raw technical message'), findsNothing);
      expect(find.textContaining('out_1.mp3'), findsNothing);

      final waitingRow = find.byKey(
        ValueKey('swipe_queue_${slowAttempt.attemptId}'),
      );
      await scrollToAndEnsureVisible(tester, waitingRow);
      await tester.fling(waitingRow, const Offset(-350, 0), 1000);
      await tester.pumpAndSettle();
      expect(
        bridge.store[slowAttempt.attemptId]?.state,
        AttemptState.cancelled,
      );
      expect(waitingRow, findsNothing);

      // Verify History tab & filters.
      await tapVisible(tester, find.byKey(ConversionKeys.navHistory));
      await tester.pumpAndSettle();

      await scrollToAndEnsureVisible(
        tester,
        find.byKey(ConversionKeys.historyItem(toneAttempt.attemptId)),
      );
      expect(
        find.byKey(ConversionKeys.historyItem(toneAttempt.attemptId)),
        findsOneWidget,
      );
      await scrollToAndEnsureVisible(
        tester,
        find.byKey(ConversionKeys.historyItem(missingAttempt.attemptId)),
      );
      expect(
        find.byKey(ConversionKeys.historyItem(missingAttempt.attemptId)),
        findsOneWidget,
      );
      await scrollToAndEnsureVisible(
        tester,
        find.byKey(ConversionKeys.historyItem(slowAttempt.attemptId)),
      );
      expect(
        find.byKey(ConversionKeys.historyItem(slowAttempt.attemptId)),
        findsOneWidget,
      );

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.historyFormatFilter('mp4')),
      );
      await tester.pumpAndSettle();
      expect(find.byKey(ConversionKeys.historyEmptyState), findsOneWidget);

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.historyFormatFilter('mp3')),
      );
      await tapVisible(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('failed')),
      );
      await tester.pumpAndSettle();
      await scrollToAndEnsureVisible(
        tester,
        find.byKey(ConversionKeys.historyItem(missingAttempt.attemptId)),
      );
      expect(
        find.byKey(ConversionKeys.historyItem(missingAttempt.attemptId)),
        findsOneWidget,
      );
      expect(
        find.byKey(ConversionKeys.historyItem(toneAttempt.attemptId)),
        findsNothing,
      );
    },
  );

  testWidgets(
    'recovers missing enqueue reply via getSnapshot without double job',
    (tester) async {
      usePhoneViewport(tester);
      final bridge = FakeNativeBridgeClient(throwAmbiguousEnqueueOnce: true);
      addTearDown(bridge.dispose);

      await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
      await tester.pumpAndSettle();

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await tester.pumpAndSettle();

      expect(bridge.enqueueCalls, 1);
      expect(bridge.store.length, 1);
      final recovered = bridge.store.values.single;
      expect(
        find.byKey(ConversionKeys.queueItem(recovered.attemptId)),
        findsOneWidget,
      );
    },
  );

  test('normalizeProgress maps integer percent 1 to 1% and 50 to 50%', () {
    final l10n = ConversionL10n(const Locale('en'));

    final onePercent = normalizeProgress(1);
    expect(onePercent, 0.01);
    expect(l10n.percentLabel(onePercent!), contains('1%'));

    final fiftyPercent = normalizeProgress(50);
    expect(fiftyPercent, 0.50);
    expect(l10n.percentLabel(fiftyPercent!), contains('50%'));

    expect(normalizeProgress(100, state: AttemptState.running), 0.99);
    expect(normalizeProgress(100, state: AttemptState.succeeded), 1.0);
    expect(normalizeProgress(null), isNull);
  });

  testWidgets(
    'reuses same intent IDs when repeating after uncertain enqueue failure',
    (tester) async {
      usePhoneViewport(tester);
      final bridge = FakeNativeBridgeClient(
        failEnqueueWithoutAcceptingOnce: true,
      );
      addTearDown(bridge.dispose);

      await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
      await tester.pumpAndSettle();

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await tester.pumpAndSettle();

      expect(bridge.enqueueCalls, 1);
      expect(bridge.store, isEmpty);
      expect(find.byKey(ConversionKeys.homeBatchFeedbackCard), findsOneWidget);

      await tapVisible(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await tester.pumpAndSettle();

      expect(bridge.enqueueCalls, 2);
      expect(bridge.recordedEnqueueIds.length, 2);
      expect(bridge.recordedEnqueueIds[1], bridge.recordedEnqueueIds[0]);
      expect(bridge.store.length, 1);
    },
  );

  testWidgets('preserves explicit empty sample selection across refresh', (
    tester,
  ) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    // Unselect the default tone sample.
    await tapVisible(
      tester,
      find.byKey(ConversionKeys.sampleOption(SyntheticRefs.tone)),
    );
    await tester.pumpAndSettle();

    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.startConversionButton),
    );
    final startButtonBefore = tester.widget<FilledButton>(
      find.byKey(ConversionKeys.startConversionButton),
    );
    expect(startButtonBefore.onPressed, isNull);

    // Scroll back to top and trigger pull-to-refresh on Home.
    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.sampleOption(SyntheticRefs.tone)),
      delta: -200,
    );
    await tester.fling(find.byType(ListView).first, const Offset(0, 300), 1000);
    await tester.pumpAndSettle();

    await scrollToAndEnsureVisible(
      tester,
      find.byKey(ConversionKeys.startConversionButton),
    );
    final startButtonAfter = tester.widget<FilledButton>(
      find.byKey(ConversionKeys.startConversionButton),
    );
    expect(startButtonAfter.onPressed, isNull);
  });

  testWidgets('shows localized feedback when cancel and snapshot lookup fail', (
    tester,
  ) async {
    usePhoneViewport(tester);
    final bridge = FakeNativeBridgeClient();
    addTearDown(bridge.dispose);

    await tester.pumpWidget(LrecConverterApp(bridgeClient: bridge));
    await tester.pumpAndSettle();

    await tapVisible(tester, find.byKey(ConversionKeys.startConversionButton));
    await tester.pumpAndSettle();

    final attempt = bridge.store.values.single;
    bridge.failCancel = true;
    bridge.failSnapshot = true;

    await tapVisible(
      tester,
      find.byKey(ConversionKeys.queueCancelButton(attempt.attemptId)),
    );
    await tester.pumpAndSettle();

    expect(
      find.text('Could not cancel the task. Please try again.'),
      findsOneWidget,
    );
  });
}
