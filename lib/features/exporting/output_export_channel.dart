import 'package:flutter/services.dart';

enum ExportOutcomeStatus {
  completed,
  cancelled,
  noProvider,
  notShareable,
  inProgress,
  incompleteCleanupFailed,
  failed,
}

class ExportOutcome {
  const ExportOutcome._({
    required this.status,
    this.errorCode,
    this.bytesCopied,
  });

  const ExportOutcome.completed({int? bytesCopied})
    : this._(status: ExportOutcomeStatus.completed, bytesCopied: bytesCopied);

  const ExportOutcome.cancelled()
    : this._(status: ExportOutcomeStatus.cancelled);

  const ExportOutcome.error({
    required ExportOutcomeStatus status,
    required String errorCode,
  }) : this._(status: status, errorCode: errorCode);

  final ExportOutcomeStatus status;
  final String? errorCode;
  final int? bytesCopied;

  bool get isSuccess => status == ExportOutcomeStatus.completed;
}

class OutputExportChannel {
  static const MethodChannel _channel = MethodChannel(
    'com.example.lrecconverter/export',
  );

  Future<ExportOutcome> saveOutput({
    required String outputRef,
    String? suggestedName,
  }) async {
    return _invoke('saveOutput', <String, dynamic>{
      'outputRef': outputRef,
      'suggestedName': ?suggestedName,
    });
  }

  Future<ExportOutcome> shareOutput({
    required String outputRef,
    String? chooserTitle,
  }) async {
    return _invoke('shareOutput', <String, dynamic>{
      'outputRef': outputRef,
      'chooserTitle': ?chooserTitle,
    });
  }

  Future<ExportOutcome> openOutput({
    required String outputRef,
    String? chooserTitle,
  }) async {
    return _invoke('openOutput', <String, dynamic>{
      'outputRef': outputRef,
      'chooserTitle': ?chooserTitle,
    });
  }

  Future<bool> cancelExport() async {
    final result = await _channel.invokeMethod<bool>('cancelExport');
    return result ?? false;
  }

  Future<ExportOutcome> _invoke(
    String method,
    Map<String, dynamic> args,
  ) async {
    try {
      final result = await _channel.invokeMapMethod<String, dynamic>(
        method,
        args,
      );
      final bytesCopied = result?['bytesCopied'] as int?;
      return ExportOutcome.completed(bytesCopied: bytesCopied);
    } on PlatformException catch (e) {
      switch (e.code) {
        case 'USER_CANCELLED':
        case 'CANCELLED_BEFORE_CHOOSER':
        case 'CANCELLED_DURING_IO':
          return const ExportOutcome.cancelled();
        case 'NO_DOCUMENT_PROVIDER':
        case 'NO_SHARE_TARGET':
          return ExportOutcome.error(
            status: ExportOutcomeStatus.noProvider,
            errorCode: e.code,
          );
        case 'OUTPUT_NOT_SHAREABLE':
          return ExportOutcome.error(
            status: ExportOutcomeStatus.notShareable,
            errorCode: e.code,
          );
        case 'OPERATION_IN_PROGRESS':
          return ExportOutcome.error(
            status: ExportOutcomeStatus.inProgress,
            errorCode: e.code,
          );
        case 'INCOMPLETE_CLEANUP_FAILED':
          return ExportOutcome.error(
            status: ExportOutcomeStatus.incompleteCleanupFailed,
            errorCode: e.code,
          );
        default:
          return ExportOutcome.error(
            status: ExportOutcomeStatus.failed,
            errorCode: e.code,
          );
      }
    } on MissingPluginException {
      return const ExportOutcome.error(
        status: ExportOutcomeStatus.noProvider,
        errorCode: 'NO_DOCUMENT_PROVIDER',
      );
    }
  }
}
