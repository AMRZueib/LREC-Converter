import 'package:flutter/foundation.dart';

enum LrecImportStatus { completed, cancelled }

enum LrecImportFailureCode {
  unsupportedScheme,
  permissionDenied,
  openFailed,
  emptyInput,
  invalidLrecFormat,
  unsupportedLrec,
  corruptLrec,
  decoderLimitExceeded,
  noMediaTracks,
  itemLimitExceeded,
  cancelled,
  inspectionFailed,
  unknown;

  static LrecImportFailureCode? fromWire(String? raw) {
    if (raw == null || raw.isEmpty) {
      return null;
    }
    switch (raw) {
      case 'UNSUPPORTED_SCHEME':
        return LrecImportFailureCode.unsupportedScheme;
      case 'PERMISSION_DENIED':
        return LrecImportFailureCode.permissionDenied;
      case 'OPEN_FAILED':
      case 'IO_ERROR':
        return LrecImportFailureCode.openFailed;
      case 'EMPTY_INPUT':
        return LrecImportFailureCode.emptyInput;
      case 'INVALID_LREC_FORMAT':
      case 'UNKNOWN_FORMAT':
        return LrecImportFailureCode.invalidLrecFormat;
      case 'UNSUPPORTED_LREC':
        return LrecImportFailureCode.unsupportedLrec;
      case 'CORRUPT_LREC':
        return LrecImportFailureCode.corruptLrec;
      case 'DECODER_LIMIT_EXCEEDED':
        return LrecImportFailureCode.decoderLimitExceeded;
      case 'NO_MEDIA_TRACKS':
        return LrecImportFailureCode.noMediaTracks;
      case 'ITEM_LIMIT_EXCEEDED':
        return LrecImportFailureCode.itemLimitExceeded;
      case 'CANCELLED':
        return LrecImportFailureCode.cancelled;
      case 'INSPECTION_FAILED':
        return LrecImportFailureCode.inspectionFailed;
      default:
        return LrecImportFailureCode.unknown;
    }
  }
}

@immutable
class LrecDimensions {
  const LrecDimensions({required this.width, required this.height});

  final int width;
  final int height;

  static LrecDimensions? tryFromMap(Object? raw) {
    if (raw is! Map) return null;
    final width = raw['width'];
    final height = raw['height'];
    if (width is int && height is int && width > 0 && height > 0) {
      return LrecDimensions(width: width, height: height);
    }
    return null;
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is LrecDimensions &&
          runtimeType == other.runtimeType &&
          width == other.width &&
          height == other.height;

  @override
  int get hashCode => Object.hash(width, height);
}

@immutable
class LrecImportedItem {
  const LrecImportedItem({
    required this.sourceRef,
    required this.displayName,
    required this.durationMs,
    required this.dimensions,
    required this.isAudioCandidate,
    required this.hasScreen,
    required this.failureCode,
    this.productName,
    this.productVersion,
    this.totalPackets = 0,
    this.totalBytesRead = 0,
  });

  final String? sourceRef;
  final String? displayName;
  final int? durationMs;
  final LrecDimensions? dimensions;
  final bool isAudioCandidate;
  final bool hasScreen;
  final LrecImportFailureCode? failureCode;
  final String? productName;
  final String? productVersion;
  final int totalPackets;
  final int totalBytesRead;

  bool get isSuccess =>
      sourceRef != null && sourceRef!.isNotEmpty && failureCode == null;

  bool supportsFormat(String format) =>
      isSuccess &&
      switch (format) {
        'mp4' => hasScreen,
        'mp3' => isAudioCandidate,
        _ => false,
      };

  factory LrecImportedItem.fromMap(Map<Object?, Object?> map) {
    return LrecImportedItem(
      sourceRef: map['sourceRef'] as String?,
      displayName: map['displayName'] as String?,
      durationMs: (map['durationMs'] as num?)?.toInt(),
      dimensions: LrecDimensions.tryFromMap(map['dimensions']),
      isAudioCandidate: (map['isAudioCandidate'] as bool?) ?? false,
      hasScreen: (map['hasScreen'] as bool?) ?? false,
      failureCode: LrecImportFailureCode.fromWire(
        map['failureCode'] as String?,
      ),
      productName: map['productName'] as String?,
      productVersion: map['productVersion'] as String?,
      totalPackets: (map['totalPackets'] as num?)?.toInt() ?? 0,
      totalBytesRead: (map['totalBytesRead'] as num?)?.toInt() ?? 0,
    );
  }
}

@immutable
class LrecImportResult {
  const LrecImportResult({
    required this.status,
    required this.items,
    required this.requestedCount,
    required this.truncatedCount,
  });

  const LrecImportResult.cancelled()
    : status = LrecImportStatus.cancelled,
      items = const <LrecImportedItem>[],
      requestedCount = 0,
      truncatedCount = 0;

  final LrecImportStatus status;
  final List<LrecImportedItem> items;
  final int requestedCount;
  final int truncatedCount;

  bool get isCancelled => status == LrecImportStatus.cancelled;

  List<LrecImportedItem> get succeededItems =>
      items.where((item) => item.isSuccess).toList(growable: false);

  List<LrecImportedItem> get failedItems =>
      items.where((item) => !item.isSuccess).toList(growable: false);

  factory LrecImportResult.fromMap(Map<Object?, Object?> map) {
    final rawStatus = map['status'] as String?;
    final status = rawStatus == 'cancelled'
        ? LrecImportStatus.cancelled
        : LrecImportStatus.completed;

    final rawItems = map['items'];
    final parsedItems = <LrecImportedItem>[];
    if (rawItems is List) {
      for (final entry in rawItems) {
        if (entry is Map) {
          parsedItems.add(LrecImportedItem.fromMap(entry));
        }
      }
    }

    return LrecImportResult(
      status: status,
      items: List<LrecImportedItem>.unmodifiable(parsedItems),
      requestedCount:
          (map['requestedCount'] as num?)?.toInt() ?? parsedItems.length,
      truncatedCount: (map['truncatedCount'] as num?)?.toInt() ?? 0,
    );
  }
}
