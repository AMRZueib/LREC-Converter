import 'package:flutter/material.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Localized strings and formatting helpers for English (LTR) and Arabic (RTL).
class ConversionL10n {
  ConversionL10n(this.locale);

  final Locale locale;

  bool get isArabic => locale.languageCode.toLowerCase() == 'ar';

  static ConversionL10n of(BuildContext context) {
    return Localizations.of<ConversionL10n>(context, ConversionL10n) ??
        ConversionL10n(const Locale('en'));
  }

  static const LocalizationsDelegate<ConversionL10n> delegate =
      _ConversionL10nDelegate();

  /// Wraps LTR tokens (such as MP4, MP3, units, percentages) in Unicode LRI/PDI
  /// isolates so they render cleanly inside RTL Arabic sentences.
  static String bidiIsolate(String text) => '\u2066$text\u2069';

  String get appTitle => isArabic ? 'محوّل LREC' : 'LREC Converter';

  String get tabHome => isArabic ? 'الرئيسية' : 'Home';
  String get tabQueue => isArabic ? 'قائمة الانتظار' : 'Queue';
  String get tabHistory => isArabic ? 'السجل' : 'History';

  String get settingsTitle => isArabic ? 'الإعدادات' : 'Settings';
  String get settingsLanguage => isArabic ? 'اللغة' : 'Language';
  String get settingsTheme => isArabic ? 'المظهر' : 'Theme';
  String get optionSystem => isArabic ? 'النظام' : 'System';
  String get optionEnglish => 'English';
  String get optionArabic => 'العربية';
  String get optionLight => isArabic ? 'فاتح' : 'Light';
  String get optionDark => isArabic ? 'داكن' : 'Dark';

  String get refresh => isArabic ? 'تحديث' : 'Refresh';
  String get retry => isArabic ? 'إعادة المحاولة' : 'Retry';
  String get dismiss => isArabic ? 'إغلاق' : 'Dismiss';

  String get homeSyntheticTitle =>
      isArabic ? 'محوّل وسائط اصطناعية' : 'Synthetic media converter';
  String get homeSyntheticSubtitle => isArabic
      ? 'تحويل العينات المدمجة إلى MP4 أو MP3.'
      : 'Convert built-in samples to MP4 or MP3.';
  String get homeImportSubtitle => isArabic
      ? 'حوّل تسجيلات LREC المدعومة إلى MP4 أو MP3 على جهازك.'
      : 'Convert supported LREC recordings to MP4 or MP3 on your device.';
  String get selectLrecFiles =>
      isArabic ? 'اختيار ملفات LREC' : 'Select LREC files';
  String get inspectingSources =>
      isArabic ? 'جارٍ فحص الملفات…' : 'Checking files…';
  String get unnamedRecording => isArabic ? 'تسجيل LREC' : 'LREC recording';
  String get requiredImportTrackMissing => isArabic
      ? 'سيُستبعد. المسار المطلوب للصيغة المختارة غير موجود.'
      : 'Excluded. The required track for this format is missing.';

  String get selectSamplesTitle =>
      isArabic ? 'اختيار العينات' : 'Choose samples';
  String get selectFormatTitle => isArabic ? 'صيغة الإخراج' : 'Output format';
  String get fixedPresetNote => isArabic
      ? 'تُطبَّق صيغة الإخراج المختارة على جميع الملفات المحددة.'
      : 'The selected output format applies to all selected files.';

  String get startConversion => isArabic ? 'بدء التحويل' : 'Start conversion';
  String get startingConversion => isArabic ? 'جارٍ البدء...' : 'Starting...';

  String get liveSummaryTitle =>
      isArabic ? 'ملخص المهام الحالية' : 'Live task summary';
  String liveSummaryCount(int activeCount) {
    final countText = bidiIsolate('$activeCount');
    return isArabic
        ? '$countText مهام قيد التشغيل أو الانتظار'
        : '$countText active or waiting tasks';
  }

