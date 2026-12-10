import 'package:flutter/material.dart';

/// First-run welcome screen explaining local LREC conversion and offering
/// explicit completion or skip actions without requesting network or permissions.
class WelcomeScreen extends StatefulWidget {
  const WelcomeScreen({
    super.key,
    required this.onFinish,
  });

  /// Persists onboarding completion. Called with `skipped: false` for
  /// "Get started" and `skipped: true` for "Skip".
  final Future<bool> Function({required bool skipped}) onFinish;

  @override
  State<WelcomeScreen> createState() => _WelcomeScreenState();
}

class _WelcomeScreenState extends State<WelcomeScreen>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller;
  late final CurvedAnimation _curvedAnimation;
  late final Animation<double> _fadeAnimation;
  late final Animation<double> _scaleAnimation;

  bool _hasStartedAnimation = false;
  bool _submitting = false;
  bool? _pendingSkipped;

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 650),
    );
    _curvedAnimation = CurvedAnimation(
      parent: _controller,
      curve: Curves.easeOutCubic,
    );
    _fadeAnimation = _curvedAnimation;
    _scaleAnimation = Tween<double>(begin: 0.94, end: 1.0).animate(
      _curvedAnimation,
    );
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final disableAnimations =
        MediaQuery.maybeOf(context)?.disableAnimations ?? false;
    if (disableAnimations) {
      _controller.value = 1.0;
      _hasStartedAnimation = true;
    } else if (!_hasStartedAnimation) {
      _hasStartedAnimation = true;
      _controller.forward();
    }
  }

  @override
  void dispose() {
    _curvedAnimation.dispose();
    _controller.dispose();
    super.dispose();
  }

  Future<void> _handleFinish({required bool skipped}) async {
    if (_submitting) return;
    setState(() {
      _submitting = true;
      _pendingSkipped = skipped;
    });

    var succeeded = false;
    try {
      succeeded = await widget.onFinish(skipped: skipped);
    } catch (_) {
      succeeded = false;
    }

    if (!mounted) return;

    setState(() {
      _submitting = false;
      _pendingSkipped = null;
    });

    if (!succeeded) {
      final strings = _WelcomeStrings.resolve(context);
      ScaffoldMessenger.maybeOf(context)
        ?..hideCurrentSnackBar()
        ..showSnackBar(
          SnackBar(
            content: Text(strings.saveError),
            behavior: SnackBarBehavior.floating,
          ),
        );
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final textTheme = theme.textTheme;
    final isDark = theme.brightness == Brightness.dark;
    final strings = _WelcomeStrings.resolve(context);

    final indigoAccent = scheme.primary;
    final cyanAccent =
        isDark ? const Color(0xFF4DD0E1) : const Color(0xFF007682);
    final blendedAccent = Color.lerp(indigoAccent, cyanAccent, 0.5)!;

    final cardSurface = Color.alphaBlend(
      cyanAccent.withAlpha(isDark ? 18 : 10),
      Color.alphaBlend(
        indigoAccent.withAlpha(isDark ? 22 : 12),
        scheme.surface,
      ),
    );

    return Scaffold(
      backgroundColor: scheme.surface,
      body: Stack(
        children: [
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            height: 220,
            child: IgnorePointer(
              child: ExcludeSemantics(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        Color.lerp(indigoAccent, cyanAccent, 0.35)!
                            .withAlpha(isDark ? 42 : 28),
                        cyanAccent.withAlpha(isDark ? 18 : 12),
                        scheme.surface.withAlpha(0),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
          SafeArea(
            child: LayoutBuilder(
              builder: (context, constraints) {
                final isCompactWidth = constraints.maxWidth < 360;
                final isCompactHeight = constraints.maxHeight < 600;
                final horizontalPadding = isCompactWidth ? 16.0 : 24.0;
                final verticalPadding = isCompactHeight ? 16.0 : 24.0;
                final logoSize = isCompactWidth ? 72.0 : 88.0;
                final minBodyHeight =
                    (constraints.maxHeight - verticalPadding * 2)
                        .clamp(0.0, double.infinity);

                return SingleChildScrollView(
                  padding: EdgeInsets.symmetric(
                    horizontal: horizontalPadding,
                    vertical: verticalPadding,
                  ),
                  child: ConstrainedBox(
                    constraints: BoxConstraints(minHeight: minBodyHeight),
                    child: Center(
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 440),
                        child: FadeTransition(
                          opacity: _fadeAnimation,
                          child: ScaleTransition(
                            scale: _scaleAnimation,
                            child: Column(
                              mainAxisAlignment: MainAxisAlignment.spaceBetween,
                              crossAxisAlignment: CrossAxisAlignment.stretch,
                              children: [
                                Column(
                                  crossAxisAlignment:
                                      CrossAxisAlignment.stretch,
                                  children: [
                                    SizedBox(
                                      height: isCompactHeight ? 4 : 12,
                                    ),
                                    Center(
                                      child: Container(
                                        padding: EdgeInsets.all(
                                          isCompactWidth ? 12 : 14,
                                        ),
                                        decoration: BoxDecoration(
                                          color: Color.alphaBlend(
                                            indigoAccent.withAlpha(
                                              isDark ? 30 : 14,
                                            ),
                                            scheme.surface,
                                          ),
                                          borderRadius:
                                              BorderRadius.circular(24),
                                          border: Border.all(
                                            color: blendedAccent.withAlpha(
                                              isDark ? 110 : 72,
                                            ),
                                          ),
                                          boxShadow: [
                                            BoxShadow(
                                              color: indigoAccent.withAlpha(
                                                isDark ? 44 : 24,
                                              ),
                                              blurRadius: 20,
                                              offset: const Offset(0, 8),
                                            ),
                                          ],
                                        ),
                                        child: Image.asset(
                                          'assets/branding/lrec_logo.png',
                                          width: logoSize,
                                          height: logoSize,
                                          fit: BoxFit.contain,
                                          filterQuality: FilterQuality.medium,
                                          excludeFromSemantics: true,
                                          errorBuilder:
                                              (context, error, stackTrace) =>
                                                  Icon(
                                            Icons.video_file_rounded,
                                            size: logoSize * 0.68,
                                            color: indigoAccent,
                                          ),
                                        ),
                                      ),
                                    ),
                                    SizedBox(
                                      height: isCompactHeight ? 16 : 22,
                                    ),
                                    Text(
                                      strings.appName,
                                      textAlign: TextAlign.center,
                                      style: (isCompactWidth
                                              ? textTheme.headlineSmall
                                              : textTheme.headlineMedium)
                                          ?.copyWith(
                                        fontWeight: FontWeight.w700,
                                        color: scheme.onSurface,
                                        letterSpacing:
                                            strings.isArabic ? 0 : -0.3,
                                      ),
                                    ),
                                    SizedBox(
                                      height: isCompactHeight ? 8 : 10,
                                    ),
                                    Text(
                                      strings.explanation,
                                      textAlign: TextAlign.center,
                                      style: textTheme.bodyMedium?.copyWith(
                                        color: scheme.onSurfaceVariant,
                                        height: 1.45,
                                      ),
                                    ),
                                    SizedBox(
                                      height: isCompactHeight ? 16 : 24,
                                    ),
                                    Container(
                                      padding: EdgeInsets.symmetric(
                                        horizontal: isCompactWidth ? 12 : 16,
                                        vertical: isCompactHeight ? 12 : 16,
                                      ),
                                      decoration: BoxDecoration(
                                        color: cardSurface,
                                        borderRadius: BorderRadius.circular(20),
                                        border: Border.all(
                                          color: scheme.outlineVariant
                                              .withAlpha(isDark ? 110 : 160),
                                        ),
                                      ),
                                      child: Column(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.stretch,
                                        children: [
                                          _FeatureRow(
                                            icon: Icons.movie_outlined,
                                            accentColor: indigoAccent,
                                            text: strings.featureFormats,
                                            isDark: isDark,
                                          ),
                                          SizedBox(
                                            height: isCompactHeight ? 10 : 12,
                                          ),
                                          _FeatureRow(
                                            icon: Icons.folder_copy_outlined,
                                            accentColor: cyanAccent,
                                            text: strings.featureOriginals,
                                            isDark: isDark,
                                          ),
                                          SizedBox(
                                            height: isCompactHeight ? 10 : 12,
                                          ),
                                          _FeatureRow(
                                            icon: Icons.phonelink_lock_outlined,
                                            accentColor: blendedAccent,
                                            text: strings.featureOffline,
                                            isDark: isDark,
                                          ),
                                        ],
                                      ),
                                    ),
                                  ],
                                ),
                                SizedBox(height: isCompactHeight ? 20 : 28),
                                Column(
                                  crossAxisAlignment:
                                      CrossAxisAlignment.stretch,
                                  children: [
                                    FilledButton(
                                      onPressed: _submitting
                                          ? null
                                          : () => _handleFinish(skipped: false),
                                      style: FilledButton.styleFrom(
                                        minimumSize: const Size.fromHeight(48),
                                        padding: const EdgeInsets.symmetric(
                                          horizontal: 20,
                                          vertical: 12,
                                        ),
                                        shape: RoundedRectangleBorder(
                                          borderRadius:
                                              BorderRadius.circular(14),
                                        ),
                                      ),
                                      child: _ActionLabel(
                                        label: strings.getStarted,
                                        loading: _submitting &&
                                            _pendingSkipped == false,
                                        indicatorColor: scheme.onPrimary,
                                      ),
                                    ),
                                    const SizedBox(height: 8),
                                    TextButton(
                                      onPressed: _submitting
                                          ? null
                                          : () => _handleFinish(skipped: true),
                                      style: TextButton.styleFrom(
                                        minimumSize: const Size.fromHeight(48),
                                        padding: const EdgeInsets.symmetric(
                                          horizontal: 20,
                                          vertical: 12,
                                        ),
                                        foregroundColor: cyanAccent,
                                        shape: RoundedRectangleBorder(
                                          borderRadius:
                                              BorderRadius.circular(14),
                                        ),
                                      ),
                                      child: _ActionLabel(
                                        label: strings.skip,
                                        loading: _submitting &&
                                            _pendingSkipped == true,
                                        indicatorColor: cyanAccent,
                                      ),
                                    ),
                                  ],
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

class _FeatureRow extends StatelessWidget {
  const _FeatureRow({
    required this.icon,
    required this.accentColor,
    required this.text,
    required this.isDark,
  });

  final IconData icon;
  final Color accentColor;
  final String text;
  final bool isDark;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return MergeSemantics(
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          Container(
            width: 36,
            height: 36,
            decoration: BoxDecoration(
              color: accentColor.withAlpha(isDark ? 44 : 26),
              borderRadius: BorderRadius.circular(10),
            ),
            child: Icon(
              icon,
              size: 20,
              color: accentColor,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Text(
              text,
              style: theme.textTheme.bodyMedium?.copyWith(
                color: theme.colorScheme.onSurface,
                fontWeight: FontWeight.w500,
                height: 1.35,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _ActionLabel extends StatelessWidget {
  const _ActionLabel({
    required this.label,
    required this.loading,
    required this.indicatorColor,
  });

  final String label;
  final bool loading;
  final Color indicatorColor;

  @override
  Widget build(BuildContext context) {
    if (!loading) {
      return Text(
        label,
        textAlign: TextAlign.center,
      );
    }
    return Row(
      mainAxisSize: MainAxisSize.min,
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        SizedBox(
          width: 18,
          height: 18,
          child: CircularProgressIndicator(
            strokeWidth: 2.2,
            color: indicatorColor,
          ),
        ),
        const SizedBox(width: 10),
        Flexible(
          child: Text(
            label,
            textAlign: TextAlign.center,
          ),
        ),
      ],
    );
  }
}

class _WelcomeStrings {
  const _WelcomeStrings({
    required this.isArabic,
    required this.appName,
    required this.explanation,
    required this.featureFormats,
    required this.featureOriginals,
    required this.featureOffline,
    required this.getStarted,
    required this.skip,
    required this.saveError,
  });

  final bool isArabic;
  final String appName;
  final String explanation;
  final String featureFormats;
  final String featureOriginals;
  final String featureOffline;
  final String getStarted;
  final String skip;
  final String saveError;

  static _WelcomeStrings resolve(BuildContext context) {
    final languageCode =
        Localizations.maybeLocaleOf(context)?.languageCode.toLowerCase();
    final isArabic = languageCode == 'ar';
    final ancestorTitle =
        context.findAncestorWidgetOfExactType<Title>()?.title.trim();
    final resolvedTitle = (ancestorTitle != null && ancestorTitle.isNotEmpty)
        ? ancestorTitle
        : (isArabic ? 'محوّل LREC' : 'LREC Converter');

    if (isArabic) {
      return _WelcomeStrings(
        isArabic: true,
        appName: resolvedTitle,
        explanation:
            'اختر تسجيل شاشة مدعومًا بصيغة LREC للبدء.',
        featureFormats: 'فيديو MP4 أو صوت MP3 أو ملفان منفصلان',
        featureOriginals: 'تبقى ملفات LREC الأصلية دون تغيير',
        featureOffline: 'يعمل التحويل دون اتصال بالإنترنت',
        getStarted: 'ابدأ الآن',
        skip: 'تخطي',
        saveError: 'تعذّر حفظ الإعداد. يرجى المحاولة مرة أخرى.',
      );
    }

    return _WelcomeStrings(
      isArabic: false,
      appName: resolvedTitle,
      explanation:
          'Choose a supported LREC screen recording to get started.',
      featureFormats: 'MP4 video, MP3 audio, or two separate files',
      featureOriginals: 'Original LREC recordings stay untouched',
      featureOffline: 'Conversion works offline on your device',
      getStarted: 'Get started',
      skip: 'Skip',
      saveError: 'Could not save preference. Please try again.',
    );
  }
}
