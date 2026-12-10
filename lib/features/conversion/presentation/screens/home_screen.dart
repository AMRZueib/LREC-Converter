import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/features/conversion/application/conversion_controller.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_swipe_action.dart';
import 'package:lrecconverter/features/conversion/presentation/widgets/branded_home_header.dart';
import 'package:lrecconverter/features/importing/lrec_import_controller.dart';
import 'package:lrecconverter/features/playback/playback_screen.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Home screen: synthetic converter intro, sample selection, format choice,
/// start action, live task summary, and last successful result.
class HomeScreen extends ConsumerWidget {
  const HomeScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = ConversionL10n.of(context);
    final theme = Theme.of(context);
    final conversionState = ref.watch(conversionControllerProvider);
    final formState = ref.watch(conversionFormProvider);
    final imports = ref.watch(lrecImportControllerProvider);
    final importController = ref.read(lrecImportControllerProvider.notifier);
    final controller = ref.read(conversionControllerProvider.notifier);
    final formNotifier = ref.read(conversionFormProvider.notifier);

    final availableSources = conversionState.availableSources;
    final availableFormats = conversionState.availableFormats;
    final activeAttempts = conversionState.activeAttempts;
    final lastSucceeded = conversionState.lastSucceededAttempt;
    final selectedFormats = requestedOutputFormats(formState.selectedFormat);
    final showSyntheticIntro =
        conversionState.isSyntheticAvailable &&
        !conversionState.isImportAvailable;

    final selectedValidSources = [
      ...formState.selectedSources.where(availableSources.contains),
      if (conversionState.isImportAvailable)
        for (final item in imports.importedItems)
          if (selectedFormats.any(item.supportsFormat)) item.sourceRef!,
    ];

    final canStart =
        (conversionState.isSyntheticAvailable ||
            conversionState.isImportAvailable) &&
        !imports.isImporting &&
        !conversionState.isLoading &&
        !conversionState.isStartingBatch &&
        selectedValidSources.isNotEmpty &&
        availableFormats.contains(formState.selectedFormat);

