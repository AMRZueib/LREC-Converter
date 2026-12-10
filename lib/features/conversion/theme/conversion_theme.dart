import 'package:flutter/material.dart';

/// Material 3 Indigo identity theme tokens and ThemeData builders.
abstract final class ConversionTheme {
  // Light palette
  static const Color lightPrimary = Color(0xFF3949AB);
  static const Color lightScaffold = Color(0xFFF8FAFC);
  static const Color lightCard = Color(0xFFFFFFFF);
  static const Color lightBorder = Color(0xFFE2E8F0);
  static const Color lightInk = Color(0xFF0F172A);
  static const Color lightSecondary = Color(0xFF475569);
  static const Color lightTint = Color(0xFFE0E7FF);

  // Dark palette
  static const Color darkPrimary = Color(0xFFA5B4FC);
  static const Color darkScaffold = Color(0xFF0F172A);
  static const Color darkCard = Color(0xFF1E293B);
  static const Color darkBorder = Color(0xFF334155);
  static const Color darkInk = Color(0xFFF8FAFC);
  static const Color darkSecondary = Color(0xFFCBD5E1);
  static const Color darkTint = Color(0xFF312E81);

  static ThemeData light() {
    final scheme = ColorScheme.fromSeed(
      seedColor: lightPrimary,
      brightness: Brightness.light,
      primary: lightPrimary,
      onPrimary: Colors.white,
      primaryContainer: lightTint,
      onPrimaryContainer: lightInk,
      surface: lightCard,
      onSurface: lightInk,
      onSurfaceVariant: lightSecondary,
      outline: lightBorder,
      outlineVariant: lightBorder,
    );

    return _buildTheme(
      scheme: scheme,
      scaffold: lightScaffold,
      card: lightCard,
      border: lightBorder,
      ink: lightInk,
      secondary: lightSecondary,
      tint: lightTint,
    );
  }

  static ThemeData dark() {
    final scheme = ColorScheme.fromSeed(
      seedColor: darkPrimary,
      brightness: Brightness.dark,
      primary: darkPrimary,
      onPrimary: darkScaffold,
      primaryContainer: darkTint,
      onPrimaryContainer: darkInk,
      surface: darkCard,
      onSurface: darkInk,
      onSurfaceVariant: darkSecondary,
      outline: darkBorder,
      outlineVariant: darkBorder,
    );

    return _buildTheme(
      scheme: scheme,
      scaffold: darkScaffold,
      card: darkCard,
      border: darkBorder,
      ink: darkInk,
      secondary: darkSecondary,
      tint: darkTint,
    );
  }

  static ThemeData _buildTheme({
    required ColorScheme scheme,
    required Color scaffold,
    required Color card,
    required Color border,
    required Color ink,
    required Color secondary,
    required Color tint,
  }) {
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: scaffold,
      appBarTheme: AppBarTheme(
        backgroundColor: scaffold,
        foregroundColor: ink,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        scrolledUnderElevation: 0,
        centerTitle: false,
        titleTextStyle: TextStyle(
          color: ink,
          fontSize: 20,
          fontWeight: FontWeight.w700,
          letterSpacing: -0.2,
        ),
      ),
      cardTheme: CardThemeData(
        color: card,
        elevation: 0,
        margin: EdgeInsets.zero,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(16),
          side: BorderSide(color: border),
        ),
      ),
      navigationBarTheme: NavigationBarThemeData(
        backgroundColor: card,
        elevation: 0,
        indicatorColor: tint,
        iconTheme: WidgetStateProperty.resolveWith((states) {
          final selected = states.contains(WidgetState.selected);
          return IconThemeData(color: selected ? scheme.primary : secondary);
        }),
        labelTextStyle: WidgetStateProperty.resolveWith((states) {
          final selected = states.contains(WidgetState.selected);
          return TextStyle(
            fontSize: 12,
            fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
            color: selected ? scheme.primary : secondary,
          );
        }),
      ),
      dividerTheme: DividerThemeData(color: border, thickness: 1),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          minimumSize: const Size(48, 48),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(12),
          ),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: const Size(48, 48),
          side: BorderSide(color: border),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(12),
          ),
        ),
      ),
      chipTheme: ChipThemeData(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
        side: BorderSide(color: border),
      ),
    );
  }
}
