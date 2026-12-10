import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'lrec_import_channel.dart';
import 'lrec_import_models.dart';

@immutable
class LrecImportState {
  const LrecImportState({
    this.isImporting = false,
    this.importedItems = const <LrecImportedItem>[],
    this.lastBatchFailures = const <LrecImportedItem>[],
    this.lastCancelled = false,
    this.lastTruncatedCount = 0,
    this.platformErrorCode,
  });

  final bool isImporting;
  final List<LrecImportedItem> importedItems;
  final List<LrecImportedItem> lastBatchFailures;
  final bool lastCancelled;
  final int lastTruncatedCount;
  final String? platformErrorCode;

  LrecImportState copyWith({
    bool? isImporting,
    List<LrecImportedItem>? importedItems,
    List<LrecImportedItem>? lastBatchFailures,
    bool? lastCancelled,
    int? lastTruncatedCount,
    String? platformErrorCode,
    bool clearPlatformError = false,
  }) {
    return LrecImportState(
      isImporting: isImporting ?? this.isImporting,
      importedItems: importedItems ?? this.importedItems,
      lastBatchFailures: lastBatchFailures ?? this.lastBatchFailures,
      lastCancelled: lastCancelled ?? this.lastCancelled,
      lastTruncatedCount: lastTruncatedCount ?? this.lastTruncatedCount,
      platformErrorCode: clearPlatformError
          ? null
          : (platformErrorCode ?? this.platformErrorCode),
    );
  }
}

final lrecImportServiceProvider = Provider<LrecImportService>((ref) {
  return MethodChannelLrecImportService();
});

final lrecImportControllerProvider =
    NotifierProvider<LrecImportController, LrecImportState>(
      LrecImportController.new,
    );

class LrecImportController extends Notifier<LrecImportState> {
  @override
  LrecImportState build() => const LrecImportState();

  Future<void> pickAndImport() async {
    if (state.isImporting) {
      return;
    }

    state = state.copyWith(
      isImporting: true,
      lastCancelled: false,
      lastBatchFailures: const <LrecImportedItem>[],
      lastTruncatedCount: 0,
      clearPlatformError: true,
    );

    final service = ref.read(lrecImportServiceProvider);
    try {
      final result = await service.pickAndImportLrec();
      if (result.isCancelled) {
        state = state.copyWith(
          isImporting: false,
          lastCancelled: true,
          lastBatchFailures: const <LrecImportedItem>[],
          lastTruncatedCount: 0,
        );
        return;
      }

      final mergedByRef = <String, LrecImportedItem>{
        for (final existing in state.importedItems)
          if (existing.sourceRef != null) existing.sourceRef!: existing,
      };
      for (final item in result.succeededItems) {
        final refId = item.sourceRef;
        if (refId != null) {
          mergedByRef[refId] = item;
        }
      }

      state = state.copyWith(
        isImporting: false,
        importedItems: List<LrecImportedItem>.unmodifiable(mergedByRef.values),
        lastBatchFailures: result.failedItems,
        lastCancelled: false,
        lastTruncatedCount: result.truncatedCount,
      );
    } on LrecImportPlatformException catch (e) {
      state = state.copyWith(isImporting: false, platformErrorCode: e.code);
    }
  }

  Future<void> removeSource(String sourceRef) async {
    final service = ref.read(lrecImportServiceProvider);
    try {
      await service.releaseSource(sourceRef);
    } finally {
      state = state.copyWith(
        importedItems: List<LrecImportedItem>.unmodifiable(
          state.importedItems.where((item) => item.sourceRef != sourceRef),
        ),
      );
    }
  }

  void clearNoticeBanner() {
    state = state.copyWith(
      lastCancelled: false,
      lastBatchFailures: const <LrecImportedItem>[],
      lastTruncatedCount: 0,
      clearPlatformError: true,
    );
  }
}
