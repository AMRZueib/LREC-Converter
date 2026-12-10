import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/app/welcome_screen.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_shell.dart';
import 'package:lrecconverter/features/conversion/theme/conversion_theme.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Root application widget for LREC Converter.
class LrecConverterApp extends StatelessWidget {
  const LrecConverterApp({super.key, this.bridgeClient});

  /// Optional bridge injection seam for tests; defaults to a single
  /// [NativeBridgeClient] created by [nativeBridgeClientProvider].
  final NativeBridgeClient? bridgeClient;

  @override
  Widget build(BuildContext context) {
    return ProviderScope(
      overrides: [
        if (bridgeClient != null)
          nativeBridgeClientProvider.overrideWithValue(bridgeClient!),
      ],
      child: const _LrecConverterAppView(),
    );
  }
}

class _LrecConverterAppView extends ConsumerWidget {
  const _LrecConverterAppView();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(appSettingsProvider);

    return MaterialApp(
      debugShowCheckedModeBanner: false,
      onGenerateTitle: (context) => ConversionL10n.of(context).appTitle,
      theme: ConversionTheme.light(),
      darkTheme: ConversionTheme.dark(),
      themeMode: settings.themeMode,
      locale: settings.localeMode.locale,
      supportedLocales: const <Locale>[Locale('en'), Locale('ar')],
      localizationsDelegates: const <LocalizationsDelegate<dynamic>>[
        ConversionL10n.delegate,
        GlobalMaterialLocalizations.delegate,
        GlobalWidgetsLocalizations.delegate,
        GlobalCupertinoLocalizations.delegate,
      ],
      home: switch (settings.setupStatus) {
        AppSetupStatus.loading => const _StartupScreen(),
        AppSetupStatus.welcome => WelcomeScreen(
          onFinish: ref.read(appSettingsProvider.notifier).finishSetup,
        ),
        AppSetupStatus.complete => const ConversionShell(),
      },
    );
  }
}

class _StartupScreen extends StatelessWidget {
  const _StartupScreen();

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ClipRRect(
              borderRadius: BorderRadius.circular(24),
              child: Image.asset(
                'assets/branding/lrec_logo.png',
                width: 104,
                height: 104,
                excludeFromSemantics: true,
              ),
            ),
            const SizedBox(height: 16),
            Text(
              ConversionL10n.of(context).appTitle,
              style: Theme.of(context).textTheme.headlineSmall,
            ),
          ],
        ),
      ),
    );
  }
}