    return RefreshIndicator(
      onRefresh: controller.refresh,
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsetsDirectional.fromSTEB(16, 12, 16, 24),
        children: [
          BrandedHomeHeader(
            title: showSyntheticIntro ? l10n.homeSyntheticTitle : l10n.appTitle,
            subtitle: showSyntheticIntro
                ? l10n.homeSyntheticSubtitle
                : l10n.homeImportSubtitle,
            action: conversionState.isImportAvailable
                ? FilledButton.tonalIcon(
                    onPressed: imports.isImporting
                        ? null
                        : importController.pickAndImport,
                    icon: const Icon(Icons.folder_open_outlined),
                    label: Text(
                      imports.isImporting
                          ? l10n.inspectingSources
                          : l10n.selectLrecFiles,
                    ),
                  )
                : null,
          ),
          const SizedBox(height: 12),
          if (conversionState.isLoading)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 24),
              child: Center(child: CircularProgressIndicator()),
            )
          else if (conversionState.bridgeUnavailable ||
              (!conversionState.isSyntheticAvailable &&
                  !conversionState.isImportAvailable)) ...[
            _UnavailableCard(
              l10n: l10n,
              theme: theme,
              errorCode: conversionState.bridgeErrorCode,
              isRefreshing: conversionState.isRefreshing,
              onRetry: controller.refresh,
            ),
            const SizedBox(height: 12),
          ] else ...[
            if (conversionState.streamWarningCode != null) ...[
              _StreamWarningCard(
                l10n: l10n,
                theme: theme,
                isRefreshing: conversionState.isRefreshing,
                onRefresh: controller.refresh,
              ),
              const SizedBox(height: 12),
            ],
            if (conversionState.batchErrors.isNotEmpty) ...[
              _BatchFeedbackCard(
                l10n: l10n,
                theme: theme,
                errors: conversionState.batchErrors,
                onDismiss: controller.clearBatchErrors,
              ),
              const SizedBox(height: 12),
            ],
            if (conversionState.isImportAvailable) ...[
              for (final item in imports.importedItems)
                Card(
                  child: ListTile(
                    leading: const Icon(Icons.video_file_outlined),
                    title: Text(
                      item.displayName ?? l10n.unnamedRecording,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    subtitle: !selectedFormats.any(item.supportsFormat)
                        ? Text(l10n.requiredImportTrackMissing)
                        : !selectedFormats.every(item.supportsFormat)
                        ? Text(
                            l10n.isArabic
                                ? 'الصيغة المتاحة: ${l10n.formatLabel(selectedFormats.firstWhere(item.supportsFormat))}'
                                : 'Available format: ${l10n.formatLabel(selectedFormats.firstWhere(item.supportsFormat))}',
                          )
                        : item.dimensions != null
                        ? Text(
                            ConversionL10n.bidiIsolate(
                              '${item.dimensions!.width}×${item.dimensions!.height}',
                            ),
                          )
                        : null,
                  ),
                ),
              for (final item in imports.lastBatchFailures)
                ListTile(
                  leading: const Icon(Icons.warning_amber_outlined),
                  title: Text(item.displayName ?? l10n.unnamedRecording),
                  subtitle: Text(
                    l10n.errorMessageForCode(
                      item.failureCode?.name ?? 'INVALID_INPUT',
                    ),
                  ),
                ),
              if (imports.platformErrorCode != null)
                Text(l10n.errorMessageForCode(imports.platformErrorCode!)),
              const SizedBox(height: 12),
            ],
            if (conversionState.isSyntheticAvailable) ...[
              _SampleSelectionCard(
                l10n: l10n,
                theme: theme,
                availableSources: availableSources,
                selectedSources: selectedValidSources,
                onToggle: formNotifier.toggleSource,
              ),
              const SizedBox(height: 12),
            ],
            _FormatSelectionCard(
              l10n: l10n,
              theme: theme,
              availableFormats: availableFormats,
              selectedFormat: formState.selectedFormat,
              onSelect: formNotifier.selectFormat,
            ),
            const SizedBox(height: 16),
            FilledButton.icon(
              key: ConversionKeys.startConversionButton,
              onPressed: canStart
                  ? () async {
                      final accepted = await controller.startBatch(
                        selectedSources: selectedValidSources,
                        format: formState.selectedFormat,
                      );
                      if (accepted &&
                          context.mounted &&
                          !conversionState.isImportAvailable) {
                        ref.read(selectedTabProvider.notifier).selectTab(1);
                      }
                    }
                  : null,
              icon: conversionState.isStartingBatch
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.play_arrow_outlined),
              label: Text(
                conversionState.isStartingBatch
                    ? l10n.startingConversion
                    : l10n.startConversion,
              ),
            ),
          ],
          if (activeAttempts.isNotEmpty) ...[
            const SizedBox(height: 16),
            _LiveSummaryCard(
              l10n: l10n,
              theme: theme,
              activeCount: activeAttempts.length,
              onViewQueue: () =>
                  ref.read(selectedTabProvider.notifier).selectTab(1),
            ),
            for (final attempt in activeAttempts)
              _InlineActiveAttemptRow(
                key: ValueKey('active_${attempt.attemptId}'),
                attempt: attempt,
                sourceLabel:
                    imports.importedItems
                        .where((item) => item.sourceRef == attempt.sourceRef)
                        .firstOrNull
                        ?.displayName ??
                    l10n.sampleLabel(attempt.sourceRef),
                isCancelling: conversionState.cancellingAttemptKeys.contains(
                  attempt.attemptId,
                ),
                onCancel: () => controller.cancelConversion(attempt),
              ),
          ],
          if (lastSucceeded != null) ...[
            const SizedBox(height: 12),
            _LastResultCard(l10n: l10n, theme: theme, attempt: lastSucceeded),
          ],
        ],
      ),
    );
  }
}

