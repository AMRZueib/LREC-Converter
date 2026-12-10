import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lrecconverter/features/importing/lrec_import_channel.dart';
import 'package:lrecconverter/features/importing/lrec_import_controller.dart';
import 'package:lrecconverter/features/importing/lrec_import_models.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel(MethodChannelLrecImportService.channelName);

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  test(
    'MethodChannelLrecImportService parses typed items and failures',
    () async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (MethodCall call) async {
            expect(
              call.method,
              MethodChannelLrecImportService.methodPickAndImport,
            );
            return <String, Object?>{
              'status': 'completed',
              'requestedCount': 3,
              'truncatedCount': 1,
              'items': <Object?>[
                <String, Object?>{
                  'sourceRef': 'src_abc123',
                  'displayName': 'synthetic_01.lrec',
                  'durationMs': 4200,
                  'dimensions': <String, Object?>{'width': 1024, 'height': 768},
                  'isAudioCandidate': true,
                  'hasScreen': true,
                  'failureCode': null,
                  'totalPackets': 42,
                  'totalBytesRead': 8192,
                },
                <String, Object?>{
                  'sourceRef': null,
                  'displayName': null,
                  'durationMs': null,
                  'dimensions': null,
                  'isAudioCandidate': false,
                  'hasScreen': false,
                  'failureCode': 'INVALID_LREC_FORMAT',
                  'totalPackets': 0,
                  'totalBytesRead': 128,
                },
              ],
            };
          });

      final service = MethodChannelLrecImportService(channel: channel);
      final result = await service.pickAndImportLrec();

      expect(result.status, LrecImportStatus.completed);
      expect(result.requestedCount, 3);
      expect(result.truncatedCount, 1);
      expect(result.succeededItems.length, 1);
      expect(result.failedItems.length, 1);

      final ok = result.succeededItems.first;
      expect(ok.sourceRef, 'src_abc123');
      expect(ok.displayName, 'synthetic_01.lrec');
      expect(ok.durationMs, 4200);
      expect(ok.dimensions, const LrecDimensions(width: 1024, height: 768));
      expect(ok.isAudioCandidate, isTrue);
      expect(ok.hasScreen, isTrue);
      expect(ok.failureCode, isNull);

      final bad = result.failedItems.first;
      expect(bad.sourceRef, isNull);
      expect(bad.failureCode, LrecImportFailureCode.invalidLrecFormat);
    },
  );

  test(
    'LrecImportController treats cancellation separately and supports release',
    () async {
      final calls = <MethodCall>[];
      var callIndex = 0;

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (MethodCall call) async {
            calls.add(call);
            if (call.method ==
                MethodChannelLrecImportService.methodPickAndImport) {
              callIndex++;
              if (callIndex == 1) {
                return <String, Object?>{
                  'status': 'completed',
                  'requestedCount': 1,
                  'truncatedCount': 0,
                  'items': <Object?>[
                    <String, Object?>{
                      'sourceRef': 'src_keep',
                      'displayName': 'sample.lrec',
                      'durationMs': 1000,
                      'dimensions': <String, Object?>{
                        'width': 640,
                        'height': 480,
                      },
                      'isAudioCandidate': true,
                      'hasScreen': true,
                      'failureCode': null,
                    },
                  ],
                };
              }
              return <String, Object?>{
                'status': 'cancelled',
                'requestedCount': 0,
                'truncatedCount': 0,
                'items': <Object?>[],
              };
            }
            if (call.method ==
                MethodChannelLrecImportService.methodReleaseSource) {
              return true;
            }
            return null;
          });

      final container = ProviderContainer();
      addTearDown(container.dispose);

      final controller = container.read(lrecImportControllerProvider.notifier);

      await controller.pickAndImport();
      var state = container.read(lrecImportControllerProvider);
      expect(state.isImporting, isFalse);
      expect(state.lastCancelled, isFalse);
      expect(state.platformErrorCode, isNull);
      expect(state.importedItems.length, 1);
      expect(state.importedItems.first.sourceRef, 'src_keep');

      // Second pick cancelled by user: does not wipe existing items or report error.
      await controller.pickAndImport();
      state = container.read(lrecImportControllerProvider);
      expect(state.lastCancelled, isTrue);
      expect(state.platformErrorCode, isNull);
      expect(state.importedItems.length, 1);

      await controller.removeSource('src_keep');
      state = container.read(lrecImportControllerProvider);
      expect(state.importedItems, isEmpty);
      expect(calls.last.arguments, <String, Object?>{'sourceRef': 'src_keep'});
    },
  );
}
