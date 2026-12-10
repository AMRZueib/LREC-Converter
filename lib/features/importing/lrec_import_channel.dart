import 'package:flutter/services.dart';

import 'lrec_import_models.dart';

class LrecImportPlatformException implements Exception {
  const LrecImportPlatformException({
    required this.code,
    required this.message,
  });

  final String code;
  final String message;

  @override
  String toString() => 'LrecImportPlatformException($code): $message';
}

abstract interface class LrecImportService {
  Future<LrecImportResult> pickAndImportLrec();
  Future<bool> releaseSource(String sourceRef);
}

class MethodChannelLrecImportService implements LrecImportService {
  MethodChannelLrecImportService({MethodChannel? channel})
    : _channel = channel ?? const MethodChannel(channelName);

  static const String channelName = 'com.example.lrecconverter/import';
  static const String methodPickAndImport = 'pickAndImportLrec';
  static const String methodReleaseSource = 'releaseSource';

  final MethodChannel _channel;

  @override
  Future<LrecImportResult> pickAndImportLrec() async {
    try {
      final raw = await _channel.invokeMapMethod<Object?, Object?>(
        methodPickAndImport,
      );
      if (raw == null) {
        return const LrecImportResult.cancelled();
      }
      return LrecImportResult.fromMap(raw);
    } on PlatformException catch (e) {
      throw LrecImportPlatformException(
        code: e.code,
        message: e.message ?? 'Document import failed',
      );
    }
  }

  @override
  Future<bool> releaseSource(String sourceRef) async {
    if (sourceRef.isEmpty) {
      return false;
    }
    try {
      final released = await _channel.invokeMethod<bool>(
        methodReleaseSource,
        <String, Object?>{'sourceRef': sourceRef},
      );
      return released ?? false;
    } on PlatformException catch (e) {
      throw LrecImportPlatformException(
        code: e.code,
        message: e.message ?? 'Failed to release source reference',
      );
    }
  }
}