class _UnavailableCard extends StatelessWidget {
  const _UnavailableCard({
    required this.l10n,
    required this.theme,
    required this.errorCode,
    required this.isRefreshing,
    required this.onRetry,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final String? errorCode;
  final bool isRefreshing;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    final detail = errorCode != null
        ? l10n.errorMessageForCode(errorCode)
        : l10n.unavailableBody;

    return Card(
      key: ConversionKeys.unavailableBanner,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.cloud_off_outlined, color: theme.colorScheme.error),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    l10n.unavailableTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              detail,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 12),
            OutlinedButton.icon(
              key: ConversionKeys.retryBridgeButton,
              onPressed: isRefreshing ? null : onRetry,
              icon: const Icon(Icons.refresh_outlined),
              label: Text(l10n.retry),
            ),
          ],
        ),
      ),
    );
  }
}

class _StreamWarningCard extends StatelessWidget {
  const _StreamWarningCard({
    required this.l10n,
    required this.theme,
    required this.isRefreshing,
    required this.onRefresh,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final bool isRefreshing;
  final VoidCallback onRefresh;

  @override
  Widget build(BuildContext context) {
    return Card(
      key: ConversionKeys.streamWarningBanner,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(12),
        child: Wrap(
          spacing: 12,
          runSpacing: 8,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            Icon(Icons.sync_problem_outlined, color: theme.colorScheme.error),
            Text(l10n.streamWarningBody, style: theme.textTheme.bodyMedium),
            TextButton.icon(
              onPressed: isRefreshing ? null : onRefresh,
              icon: const Icon(Icons.refresh_outlined),
              label: Text(l10n.refresh),
            ),
          ],
        ),
      ),
    );
  }
}