  String get viewQueue => isArabic ? 'عرض قائمة الانتظار' : 'View queue';
  String get lastResultTitle =>
      isArabic ? 'آخر نتيجة ناجحة' : 'Last successful result';

  String get unavailableTitle =>
      isArabic ? 'التحويل غير متاح حالياً' : 'Converter unavailable';
  String get unavailableBody => isArabic
      ? 'خدمة التحويل غير متاحة حاليًا.'
      : 'The conversion service is currently unavailable.';

  String get streamWarningBody => isArabic
      ? 'انقطع بث التحديثات المباشرة مؤقتاً. يتم عرض آخر حالة معروفة.'
      : 'Live status stream was interrupted. Showing the latest known snapshot.';

  String get batchPartialTitle => isArabic
      ? 'تعذّر بدء تحويل بعض الملفات'
      : 'Some files could not be queued';

  String get queueEmptyTitle =>
      isArabic ? 'لا توجد مهام في الانتظار' : 'Queue is empty';
  String get queueEmptyBody => isArabic
      ? 'ابدأ تحويلًا جديدًا من الشاشة الرئيسية.'
      : 'Start a new conversion from Home.';
  String get goToHome => isArabic ? 'الانتقال إلى الرئيسية' : 'Go to Home';

  String get cancelAction => isArabic ? 'إلغاء' : 'Cancel';
  String get cancellingLabel => isArabic ? 'جارٍ الإلغاء...' : 'Cancelling...';
  String get lateCancelMessage => isArabic
      ? 'اكتملت المهمة قبل تنفيذ الإلغاء.'
      : 'The task finished before cancellation could take effect.';
  String get cancelFailedMessage => isArabic
      ? 'تعذر إلغاء المهمة. يرجى المحاولة مرة أخرى.'
      : 'Could not cancel the task. Please try again.';

  String get historyEmptyTitle =>
      isArabic ? 'لا توجد نتائج مكتملة بعد' : 'No completed results yet';
  String get historyEmptyBody => isArabic
      ? 'ستظهر التحويلات المكتملة أو الملغاة أو الفاشلة خلال هذه الجلسة هنا.'
      : 'Completed, cancelled, or failed conversions from this session will appear here.';

  String get filterAll => isArabic ? 'الكل' : 'All';
  String get filterSucceeded => isArabic ? 'ناجحة' : 'Succeeded';
  String get filterFailed => isArabic ? 'فاشلة' : 'Failed';
  String get filterCancelled => isArabic ? 'ملغاة' : 'Cancelled';

  String formatLabel(String format) =>
      bidiIsolate(format == 'both' ? 'MP4 + MP3' : format.toUpperCase());

  String percentLabel(double progress) =>
      bidiIsolate('${(progress * 100).round()}%');

  String sampleLabel(String sourceRef) {
    switch (sourceRef) {
      case SyntheticRefs.tone:
        return isArabic ? 'عينة نغمة قياسية' : 'Tone sample';
      case SyntheticRefs.slow:
        return isArabic ? 'عينة بطيئة طويلة' : 'Slow sample';
      case SyntheticRefs.missingTrack:
        return isArabic ? 'عينة بمسار مفقود' : 'Missing track sample';
      default:
        return sourceRef.startsWith('src_')
            ? unnamedRecording
            : (isArabic ? 'عينة اصطناعية' : 'Synthetic sample');
    }
  }

  String sampleDescription(String sourceRef) {
    switch (sourceRef) {
      case SyntheticRefs.tone:
        return isArabic
            ? 'تحويل سريع لنغمة اختبارية صالحة.'
            : 'Fast conversion of a valid test tone.';
      case SyntheticRefs.slow:
        return isArabic
            ? 'مهمة أطول لاختبار التقدم والإلغاء.'
            : 'Longer task for observing progress and cancellation.';
      case SyntheticRefs.missingTrack:
        return isArabic
            ? 'تختبر طريقة عرض أخطاء التحويل.'
            : 'Tests how conversion errors are shown.';
      default:
        return isArabic ? 'عينة اختبار اصطناعية.' : 'Synthetic test sample.';
    }
  }

