import 'package:flutter/widgets.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';

import 'playback_models.dart';

/// Localization helper for the playback feature, delegating locale detection
/// and shared formatting to [ConversionL10n].
class PlaybackL10n {
  PlaybackL10n._(this._base);

  final ConversionL10n _base;

  static PlaybackL10n of(BuildContext context) {
    return PlaybackL10n._(ConversionL10n.of(context));
  }

  bool get isArabic => _base.isArabic;

  String formatDurationMs(int ms) => _base.formatDurationMs(ms);

  String isolate(String text) => ConversionL10n.bidiIsolate(text);

  String get loadingMedia =>
      isArabic ? 'جارٍ تجهيز التشغيل...' : 'Preparing playback...';

  String get playLabel => isArabic ? 'تشغيل' : 'Play';

  String get pauseLabel => isArabic ? 'إيقاف مؤقت' : 'Pause';

  String get replayLabel => isArabic ? 'إعادة التشغيل' : 'Replay';

  String get seekBackward10sLabel =>
      isArabic ? 'ترجيع 10 ثوانٍ' : 'Rewind 10 seconds';

  String get seekForward10sLabel =>
      isArabic ? 'تقديم 10 ثوانٍ' : 'Forward 10 seconds';

  String get fullscreenLabel => isArabic ? 'ملء الشاشة' : 'Full screen';

  String get exitFullscreenLabel =>
      isArabic ? 'إنهاء ملء الشاشة' : 'Exit full screen';

  String get retryLabel => isArabic ? 'إعادة المحاولة' : 'Retry';

  String get audioCardTitle => isArabic ? 'تشغيل الصوت' : 'Audio Playback';

  String get audioCardSubtitle =>
      isArabic ? 'مسار صوتي جاهز للتشغيل' : 'Audio track ready to play';

  String get emptyStateLabel => isArabic
      ? 'لا توجد وسائط جاهزة للتشغيل.'
      : 'No media ready for playback.';

  String get timelineLabel => isArabic ? 'شريط التقدم' : 'Playback timeline';

  String errorMessage(PlaybackErrorCode? code) {
    switch (code) {
      case PlaybackErrorCode.playbackDisabled:
        return isArabic
            ? 'التشغيل الداخلي معطّل في هذا البناء.'
            : 'In-app playback is disabled in this build.';
      case PlaybackErrorCode.missingRequiredTrack:
        return isArabic
            ? 'المسار المطلوب غير متوفر للمعاينة.'
            : 'The required track is unavailable for preview.';
      case PlaybackErrorCode.outputUnavailable:
        return isArabic
            ? 'الملف الناتج غير متاح للتشغيل.'
            : 'This output file is unavailable for playback.';
      case PlaybackErrorCode.previewFailed:
        return isArabic
            ? 'تعذر إنشاء المعاينة الاصطناعية.'
            : 'Unable to generate synthetic preview.';
      case PlaybackErrorCode.invalidRequest:
        return isArabic ? 'طلب تشغيل غير صالح.' : 'Invalid playback request.';
      case PlaybackErrorCode.playbackFailed:
      case null:
        return isArabic ? 'تعذر تشغيل الوسائط.' : 'Unable to play media.';
    }
  }
}
