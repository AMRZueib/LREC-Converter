import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lrecconverter/app/welcome_screen.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';

Future<void> openConversionShell(WidgetTester tester) async {
  final home = find.byKey(ConversionKeys.navHome);
  final skip = find.descendant(
    of: find.byType(WelcomeScreen),
    matching: find.byType(TextButton),
  );
  final deadline = DateTime.now().add(const Duration(seconds: 20));
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 200));
    if (home.evaluate().isNotEmpty) return;
    if (skip.evaluate().isNotEmpty) {
      await tester.ensureVisible(skip);
      await tester.pump(const Duration(milliseconds: 700));
      if (skip.hitTestable().evaluate().isNotEmpty) await tester.tap(skip);
    }
  }
  throw TestFailure('Timed out waiting for the conversion shell.');
}
