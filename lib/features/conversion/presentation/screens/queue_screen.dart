import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:lrecconverter/features/conversion/application/conversion_controller.dart';
import 'package:lrecconverter/features/conversion/application/conversion_providers.dart';
import 'package:lrecconverter/features/conversion/domain/conversion_models.dart';
import 'package:lrecconverter/features/conversion/l10n/conversion_l10n.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_keys.dart';
import 'package:lrecconverter/features/conversion/presentation/conversion_swipe_action.dart';
import 'package:lrecconverter/native_bridge/native_bridge.dart';

/// Queue screen showing active, waiting, cancelling, and failed
/// session tasks with safe cancellation controls.
class QueueScreen extends ConsumerWidget {
  const QueueScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = ConversionL10n.of(context);
    final theme = Theme.of(context);
    final state = ref.watch(conversionControllerProvider);
    final controller = ref.read(conversionControllerProvider.notifier);

    final items = state.queueAttempts;
    final queueHeld = items.any((item) => item.stage == 'held_on_reopen');

    return RefreshIndicator(
      onRefresh: controller.refresh,
      child: items.isEmpty
          ? ListView(
              physics: const AlwaysScrollableScrollPhysics(),
              padding: const EdgeInsetsDirectional.fromSTEB(16, 48, 16, 24),
              children: [
                _QueueEmptyState(
                  l10n: l10n,
                  theme: theme,
                  onGoHome: () =>
                      ref.read(selectedTabProvider.notifier).selectTab(0),
                ),
              ],
            )
          : ListView.separated(
              physics: const AlwaysScrollableScrollPhysics(),
              padding: const EdgeInsetsDirectional.fromSTEB(16, 12, 16, 24),
              itemCount: items.length,
              separatorBuilder: (_, _) => const SizedBox(height: 12),
              itemBuilder: (context, index) {
                final attempt = items[index];
                final isCancellingCommand = state.cancellingAttemptKeys
                    .contains(attempt.attemptId);
                Future<void> cancel() => controller.cancelConversion(attempt);
                final canSwipeCancel =
                    !isCancellingCommand &&
                    (attempt.state == AttemptState.queued ||
                        attempt.state == AttemptState.running);
                final card = ConversionSwipeAction(
                  key: ValueKey('swipe_queue_${attempt.attemptId}'),
                  label: l10n.cancelAction,
                  icon: Icons.close,
                  onAction: canSwipeCancel ? cancel : null,
                  child: _QueueItemCard(
                    l10n: l10n,
                    theme: theme,
                    attempt: attempt,
                    isCancellingCommand: isCancellingCommand,
                    onCancel: cancel,
                  ),
                );
                if (!queueHeld || index != 0) return card;
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    FilledButton(
                      onPressed: () async {
                        try {
                          await controller.resumeHeldQueue();
                        } catch (_) {
                          if (context.mounted) {
                            ScaffoldMessenger.of(context).showSnackBar(
                              SnackBar(
                                content: Text(
                                  l10n.errorMessageForCode(
                                    'STORAGE_UNAVAILABLE',
                                  ),
                                ),
                              ),
                            );
                          }
                        }
                      },
                      child: Text(
                        l10n.isArabic ? 'متابعة الطابور' : 'Resume queue',
                      ),
                    ),
                    const SizedBox(height: 12),
                    card,
                  ],
                );
              },
            ),
    );
  }
}