  String stateLabel(AttemptState state) {
    switch (state) {
      case AttemptState.queued:
        return isArabic ? 'في الانتظار' : 'Waiting';
      case AttemptState.running:
        return isArabic ? 'قيد التحويل' : 'Converting';
      case AttemptState.cancelling:
        return isArabic ? 'جارٍ الإلغاء' : 'Cancelling';
      case AttemptState.succeeded:
        return isArabic ? 'مكتمل' : 'Succeeded';
      case AttemptState.failed:
        return isArabic ? 'فشل' : 'Failed';
      case AttemptState.cancelled:
        return isArabic ? 'ملغى' : 'Cancelled';
    }
  }

  String stageLabel(AttemptState state, String? stage) {
    final normalized = (stage ?? '').trim().toLowerCase();
    if (normalized.isEmpty) {
      return stateLabel(state);
    }
    switch (normalized) {
      case 'queued':
      case 'waiting':
      case 'pending':
        return isArabic ? 'في الانتظار' : 'Waiting in queue';
      case 'preparing':
      case 'prepare':
      case 'init':
      case 'initializing':
        return isArabic ? 'جارٍ التجهيز' : 'Preparing';
      case 'decoding':
      case 'decode':
        return isArabic ? 'فك الترميز' : 'Decoding';
      case 'encoding':
      case 'encode':
      case 'transcoding':
        return isArabic ? 'جارٍ الترميز' : 'Encoding';
      case 'muxing':
      case 'finalizing':
      case 'finalize':
      case 'committing':
        return isArabic ? 'إنهاء المخرج' : 'Finalizing output';
      case 'cancelling':
      case 'canceling':
        return isArabic ? 'جارٍ الإلغاء' : 'Cancelling';
      case 'cancelled':
      case 'canceled':
        return isArabic ? 'تم الإلغاء' : 'Cancelled';
      case 'succeeded':
      case 'completed':
      case 'done':
        return isArabic ? 'اكتمل التحويل' : 'Completed';
      case 'failed':
      case 'error':
        return isArabic ? 'فشل التحويل' : 'Failed';
      default:
        return stateLabel(state);
    }
  }

