import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/features/conversion/application/conversion_controller.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_swipe_action.dart';
import 'package:lrecconverter/features/exporting/output_export_channel.dart';
import 'package:lrecconverter/features/exporting/save_outputs_dialog.dart';
import 'package:lrecconverter/features/importing/lrec_import_controller.dart';
import 'package:lrecconverter/features/playback/playback_screen.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// History screen displaying terminal session results with format and status filters.
class HistoryScreen extends ConsumerWidget {
  const HistoryScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = ConversionL10n.of(context);
    final theme = Theme.of(context);
    final state = ref.watch(conversionControllerProvider);
    final filter = ref.watch(historyFilterProvider);
    final filterNotifier = ref.read(historyFilterProvider.notifier);
    final controller = ref.read(conversionControllerProvider.notifier);
    final importedItems = ref.watch(lrecImportControllerProvider).importedItems;

    final filteredItems = state.terminalAttempts
        .where((attempt) {
          final matchesFormat = switch (filter.format) {
            HistoryFormatFilter.all => true,
            HistoryFormatFilter.mp4 => attempt.format.toLowerCase() == 'mp4',
            HistoryFormatFilter.mp3 => attempt.format.toLowerCase() == 'mp3',
          };
          final matchesStatus = switch (filter.status) {
            HistoryStatusFilter.all => true,
            HistoryStatusFilter.succeeded =>
              attempt.state == AttemptState.succeeded,
            HistoryStatusFilter.failed => attempt.state == AttemptState.failed,
            HistoryStatusFilter.cancelled =>
              attempt.state == AttemptState.cancelled,
          };
          return matchesFormat && matchesStatus;
        })
        .toList(growable: false);
    final groups = groupConversionAttempts(filteredItems);

    return RefreshIndicator(
      onRefresh: controller.refresh,
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsetsDirectional.fromSTEB(16, 12, 16, 24),
        children: [
          _HistoryFiltersBar(
            l10n: l10n,
            filter: filter,
            onFormatChanged: filterNotifier.setFormat,
            onStatusChanged: filterNotifier.setStatus,
          ),
          const SizedBox(height: 12),
          if (filteredItems.isEmpty)
            _HistoryEmptyState(l10n: l10n, theme: theme)
          else
            for (final group in groups)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: _HistoryItemCard(
                  key: ValueKey(group.first.attemptId),
                  l10n: l10n,
                  theme: theme,
                  attempt: group.first,
                  related: state.orderedAttempts
                      .where((item) => shareConversionGroup(group.first, item))
                      .toList(),
                  sourceName: importedItems
                      .where((item) => item.sourceRef == group.first.sourceRef)
                      .firstOrNull
                      ?.displayName,
                  onRemove:
                      state.capabilities?.features['restartPersistence'] == true
                      ? (deleteOutput) async {
                          for (final item in group) {
                            await controller.removeHistoryRecord(
                              item.attemptId,
                              deleteOutput: deleteOutput && item.result != null,
                            );
                          }
                        }
                      : null,
                ),
              ),
        ],
      ),
    );
  }
}

class _HistoryFiltersBar extends StatelessWidget {
  const _HistoryFiltersBar({
    required this.l10n,
    required this.filter,
    required this.onFormatChanged,
    required this.onStatusChanged,
  });

  final ConversionL10n l10n;
  final HistoryFilterState filter;
  final ValueChanged<HistoryFormatFilter> onFormatChanged;
  final ValueChanged<HistoryStatusFilter> onStatusChanged;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: [
            ChoiceChip(
              key: ConversionKeys.historyFormatFilter('all'),
              label: Text(l10n.filterAll),
              selected: filter.format == HistoryFormatFilter.all,
              onSelected: (_) => onFormatChanged(HistoryFormatFilter.all),
            ),
            ChoiceChip(
              key: ConversionKeys.historyFormatFilter('mp4'),
              label: Text(l10n.formatLabel('mp4')),
              selected: filter.format == HistoryFormatFilter.mp4,
              onSelected: (_) => onFormatChanged(HistoryFormatFilter.mp4),
            ),
            ChoiceChip(
              key: ConversionKeys.historyFormatFilter('mp3'),
              label: Text(l10n.formatLabel('mp3')),
              selected: filter.format == HistoryFormatFilter.mp3,
              onSelected: (_) => onFormatChanged(HistoryFormatFilter.mp3),
            ),
          ],
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: [
            ChoiceChip(
              key: ConversionKeys.historyStatusFilter('all'),
              label: Text(l10n.filterAll),
              selected: filter.status == HistoryStatusFilter.all,
              onSelected: (_) => onStatusChanged(HistoryStatusFilter.all),
            ),
            ChoiceChip(
              key: ConversionKeys.historyStatusFilter('succeeded'),
              label: Text(l10n.filterSucceeded),
              selected: filter.status == HistoryStatusFilter.succeeded,
              onSelected: (_) => onStatusChanged(HistoryStatusFilter.succeeded),
            ),
            ChoiceChip(
              key: ConversionKeys.historyStatusFilter('failed'),
              label: Text(l10n.filterFailed),
              selected: filter.status == HistoryStatusFilter.failed,
              onSelected: (_) => onStatusChanged(HistoryStatusFilter.failed),
            ),
            ChoiceChip(
              key: ConversionKeys.historyStatusFilter('cancelled'),
              label: Text(l10n.filterCancelled),
              selected: filter.status == HistoryStatusFilter.cancelled,
              onSelected: (_) => onStatusChanged(HistoryStatusFilter.cancelled),
            ),
          ],
        ),
      ],
    );
  }
}

