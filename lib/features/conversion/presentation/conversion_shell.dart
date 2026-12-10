import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/app/github_update_actions.dart';
import 'package:lrecconverter/features/conversion/application/conversion_controller.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/features/conversion/presentation/screens/history_screen.dart';
import 'package:lrecconverter/features/conversion/presentation/screens/home_screen.dart';
import 'package:lrecconverter/features/conversion/presentation/screens/queue_screen.dart';
import 'package:lrecconverter/features/conversion/presentation/widgets/settings_sheet.dart';
import 'package:lrecconverter/features/exporting/save_outputs_dialog.dart';
import 'package:lrecconverter/features/importing/lrec_import_controller.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Main app shell with AppBar, Settings sheet trigger, lifecycle resume
/// synchronization, and 3-tab Material 3 NavigationBar.
class ConversionShell extends ConsumerStatefulWidget {
  const ConversionShell({super.key});

  @override
  ConsumerState<ConversionShell> createState() => _ConversionShellState();
}

class _ConversionShellState extends ConsumerState<ConversionShell>
    with WidgetsBindingObserver {
  bool _openingCompletion = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    outputSaveChannel.setMethodCallHandler((call) async {
      if (call.method == 'completionOpened') {
        await _openPendingCompletion();
      }
    });
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _openPendingCompletion();
      if (mounted) _checkGithubOnLaunch();
    });
  }

  Future<void> _checkGithubOnLaunch() async {
    if (!ref.read(appSettingsProvider).automaticGithubUpdates) return;
    final version = await ref.read(githubVersionProvider.future);
    if (mounted && version != null) {
      await checkGithubUpdate(context, ref, version, automatic: true);
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    outputSaveChannel.setMethodCallHandler(null);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      ref.read(conversionControllerProvider.notifier).onAppResumed();
      _openPendingCompletion();
    }
  }

  Future<void> _openPendingCompletion() async {
    if (_openingCompletion || !mounted) return;
    _openingCompletion = true;
    try {
      final attemptId = await outputSaveChannel.invokeMethod<String>(
        'getPendingSaveAttempt',
      );
      if (attemptId == null || !mounted) return;
      await ref.read(conversionControllerProvider.notifier).refresh();
      if (!mounted) return;
      final state = ref.read(conversionControllerProvider);
      final target = state.attempts[attemptId];
      if (target == null ||
          target.state != AttemptState.succeeded ||
          !target.sourceRef.startsWith('src_')) {
        return;
      }
      final group = state.orderedAttempts
          .where((attempt) => shareConversionGroup(target, attempt))
          .toList();
      ref.read(selectedTabProvider.notifier).selectTab(2);
      if (group.any((attempt) => !attempt.state.isTerminal)) return;
      final item = ref
          .read(lrecImportControllerProvider)
          .importedItems
          .where((item) => item.sourceRef == target.sourceRef)
          .firstOrNull;
      await showSaveOutputs(
        context,
        attempts: group,
        suggestedName: item?.displayName,
      );
    } on MissingPluginException {
      // Non-Android hosts can still browse history.
    } on PlatformException {
      // History remains available if the notification cannot be resolved.
    } finally {
      _openingCompletion = false;
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = ConversionL10n.of(context);
    final selectedTab = ref.watch(selectedTabProvider);
    final activeCount = ref.watch(
      conversionControllerProvider.select((s) => s.activeAttempts.length),
    );

    ref.listen<ConversionNoticeType?>(
      conversionControllerProvider.select((s) => s.notice),
      (previous, next) {
        if (next == null || !mounted) return;
        final message = switch (next) {
          ConversionNoticeType.lateCancel => l10n.lateCancelMessage,
          ConversionNoticeType.cancelFailed => l10n.cancelFailedMessage,
          ConversionNoticeType.bridgeUnavailable => l10n.unavailableTitle,
        };
        ScaffoldMessenger.of(context)
          ..hideCurrentSnackBar()
          ..showSnackBar(SnackBar(content: Text(message)));
        ref.read(conversionControllerProvider.notifier).clearNotice();
      },
    );

    return Scaffold(
      appBar: AppBar(
        title: Text(l10n.appTitle),
        actions: [
          IconButton(
            key: ConversionKeys.settingsButton,
            tooltip: l10n.settingsTitle,
            icon: const Icon(Icons.settings_outlined),
            onPressed: () {
              showModalBottomSheet<void>(
                context: context,
                isScrollControlled: true,
                useSafeArea: true,
                showDragHandle: true,
                constraints: BoxConstraints(
                  maxHeight: MediaQuery.sizeOf(context).height * 0.85,
                ),
                builder: (_) => const SettingsSheet(),
              );
            },
          ),
        ],
      ),
      body: IndexedStack(
        index: selectedTab,
        children: const <Widget>[HomeScreen(), QueueScreen(), HistoryScreen()],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: selectedTab,
        onDestinationSelected: (index) =>
            ref.read(selectedTabProvider.notifier).selectTab(index),
        destinations: <NavigationDestination>[
          NavigationDestination(
            key: ConversionKeys.navHome,
            icon: const Icon(Icons.home_outlined),
            selectedIcon: const Icon(Icons.home),
            label: l10n.tabHome,
          ),
          NavigationDestination(
            key: ConversionKeys.navQueue,
            icon: Badge(
              isLabelVisible: activeCount > 0,
              label: Text(ConversionL10n.bidiIsolate('$activeCount')),
              child: const Icon(Icons.layers_outlined),
            ),
            selectedIcon: Badge(
              isLabelVisible: activeCount > 0,
              label: Text(ConversionL10n.bidiIsolate('$activeCount')),
              child: const Icon(Icons.layers),
            ),
            label: l10n.tabQueue,
          ),
          NavigationDestination(
            key: ConversionKeys.navHistory,
            icon: const Icon(Icons.history_outlined),
            selectedIcon: const Icon(Icons.history),
            label: l10n.tabHistory,
          ),
        ],
      ),
    );
  }
}
