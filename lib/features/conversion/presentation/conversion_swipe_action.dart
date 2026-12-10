import 'package:flutter/material.dart';

class ConversionSwipeAction extends StatelessWidget {
  const ConversionSwipeAction({
    required super.key,
    required this.label,
    required this.icon,
    required this.onAction,
    required this.child,
  });

  final String label;
  final IconData icon;
  final Future<void> Function()? onAction;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final action = onAction;
    final colors = Theme.of(context).colorScheme;
    Widget background(AlignmentDirectional alignment) => Container(
      alignment: alignment,
      padding: const EdgeInsetsDirectional.symmetric(horizontal: 16),
      decoration: BoxDecoration(
        color: colors.errorContainer,
        borderRadius: BorderRadius.circular(12),
      ),
      child: Icon(icon, color: colors.onErrorContainer, semanticLabel: label),
    );

    return Dismissible(
      key: ValueKey(key),
      direction: action == null
          ? DismissDirection.none
          : DismissDirection.horizontal,
      background: background(AlignmentDirectional.centerStart),
      secondaryBackground: background(AlignmentDirectional.centerEnd),
      confirmDismiss: (_) async {
        await action?.call();
        // The controller removes the row after the native action is confirmed.
        return false;
      },
      child: child,
    );
  }
}