class _BatchFeedbackCard extends StatelessWidget {
  const _BatchFeedbackCard({
    required this.l10n,
    required this.theme,
    required this.errors,
    required this.onDismiss,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final List<BatchItemError> errors;
  final VoidCallback onDismiss;

  @override
  Widget build(BuildContext context) {
    return Card(
      key: ConversionKeys.homeBatchFeedbackCard,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.error_outline, color: theme.colorScheme.error),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    l10n.batchPartialTitle,
                    style: theme.textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
                IconButton(
                  onPressed: onDismiss,
                  icon: const Icon(Icons.close, size: 18),
                  tooltip: l10n.dismiss,
                ),
              ],
            ),
            const SizedBox(height: 6),
            for (final err in errors)
              Padding(
                padding: const EdgeInsetsDirectional.only(top: 4),
                child: Text(
                  '${l10n.sampleLabel(err.sourceRef)}: ${l10n.errorMessageForCode(err.errorCode)}',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _SampleSelectionCard extends StatelessWidget {
  const _SampleSelectionCard({
    required this.l10n,
    required this.theme,
    required this.availableSources,
    required this.selectedSources,
    required this.onToggle,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final List<String> availableSources;
  final List<String> selectedSources;
  final ValueChanged<String> onToggle;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              l10n.selectSamplesTitle,
              style: theme.textTheme.titleMedium?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 8),
            for (final sourceRef in availableSources)
              Row(
                children: [
                  Expanded(
                    child: CheckboxListTile(
                      key: ConversionKeys.sampleOption(sourceRef),
                      contentPadding: EdgeInsetsDirectional.zero,
                      controlAffinity: ListTileControlAffinity.leading,
                      value: selectedSources.contains(sourceRef),
                      onChanged: (_) => onToggle(sourceRef),
                      title: Text(
                        l10n.sampleLabel(sourceRef),
                        style: theme.textTheme.bodyLarge?.copyWith(
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                      subtitle: Text(
                        l10n.sampleDescription(sourceRef),
                        style: theme.textTheme.bodySmall?.copyWith(
                          color: theme.colorScheme.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ),
                  if (sourceRef == SyntheticRefs.tone ||
                      sourceRef == SyntheticRefs.slow)
                    IconButton(
                      key: ValueKey<String>('preview_$sourceRef'),
                      tooltip: l10n.isArabic ? 'معاينة' : 'Preview',
                      icon: const Icon(Icons.play_circle_outline),
                      onPressed: () => PlaybackScreen.openPreview(
                        context,
                        sourceRef: sourceRef,
                        title: l10n.sampleLabel(sourceRef),
                      ),
                    ),
                ],
              ),
          ],
        ),
      ),
    );
  }
}

class _FormatSelectionCard extends StatelessWidget {
  const _FormatSelectionCard({
    required this.l10n,
    required this.theme,
    required this.availableFormats,
    required this.selectedFormat,
    required this.onSelect,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final List<String> availableFormats;
  final String selectedFormat;
  final ValueChanged<String> onSelect;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              l10n.selectFormatTitle,
              style: theme.textTheme.titleMedium?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                for (final format in availableFormats)
                  ChoiceChip(
                    key: ConversionKeys.formatOption(format),
                    label: Text(l10n.formatLabel(format)),
                    selected: selectedFormat == format,
                    selectedColor: theme.colorScheme.primaryContainer,
                    side: BorderSide(
                      color: selectedFormat == format
                          ? theme.colorScheme.primary
                          : theme.colorScheme.outlineVariant,
                    ),
                    onSelected: (_) => onSelect(format),
                  ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              l10n.fixedPresetNote,
              style: theme.textTheme.bodySmall?.copyWith(
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _LiveSummaryCard extends StatelessWidget {
  const _LiveSummaryCard({
    required this.l10n,
    required this.theme,
    required this.activeCount,
    required this.onViewQueue,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final int activeCount;
  final VoidCallback onViewQueue;

  @override
  Widget build(BuildContext context) {
    return Card(
      key: ConversionKeys.homeLiveSummaryCard,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Wrap(
          spacing: 12,
          runSpacing: 8,
          alignment: WrapAlignment.spaceBetween,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  l10n.liveSummaryTitle,
                  style: theme.textTheme.titleSmall?.copyWith(
                    fontWeight: FontWeight.w700,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  l10n.liveSummaryCount(activeCount),
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ],
            ),
            OutlinedButton.icon(
              onPressed: onViewQueue,
              icon: const Icon(Icons.layers_outlined),
              label: Text(l10n.viewQueue),
            ),
          ],
        ),
      ),
    );
  }
}

class _InlineActiveAttemptRow extends StatelessWidget {
  const _InlineActiveAttemptRow({
    super.key,
    required this.attempt,
    required this.sourceLabel,
    required this.isCancelling,
    required this.onCancel,
  });

  final AttemptSnapshot attempt;
  final String sourceLabel;
  final bool isCancelling;
  final Future<void> Function() onCancel;

  @override
  Widget build(BuildContext context) {
    final l10n = ConversionL10n.of(context);
    final cancel = !isCancelling && attempt.state != AttemptState.cancelling
        ? onCancel
        : null;
    final progress = normalizeProgress(attempt.progress, state: attempt.state);
    return ConversionSwipeAction(
      key: ValueKey('swipe_home_${attempt.attemptId}'),
      label: l10n.cancelAction,
      icon: Icons.close,
      onAction: cancel,
      child: Card(
        child: ListTile(
          title: Text('$sourceLabel · ${l10n.formatLabel(attempt.format)}'),
          subtitle: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                isCancelling
                    ? l10n.cancellingLabel
                    : l10n.stateLabel(attempt.state),
              ),
              if (attempt.state == AttemptState.running)
                LinearProgressIndicator(value: progress),
            ],
          ),
          trailing: IconButton(
            tooltip: l10n.cancelAction,
            icon: const Icon(Icons.close),
            onPressed: cancel,
          ),
        ),
      ),
    );
  }
}

class _LastResultCard extends StatelessWidget {
  const _LastResultCard({
    required this.l10n,
    required this.theme,
    required this.attempt,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final AttemptSnapshot attempt;

  @override
  Widget build(BuildContext context) {
    final result = attempt.result;
    final details = result == null
        ? l10n.formatLabel(attempt.format)
        : '${l10n.formatLabel(result.format)} · '
              '${l10n.formatDurationMs(result.durationMs)} · '
              '${l10n.formatSizeBytes(result.sizeBytes)}';

    return Card(
      key: ConversionKeys.homeLastResultCard,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Row(
          children: [
            Icon(Icons.check_circle_outline, color: theme.colorScheme.primary),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    l10n.lastResultTitle,
                    style: theme.textTheme.labelMedium?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    l10n.sampleLabel(attempt.sourceRef),
                    style: theme.textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    details,
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