  String errorMessageForCode(String? code) {
    switch ((code ?? '').trim().toUpperCase()) {
      case 'CORRUPTLREC':
      case 'CORRUPT_LREC':
        return isArabic
            ? 'ملف LREC تالف أو مبتور.'
            : 'The LREC file is corrupt or truncated.';
      case 'UNSUPPORTEDLREC':
      case 'UNSUPPORTED_LREC':
      case 'INVALIDLRECFORMAT':
      case 'INVALID_LREC_FORMAT':
        return isArabic
            ? 'صيغة تسجيل LREC غير مدعومة.'
            : 'This LREC recording format is unsupported.';
      case 'DECODERLIMITEXCEEDED':
      case 'DECODER_LIMIT_EXCEEDED':
        return isArabic
            ? 'تجاوز الملف حدود الفحص أو التحويل.'
            : 'The file exceeded inspection or conversion limits.';
      case 'EMPTYINPUT':
        return isArabic ? 'الملف فارغ.' : 'The file is empty.';
      case 'PERMISSIONDENIED':
      case 'SOURCE_PERMISSION_DENIED':
      case 'OPENFAILED':
      case 'SOURCE_OPEN_FAILED':
        return isArabic
            ? 'تعذرت قراءة الملف. اختره مرة أخرى.'
            : 'The file could not be read. Select it again.';
      case 'AUDIO_DECODE_FAILED':
        return isArabic
            ? 'تعذّر فك صوت التسجيل.'
            : 'The recording audio could not be decoded.';
      case 'NOMEDIATRACKS':
      case 'MISSING_AUDIO_TRACK':
      case 'MISSING_SCREEN_TRACK':
      case 'MISSING_REQUIRED_TRACK':
        return isArabic
            ? 'الملف المحدد يفتقد مسار صوت أو فيديو مطلوبًا.'
            : 'The selected file is missing a required audio or video track.';
      case 'ENCODING_FAILED':
        return isArabic
            ? 'فشل التحويل أثناء ترميز الوسائط.'
            : 'Conversion failed while encoding the media.';
      case 'OUTPUT_CONFLICT':
        return isArabic
            ? 'يوجد مخرج بنفس الوجهة مسبقاً.'
            : 'An output with the same target already exists.';
      case 'ID_CONFLICT':
        return isArabic
            ? 'توجد مهمة بنفس المعرّف مسبقاً.'
            : 'A task with the same identifier already exists.';
      case 'OUTPUT_COMMIT_FAILED':
        return isArabic
            ? 'تعذر حفظ المخرج المحوّل.'
            : 'Could not save the converted output.';
      case 'CLEANUP_FAILED':
        return isArabic
            ? 'اكتمل التحويل، لكن تعذر تنظيف الملفات المؤقتة.'
            : 'Conversion finished, but temporary cleanup failed.';
      case 'BRIDGE_UNAVAILABLE':
        return isArabic
            ? 'خدمة التحويل الأصلية غير متوفرة حالياً.'
            : 'The native converter service is currently unavailable.';
      case 'SYNTHETIC_DISABLED':
        return isArabic
            ? 'الوضع الاصطناعي غير مفعّل في هذا الإصدار.'
            : 'Synthetic mode is disabled in this build.';
      case 'CONTRACT_MISMATCH':
        return isArabic
            ? 'إصدار الجسر الأصلي غير متوافق مع التطبيق.'
            : 'The native bridge contract version is incompatible.';
      case 'CAPACITY_EXCEEDED':
        return isArabic
            ? 'قائمة انتظار التحويل ممتلئة. انتظر انتهاء مهمة وحاول مجدداً.'
            : 'The conversion queue is full. Wait for a task to finish and try again.';
      case 'UNSUPPORTED_FORMAT':
      case 'INVALID_FORMAT':
        return isArabic
            ? 'صيغة الإخراج المطلوبة غير مدعومة.'
            : 'The selected output format is not supported.';
      case 'INVALID_SOURCE':
      case 'INVALID_ARGUMENT':
      case 'INVALID_REQUEST':
        return isArabic
            ? 'الملف أو الإعدادات المحددة غير صالحة.'
            : 'The selected file or options are not valid.';
      case 'CANCEL_REJECTED':
      case 'JOB_NOT_FOUND':
        return isArabic
            ? 'تعذر تحديث حالة المهمة المطلوبة.'
            : 'Could not update the requested task.';
      default:
        return isArabic
            ? 'تعذر إكمال التحويل. يرجى المحاولة مرة أخرى.'
            : 'The conversion could not be completed. Please try again.';
    }
  }

  String formatDurationMs(int durationMs) {
    final totalSeconds = (durationMs / 1000).round().clamp(0, 86400);
    final minutes = totalSeconds ~/ 60;
    final seconds = totalSeconds % 60;
    final formatted =
        '${minutes.toString().padLeft(2, '0')}:${seconds.toString().padLeft(2, '0')}';
    return bidiIsolate(formatted);
  }

  String formatSizeBytes(int sizeBytes) {
    if (sizeBytes < 1024) {
      return bidiIsolate('$sizeBytes B');
    }
    if (sizeBytes < 1024 * 1024) {
      final kb = (sizeBytes / 1024).toStringAsFixed(1);
      return bidiIsolate('$kb KB');
    }
    final mb = (sizeBytes / (1024 * 1024)).toStringAsFixed(2);
    return bidiIsolate('$mb MB');
  }
}

class _ConversionL10nDelegate extends LocalizationsDelegate<ConversionL10n> {
  const _ConversionL10nDelegate();

  @override
  bool isSupported(Locale locale) =>
      locale.languageCode == 'en' || locale.languageCode == 'ar';

  @override
  Future<ConversionL10n> load(Locale locale) async => ConversionL10n(locale);

  @override
  bool shouldReload(_ConversionL10nDelegate old) => false;
}