class _QueueEmptyState extends StatelessWidget {
  const _QueueEmptyState({
    required this.l10n,
    required this.theme,
    required this.onGoHome,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final VoidCallback onGoHome;

  @override
  Widget build(BuildContext context) {
    return Card(
      key: ConversionKeys.queueEmptyState,
      child: Padding(
        padding: const EdgeInsetsDirectional.all(24),
        child: Column(
          children: [
            Icon(
              Icons.layers_clear_outlined,
              size: 40,
              color: theme.colorScheme.onSurfaceVariant,
            ),
            const SizedBox(height: 12),
            Text(
              l10n.queueEmptyTitle,
              textAlign: TextAlign.center,
              style: theme.textTheme.titleMedium?.copyWith(
                fontWeight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 6),
            Text(
              l10n.queueEmptyBody,
              textAlign: TextAlign.center,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 16),
            FilledButton.icon(
              key: ConversionKeys.queueGoHomeButton,
              onPressed: onGoHome,
              icon: const Icon(Icons.home_outlined),
              label: Text(l10n.goToHome),
            ),
          ],
        ),
      ),
    );
  }
}

class _QueueItemCard extends StatelessWidget {
  const _QueueItemCard({
    required this.l10n,
    required this.theme,
    required this.attempt,
    required this.isCancellingCommand,
    required this.onCancel,
  });

  final ConversionL10n l10n;
  final ThemeData theme;
  final AttemptSnapshot attempt;
  final bool isCancellingCommand;
  final VoidCallback onCancel;

  @override
  Widget build(BuildContext context) {
    final isRunning = attempt.state == AttemptState.running;
    final isQueued = attempt.state == AttemptState.queued;
    final isCancelling =
        attempt.state == AttemptState.cancelling || isCancellingCommand;
    final isFailed = attempt.state == AttemptState.failed;
    final isCancelled = attempt.state == AttemptState.cancelled;

    final normalizedProgress = normalizeProgress(
      attempt.progress,
      state: attempt.state,
    );
    final canCancel = (isRunning || isQueued) && !isCancellingCommand;

    final IconData statusIcon;
    final Color statusColor;
    if (isFailed) {
      statusIcon = Icons.error_outline;
      statusColor = theme.colorScheme.error;
    } else if (isCancelled) {
      statusIcon = Icons.cancel_outlined;
      statusColor = theme.colorScheme.onSurfaceVariant;
    } else if (isCancelling) {
      statusIcon = Icons.hourglass_bottom_outlined;
      statusColor = theme.colorScheme.onSurfaceVariant;
    } else if (isRunning) {
      statusIcon = Icons.autorenew_outlined;
      statusColor = theme.colorScheme.primary;
    } else {
      statusIcon = Icons.schedule_outlined;
      statusColor = theme.colorScheme.onSurfaceVariant;
    }

    return Card(
      key: ConversionKeys.queueItem(attempt.attemptId),
      child: Padding(
        padding: const EdgeInsetsDirectional.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Icon(statusIcon, color: statusColor),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        l10n.sampleLabel(attempt.sourceRef),
                        style: theme.textTheme.titleSmall?.copyWith(
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Wrap(
                        spacing: 8,
                        runSpacing: 4,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          Text(
                            l10n.formatLabel(attempt.format),
                            style: theme.textTheme.labelMedium?.copyWith(
                              color: theme.colorScheme.primary,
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
                            isCancelling
                                ? l10n.cancellingLabel
                                : l10n.stageLabel(attempt.state, attempt.stage),
                            style: theme.textTheme.bodySmall?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                          if (isRunning && normalizedProgress != null) ...[
                            Text(
                              '·',
                              style: theme.textTheme.labelMedium?.copyWith(
                                color: theme.colorScheme.onSurfaceVariant,
                              ),
                            ),
                            Text(
                              l10n.percentLabel(normalizedProgress),
                              style: theme.textTheme.labelMedium?.copyWith(
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ],
                        ],
                      ),
                    ],
                  ),
                ),
              ],
            ),
            if (isRunning || isCancelling) ...[
              const SizedBox(height: 12),
              LinearProgressIndicator(
                key: ConversionKeys.queueProgress(attempt.attemptId),
                value: isCancelling ? null : normalizedProgress,
              ),
            ],
            if (isFailed) ...[
              const SizedBox(height: 10),
              Text(
                l10n.errorMessageForCode(attempt.error?.code),
                style: theme.textTheme.bodySmall?.copyWith(
                  color: theme.colorScheme.error,
                ),
              ),
            ],
            if (isRunning || isQueued || isCancelling) ...[
              const SizedBox(height: 12),
              Align(
                alignment: AlignmentDirectional.centerEnd,
                child: OutlinedButton.icon(
                  key: ConversionKeys.queueCancelButton(attempt.attemptId),
                  onPressed: canCancel ? onCancel : null,
                  icon: const Icon(Icons.close, size: 18),
                  label: Text(
                    isCancelling ? l10n.cancellingLabel : l10n.cancelAction,
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}
