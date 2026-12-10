import 'package:flutter/foundation.dart';

/// Stable widget keys for conversion UI controls, navigation, filters, and rows.
abstract final class ConversionKeys {
  static const Key navHome = ValueKey<String>('nav_home');
  static const Key navQueue = ValueKey<String>('nav_queue');
  static const Key navHistory = ValueKey<String>('nav_history');

  static const Key settingsButton = ValueKey<String>('settings_button');
  static const Key settingsSheet = ValueKey<String>('settings_sheet');

  static const Key localeSystem = ValueKey<String>('locale_system');
  static const Key localeEn = ValueKey<String>('locale_en');
  static const Key localeAr = ValueKey<String>('locale_ar');

  static const Key themeSystem = ValueKey<String>('theme_system');
  static const Key themeLight = ValueKey<String>('theme_light');
  static const Key themeDark = ValueKey<String>('theme_dark');

  static const Key refreshButton = ValueKey<String>('refresh_button');
  static const Key retryBridgeButton = ValueKey<String>('retry_bridge_button');
  static const Key unavailableBanner = ValueKey<String>('unavailable_banner');
  static const Key streamWarningBanner = ValueKey<String>(
    'stream_warning_banner',
  );

  static const Key startConversionButton = ValueKey<String>(
    'start_conversion_button',
  );
  static const Key homeLiveSummaryCard = ValueKey<String>(
    'home_live_summary_card',
  );
  static const Key homeLastResultCard = ValueKey<String>(
    'home_last_result_card',
  );
  static const Key homeBatchFeedbackCard = ValueKey<String>(
    'home_batch_feedback_card',
  );

  static const Key queueEmptyState = ValueKey<String>('queue_empty_state');
  static const Key queueGoHomeButton = ValueKey<String>('queue_go_home_button');

  static const Key historyEmptyState = ValueKey<String>('history_empty_state');

  static Key sampleOption(String sourceRef) =>
      ValueKey<String>('sample_$sourceRef');

  static Key formatOption(String format) => ValueKey<String>('format_$format');

  static Key queueItem(String attemptId) =>
      ValueKey<String>('queue_item_$attemptId');

  static Key queueProgress(String attemptId) =>
      ValueKey<String>('queue_progress_$attemptId');

  static Key queueCancelButton(String attemptId) =>
      ValueKey<String>('queue_cancel_$attemptId');

  static Key historyFormatFilter(String format) =>
      ValueKey<String>('history_format_$format');

  static Key historyStatusFilter(String status) =>
      ValueKey<String>('history_status_$status');

  static Key historyItem(String attemptId) =>
      ValueKey<String>('history_item_$attemptId');
}
