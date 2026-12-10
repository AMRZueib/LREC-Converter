import 'package:flutter/material.dart';
import 'package:lrecconverter/features/conversion/theme/conversion_theme.dart';

/// Branded Material 3 header anchoring the LREC Converter homepage.
///
/// Displays the app icon alongside [title], followed by [subtitle] and an
/// optional caller-supplied [action] (such as the existing file-selection CTA).
class BrandedHomeHeader extends StatelessWidget {
  const BrandedHomeHeader({
    super.key,
    required this.title,
    required this.subtitle,
    this.action,
  });

  /// Primary heading shown beside the LREC app icon.
  final String title;

  /// Concise description displayed beneath the logo and title row.
  final String subtitle;

  /// Optional primary CTA widget (e.g. the existing select-file button).
  final Widget? action;

  static const String _logoAssetPath = 'assets/branding/lrec_logo.png';
  static const Color _brandIndigo = Color(0xFF3949AB);
  static const Color _brandCyan = Color(0xFF00A8E8);

  @override
  Widget build(BuildContext context) {
    final ThemeData theme = Theme.of(context);
    final bool isDark = theme.brightness == Brightness.dark;
    final TextTheme textTheme = theme.textTheme;

    final Color baseSurface = isDark
        ? ConversionTheme.darkScaffold
        : ConversionTheme.lightScaffold;
    final Color panelStart = Color.alphaBlend(
      _brandIndigo.withAlpha(isDark ? 48 : 20),
      baseSurface,
    );
    final Color panelEnd = Color.alphaBlend(
      _brandCyan.withAlpha(isDark ? 36 : 20),
      baseSurface,
    );
    final Color borderColor = Color.lerp(
      _brandIndigo.withAlpha(isDark ? 80 : 46),
      _brandCyan.withAlpha(isDark ? 80 : 46),
      0.45,
    )!;

    final Color titleColor = theme.colorScheme.onSurface;
    final Color subtitleColor = theme.colorScheme.onSurfaceVariant;

    final TextStyle titleStyle =
        (textTheme.titleLarge ??
                const TextStyle(fontSize: 22, fontWeight: FontWeight.w700))
            .copyWith(
              color: titleColor,
              fontWeight: FontWeight.w700,
              height: 1.25,
              letterSpacing: 0,
            );

    final TextStyle subtitleStyle =
        (textTheme.bodyMedium ??
                const TextStyle(fontSize: 14, fontWeight: FontWeight.w400))
            .copyWith(color: subtitleColor, height: 1.45, letterSpacing: 0);

    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: AlignmentDirectional.topStart,
          end: AlignmentDirectional.bottomEnd,
          colors: <Color>[panelStart, panelEnd],
        ),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: borderColor),
        boxShadow: isDark
            ? null
            : <BoxShadow>[
                BoxShadow(
                  color: _brandIndigo.withAlpha(18),
                  blurRadius: 16,
                  offset: const Offset(0, 6),
                ),
              ],
      ),
      child: Padding(
        padding: const EdgeInsetsDirectional.all(18),
        child: LayoutBuilder(
          builder: (BuildContext context, BoxConstraints constraints) {
            final bool stackIdentity = constraints.maxWidth < 220;
            final Widget logo = _BrandLogo(isDark: isDark);
            final Widget titleText = Semantics(
              header: true,
              child: Text(title, style: titleStyle, textAlign: TextAlign.start),
            );

            return Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: <Widget>[
                if (stackIdentity) ...<Widget>[
                  Align(
                    alignment: AlignmentDirectional.centerStart,
                    child: logo,
                  ),
                  const SizedBox(height: 14),
                  titleText,
                ] else
                  Row(
                    children: <Widget>[
                      logo,
                      const SizedBox(width: 16),
                      Expanded(child: titleText),
                    ],
                  ),
                if (subtitle.isNotEmpty) ...<Widget>[
                  const SizedBox(height: 14),
                  Text(
                    subtitle,
                    style: subtitleStyle,
                    textAlign: TextAlign.start,
                  ),
                ],
                if (action != null) ...<Widget>[
                  const SizedBox(height: 18),
                  action!,
                ],
              ],
            );
          },
        ),
      ),
    );
  }
}

class _BrandLogo extends StatelessWidget {
  const _BrandLogo({required this.isDark});

  final bool isDark;

  @override
  Widget build(BuildContext context) {
    final Color frameBorder = isDark
        ? BrandedHomeHeader._brandCyan.withAlpha(88)
        : BrandedHomeHeader._brandIndigo.withAlpha(46);

    return DecoratedBox(
      decoration: BoxDecoration(
        color: isDark ? const Color(0xFFF1F5F9) : Colors.white,
        borderRadius: BorderRadius.circular(15),
        border: Border.all(color: frameBorder, width: 1.5),
        boxShadow: <BoxShadow>[
          BoxShadow(
            color: BrandedHomeHeader._brandIndigo.withAlpha(isDark ? 36 : 22),
            blurRadius: 10,
            offset: const Offset(0, 3),
          ),
        ],
      ),
      child: Padding(
        padding: const EdgeInsets.all(2),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(12),
          child: Image.asset(
            BrandedHomeHeader._logoAssetPath,
            width: 52,
            height: 52,
            fit: BoxFit.cover,
            excludeFromSemantics: true,
          ),
        ),
      ),
    );
  }
}