class _HistoryEmptyState extends StatelessWidget {
  const _HistoryEmptyState({required this.l10n, required this.theme});

  final ConversionL10n l10n;
  final ThemeData theme;

  @override
  Widget build(BuildContext context) {
    return Card(
      key: ConversionKeys.historyEmptyState,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(24),
        child: Column(
          children: [
            Icon(
              Icons.history_outlined,
              size: 40,
              color: theme.colorScheme.onSurfaceVariant,
            ),
            const SizedBox(height: 12),
            Text(
              l10n.historyEmptyTitle,
              textAlign: TextAlign.center,
              style: theme.textTheme.titleMedium?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 6),
            Text(
              l10n.historyEmptyBody,
              textAlign: TextAlign.center,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _HistoryItemCard extends StatelessWidget {
  const _HistoryItemCard({
    super.key,
    required this.l10n,
    required this.theme,
    required this.attempt,
    required this.related,
    required this.sourceName,
    this.onRemove,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final AttemptSnapshot attempt;
  final List<AttemptSnapshot> related;
  final String? sourceName;
  final Future<void> Function(bool deleteOutput)? onRemove;

  Future<void> _export(
    BuildContext context,
    Future<ExportOutcome> operation,
  ) async {
    final outcome = await operation;
    if (!context.mounted ||
        outcome.status == ExportOutcomeStatus.cancelled ||
        (outcome.isSuccess && outcome.bytesCopied == null)) {
      return;
    }
    final message = switch (outcome.status) {
      ExportOutcomeStatus.completed =>
        l10n.isArabic
            ? 'حُفظت نسخة من الناتج.'
            : 'A copy of the output was saved.',
      ExportOutcomeStatus.incompleteCleanupFailed =>
        l10n.isArabic
            ? 'قد تبقى نسخة ناقصة في الوجهة.'
            : 'An incomplete copy may remain in the destination.',
      ExportOutcomeStatus.inProgress =>
        l10n.isArabic
            ? 'انتظر انتهاء عملية التصدير الحالية.'
            : 'Wait for the current export to finish.',
      _ =>
        l10n.isArabic
            ? 'تعذّر تصدير الملف. تحقّق من الوجهة وحاول مرة أخرى.'
            : 'Could not export the file. Check the destination and try again.',
    };
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _confirmRemoval(
    BuildContext context, {
    required bool deleteOutput,
  }) async {
    final label = deleteOutput
        ? (l10n.isArabic
              ? 'حذف الناتج وإزالة السجل'
              : 'Delete output and remove history')
        : (l10n.isArabic ? 'إزالة من السجل' : 'Remove from history');
    final confirm = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(label),
        content: Text(
          deleteOutput
              ? (l10n.isArabic
                    ? 'سيُحذف الملف الناتج من الجهاز.'
                    : 'The converted file will be deleted from this device.')
              : (l10n.isArabic
                    ? 'سيبقى الملف الناتج على الجهاز إن وجد.'
                    : 'Any converted file will remain on this device.'),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(l10n.cancelAction),
          ),
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(label),
          ),
        ],
      ),
    );
    if (confirm != true || !context.mounted) return;
    await _remove(context, deleteOutput: deleteOutput);
  }

  Future<void> _remove(
    BuildContext context, {
    required bool deleteOutput,
  }) async {
    try {
      await onRemove!(deleteOutput);
    } catch (e) {
      if (context.mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              l10n.errorMessageForCode(
                e is BridgeRequestException ? e.code : 'STORAGE_UNAVAILABLE',
              ),
            ),
          ),
        );
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final isSucceeded = attempt.state == AttemptState.succeeded;
    final isFailed = attempt.state == AttemptState.failed;
    final result = attempt.result;
    final canExport =
        isSucceeded && result != null && attempt.sourceRef.startsWith('src_');
    final canSave =
        attempt.sourceRef.startsWith('src_') &&
        related.every((item) => item.state.isTerminal) &&
        related.any(
          (item) => item.result != null && item.state == AttemptState.succeeded,
        );

    final IconData icon;
    final Color iconColor;
    if (isSucceeded) {
      icon = Icons.check_circle_outline;
      iconColor = theme.colorScheme.primary;
    } else if (isFailed) {
      icon = Icons.error_outline;
      iconColor = theme.colorScheme.error;
    } else {
      icon = Icons.cancel_outlined;
      iconColor = theme.colorScheme.onSurfaceVariant;
    }

    return ConversionSwipeAction(
      key: ValueKey('swipe_history_${attempt.attemptId}'),
      label: l10n.isArabic ? 'إزالة من السجل' : 'Remove from history',
      icon: Icons.remove_circle_outline,
      onAction: onRemove == null
          ? null
          : () => _remove(context, deleteOutput: false),
      child: Card(
        key: ConversionKeys.historyItem(attempt.attemptId),
        child: Padding(
          padding: const EdgeInsetsDirectional.all(16),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Icon(icon, color: iconColor),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      sourceName ?? l10n.sampleLabel(attempt.sourceRef),
                      style: theme.textTheme.titleSmall?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: 4),
                    Wrap(
                      spacing: 8,
                      runSpacing: 4,
                      crossAxisAlignment: WrapCrossAlignment.center,
                      children: [
                        Text(
                          l10n.stateLabel(attempt.state),
                          style: theme.textTheme.labelMedium?.copyWith(
                            color: iconColor,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        Text(
                          '·',
                          style: theme.textTheme.labelMedium?.copyWith(
                            color: theme.colorScheme.onSurfaceVariant,
                          ),
                        ),
                        Text(
                          l10n.formatLabel(result?.format ?? attempt.format),
                          style: theme.textTheme.labelMedium?.copyWith(
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        if (isSucceeded && result != null) ...[
                          Text(
                            '·',
                            style: theme.textTheme.labelMedium?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                          Text(
                            l10n.formatDurationMs(result.durationMs),
                            style: theme.textTheme.bodySmall?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                          Text(
                            '·',
                            style: theme.textTheme.labelMedium?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                          Text(
                            l10n.formatSizeBytes(result.sizeBytes),
                            style: theme.textTheme.bodySmall?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ],
                    ),
                    if (isFailed) ...[
                      const SizedBox(height: 6),
                      Text(
                        l10n.errorMessageForCode(attempt.error?.code),
                        style: theme.textTheme.bodySmall?.copyWith(
                          color: theme.colorScheme.error,
                        ),
                      ),
                    ],
                    for (final sibling in related.where(
                      (item) => item.attemptId != attempt.attemptId,
                    ))
                      if (sibling.result case final siblingResult?)
                        TextButton.icon(
                          onPressed: () => PlaybackScreen.openOutput(
                            context,
                            outputRef: siblingResult.outputRef,
                            title: l10n.formatLabel(siblingResult.format),
                          ),
                          icon: const Icon(Icons.play_arrow),
                          label: Text(
                            '${l10n.isArabic ? "تشغيل" : "Play"} ${l10n.formatLabel(sibling.format)}',
                          ),
                        )
                      else
                        Text(
                          '${l10n.formatLabel(sibling.format)} · ${l10n.stateLabel(sibling.state)}',
                        ),
                    if (isSucceeded && result != null)
                      TextButton.icon(
                        key: ValueKey<String>('play_${attempt.attemptId}'),
                        onPressed: () => PlaybackScreen.openOutput(
                          context,
                          outputRef: result.outputRef,
                          title:
                              '${l10n.sampleLabel(attempt.sourceRef)} (${l10n.formatLabel(result.format)})',
                        ),
                        icon: const Icon(Icons.play_arrow),
                        label: Text(
                          related.length > 1
                              ? '${l10n.isArabic ? "تشغيل" : "Play"} ${l10n.formatLabel(attempt.format)}'
                              : (l10n.isArabic ? 'تشغيل' : 'Play'),
                        ),
                      ),
                    if (canSave)
                      TextButton(
                        onPressed: () => showSaveOutputs(
                          context,
                          attempts: related,
                          suggestedName: sourceName,
                        ),
                        child: Text(
                          l10n.isArabic ? 'حفظ النتائج' : 'Save results',
                        ),
                      ),
                    if (canExport)
                      Wrap(
                        children: [
                          TextButton(
                            onPressed: () => _export(
                              context,
                              OutputExportChannel().shareOutput(
                                outputRef: result.outputRef,
                              ),
                            ),
                            child: Text(l10n.isArabic ? 'مشاركة' : 'Share'),
                          ),
                          TextButton(
                            onPressed: () => _export(
                              context,
                              OutputExportChannel().openOutput(
                                outputRef: result.outputRef,
                              ),
                            ),
                            child: Text(
                              l10n.isArabic
                                  ? 'فتح في تطبيق آخر'
                                  : 'Open in another app',
                            ),
                          ),
                        ],
                      ),
                  ],
                ),
              ),
              if (onRemove != null)
                PopupMenuButton<bool>(
                  onSelected: (deleteOutput) =>
                      _confirmRemoval(context, deleteOutput: deleteOutput),
                  itemBuilder: (_) => [
                    PopupMenuItem(
                      value: false,
                      child: Text(
                        l10n.isArabic
                            ? 'إزالة من السجل'
                            : 'Remove from history',
                      ),
                    ),
                    if (result != null && attempt.sourceRef.startsWith('src_'))
                      PopupMenuItem(
                        value: true,
                        child: Text(
                          l10n.isArabic
                              ? 'حذف الناتج وإزالة السجل'
                              : 'Delete output and remove history',
                        ),
                      ),
                  ],
                ),
            ],
          ),
        ),
      ),
    );
  }
}
