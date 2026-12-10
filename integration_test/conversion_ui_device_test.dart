import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:lrecconverter/app/app.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';

import 'fixtures/open_conversion_shell.dart';

Future<void> _pumpUntilFound(
  WidgetTester tester,
  Finder finder, {
  Duration timeout = const Duration(seconds: 20),
  Duration step = const Duration(milliseconds: 200),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(step);
    if (finder.evaluate().isNotEmpty) {
      return;
    }
  }
  throw TestFailure('Timed out waiting for finder: $finder');
}

Future<void> _pumpUntilGone(
  WidgetTester tester,
  Finder finder, {
  Duration timeout = const Duration(seconds: 30),
  Duration step = const Duration(milliseconds: 200),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(step);
    if (finder.evaluate().isEmpty) {
      return;
    }
  }
  throw TestFailure('Timed out waiting for finder to disappear: $finder');
}

Finder _findHistoryItems() {
  return find.byWidgetPredicate(
    (widget) =>
        widget.key is ValueKey<String> &&
        (widget.key! as ValueKey<String>).value.startsWith('history_item_'),
  );
}

Finder _findQueueCancelButtons() {
  return find.byWidgetPredicate(
    (widget) =>
        widget.key is ValueKey<String> &&
        (widget.key! as ValueKey<String>).value.startsWith('queue_cancel_'),
  );
}

Future<void> _ensureAndTap(WidgetTester tester, Finder finder) async {
  await tester.ensureVisible(finder);
  await tester.pump(const Duration(milliseconds: 100));
  await tester.tap(finder);
  await tester.pump(const Duration(milliseconds: 100));
}

Future<void> _scrollToVisible(
  WidgetTester tester,
  Finder finder, {
  int maxScrolls = 15,
}) async {
  if (finder.evaluate().isNotEmpty) {
    return;
  }
  final scrollables = find.byType(Scrollable);
  if (scrollables.evaluate().isEmpty) {
    return;
  }
  try {
    await tester.scrollUntilVisible(
      finder,
      200,
      scrollable: scrollables.first,
      maxScrolls: maxScrolls,
    );
  } on StateError {
    await tester.scrollUntilVisible(
      finder,
      -200,
      scrollable: scrollables.first,
      maxScrolls: maxScrolls,
    );
  }
}

Future<void> _scrollToAndTap(
  WidgetTester tester,
  Finder finder, {
  int maxScrolls = 15,
}) async {
  await _scrollToVisible(tester, finder, maxScrolls: maxScrolls);
  await _ensureAndTap(tester, finder);
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'real bridge synthetic tone, missingTrack, slow cancel, mp3, and history',
    (tester) async {
      tester.platformDispatcher.localeTestValue = const Locale('en');
      addTearDown(tester.platformDispatcher.clearLocaleTestValue);
      await tester.pumpWidget(const LrecConverterApp());
      await openConversionShell(tester);

      // Wait for capabilities load to finish on Home.
      await _pumpUntilFound(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );

      // 1. Run tone + missingTrack in MP4 (tone is selected by default).
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.missingTrack)),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.formatOption('mp4')),
      );

      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );

      // Short conversions may complete before Queue tab draws; verify durable History cards.
      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHistory));

      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('succeeded')),
      );
      await _pumpUntilFound(
        tester,
        _findHistoryItems(),
        timeout: const Duration(seconds: 45),
      );
      expect(find.byKey(ConversionKeys.historyEmptyState), findsNothing);
      expect(
        find.descendant(
          of: _findHistoryItems(),
          matching: find.textContaining('MP4'),
        ),
        findsWidgets,
      );

      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('failed')),
      );
      await _pumpUntilFound(
        tester,
        _findHistoryItems(),
        timeout: const Duration(seconds: 45),
      );
      expect(find.byKey(ConversionKeys.historyEmptyState), findsNothing);
      expect(
        find.descendant(
          of: _findHistoryItems(),
          matching: find.text(
            'The selected sample is missing a required audio or video track.',
          ),
        ),
        findsWidgets,
      );

      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('all')),
      );

      // 2. Return Home, deselect tone & missingTrack, select slow alone, and cancel it.
      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHome));

      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.tone)),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.missingTrack)),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.slow)),
      );

      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );
      await _pumpUntilFound(tester, find.byType(LinearProgressIndicator));
      await _pumpUntilFound(tester, _findQueueCancelButtons());

      await _ensureAndTap(tester, _findQueueCancelButtons().first);
      await _pumpUntilGone(
        tester,
        find.byType(LinearProgressIndicator),
        timeout: const Duration(seconds: 20),
      );

      // Verify explicit cancelled row in History.
      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHistory));
      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('cancelled')),
      );
      await _pumpUntilFound(
        tester,
        _findHistoryItems(),
        timeout: const Duration(seconds: 20),
      );
      expect(find.byKey(ConversionKeys.historyEmptyState), findsNothing);
      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('all')),
      );

      // 3. Run successful MP3 conversion with tone alone.
      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHome));
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.slow)),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.sampleOption(SyntheticRefs.tone)),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.formatOption('mp3')),
      );
      await _scrollToAndTap(
        tester,
        find.byKey(ConversionKeys.startConversionButton),
      );

      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHistory));
      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyStatusFilter('succeeded')),
      );
      await _ensureAndTap(
        tester,
        find.byKey(ConversionKeys.historyFormatFilter('mp3')),
      );
      await _pumpUntilFound(
        tester,
        _findHistoryItems(),
        timeout: const Duration(seconds: 45),
      );
      expect(
        find.descendant(
          of: _findHistoryItems(),
          matching: find.textContaining('MP3'),
        ),
        findsWidgets,
      );

      // 4. Verify Home live summary / last result card is present.
      await _ensureAndTap(tester, find.byKey(ConversionKeys.navHome));
      await _scrollToVisible(
        tester,
        find.byKey(ConversionKeys.homeLastResultCard),
      );
      await _pumpUntilFound(
        tester,
        find.byKey(ConversionKeys.homeLastResultCard),
      );
      await tester.ensureVisible(find.byKey(ConversionKeys.homeLastResultCard));
      expect(find.byKey(ConversionKeys.homeLastResultCard), findsOneWidget);
    },
  );
}
