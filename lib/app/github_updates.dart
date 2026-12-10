import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

/// Response record returned by [GithubUpdateTransport].
typedef GithubUpdateResponse = ({int statusCode, String body});

/// Async transport used by [GithubUpdateChecker] to fetch release metadata.
typedef GithubUpdateTransport =
    Future<GithubUpdateResponse> Function(Uri uri, Map<String, String> headers);

/// Outcome of checking GitHub Releases for a newer Android build.
enum GithubUpdateStatus {
  /// A newer stable release with the Android APK asset is available.
  available,

  /// The installed version is up to date, or no stable Android release is published.
  current,

  /// Update status could not be determined (offline, timeout, HTTP/parse error).
  unavailable,
}

/// Result returned by [GithubUpdateChecker.check].
final class GithubUpdateResult {
  /// Creates an update check result.
  const GithubUpdateResult({required this.status, this.latestVersion});

  /// Creates an [GithubUpdateStatus.available] result with [latestVersion].
  const GithubUpdateResult.available(String version)
    : status = GithubUpdateStatus.available,
      latestVersion = version;

  /// Creates a [GithubUpdateStatus.current] result.
  const GithubUpdateResult.current()
    : status = GithubUpdateStatus.current,
      latestVersion = null;

  /// Creates a [GithubUpdateStatus.unavailable] result.
  const GithubUpdateResult.unavailable()
    : status = GithubUpdateStatus.unavailable,
      latestVersion = null;

  /// Status of the update check.
  final GithubUpdateStatus status;

  /// Normalized `major.minor.patch` version when [status] is
  /// [GithubUpdateStatus.available]; otherwise `null`.
  final String? latestVersion;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is GithubUpdateResult &&
          other.status == status &&
          other.latestVersion == latestVersion;

  @override
  int get hashCode => Object.hash(status, latestVersion);

  @override
  String toString() =>
      'GithubUpdateResult(status: $status, latestVersion: $latestVersion)';
}

/// Checks GitHub Releases for newer stable Android releases of LREC-Converter.
final class GithubUpdateChecker {
  /// Creates a [GithubUpdateChecker].
  ///
  /// When [transport] is omitted, requests use [HttpClient] against
  /// [latestReleaseUri] with no redirects, credentials, or query parameters.
  GithubUpdateChecker({
    this._transport,
    this.timeout = defaultTimeout,
    this.maxResponseBytes = defaultMaxResponseBytes,
  }) {
    if (timeout <= Duration.zero) {
      throw ArgumentError.value(timeout, 'timeout', 'Must be positive.');
    }
    if (maxResponseBytes <= 0) {
      throw ArgumentError.value(
        maxResponseBytes,
        'maxResponseBytes',
        'Must be positive.',
      );
    }
  }

  /// Fixed GitHub REST API endpoint for the latest published release.
  static final Uri latestReleaseUri = Uri.https(
    'api.github.com',
    '/repos/AMRZueib/LREC-Converter/releases/latest',
  );

  /// Required uploaded asset filename for Android updates.
  static const String expectedAssetName = 'LREC-Converter-Android.apk';

  /// Request `Accept` header.
  static const String acceptHeader = 'application/vnd.github+json';

  /// Request `User-Agent` header.
  static const String userAgent = 'LREC-Converter';

  /// Default bounded timeout covering connection and response body streaming.
  static const Duration defaultTimeout = Duration(seconds: 10);

  /// Default 1 MiB maximum response body size in bytes.
  static const int defaultMaxResponseBytes = 1024 * 1024;

  static const Map<String, String> _requestHeaders = <String, String>{
    HttpHeaders.acceptHeader: acceptHeader,
    HttpHeaders.userAgentHeader: userAgent,
  };

  final GithubUpdateTransport? _transport;

  /// Bounded timeout for the entire request and response body read.
  final Duration timeout;

  /// Maximum allowed response body size in bytes.
  final int maxResponseBytes;

  /// Checks whether a newer stable Android release is available than
  /// [installedVersion].
  Future<GithubUpdateResult> check(String installedVersion) async {
    final currentVersion = _SemanticVersion.tryParse(installedVersion);
    if (currentVersion == null) {
      return const GithubUpdateResult.unavailable();
    }

    final GithubUpdateResponse response;
    try {
      final transport = _transport ?? _httpClientTransport;
      final call = transport(
        latestReleaseUri,
        Map<String, String>.unmodifiable(_requestHeaders),
      );
      call.ignore();
      response = await call.timeout(timeout);
    } catch (_) {
      return const GithubUpdateResult.unavailable();
    }

    if (response.statusCode == HttpStatus.notFound) {
      return const GithubUpdateResult.current();
    }
    if (response.statusCode != HttpStatus.ok) {
      return const GithubUpdateResult.unavailable();
    }
    if (_exceedsMaxBytes(response.body, maxResponseBytes)) {
      return const GithubUpdateResult.unavailable();
    }

    return _evaluatePayload(response.body, currentVersion);
  }

  GithubUpdateResult _evaluatePayload(
    String body,
    _SemanticVersion currentVersion,
  ) {
    final Object? decoded;
    try {
      decoded = jsonDecode(body);
    } catch (_) {
      return const GithubUpdateResult.unavailable();
    }

    if (decoded is! Map<Object?, Object?>) {
      return const GithubUpdateResult.unavailable();
    }

    final draft = decoded['draft'];
    final prerelease = decoded['prerelease'];
    if (draft is! bool || prerelease is! bool) {
      return const GithubUpdateResult.unavailable();
    }
    if (draft || prerelease) {
      return const GithubUpdateResult.current();
    }

    final tagName = decoded['tag_name'];
    if (tagName is! String) {
      return const GithubUpdateResult.unavailable();
    }

    final latestVersion = _SemanticVersion.tryParse(tagName);
    if (latestVersion == null) {
      return const GithubUpdateResult.unavailable();
    }

    final assets = decoded['assets'];
    if (assets is! List<Object?>) {
      return const GithubUpdateResult.unavailable();
    }
    if (!_hasExpectedApkAsset(assets)) {
      return const GithubUpdateResult.current();
    }

    if (latestVersion > currentVersion) {
      return GithubUpdateResult.available(latestVersion.normalized);
    }
    return const GithubUpdateResult.current();
  }

  static bool _hasExpectedApkAsset(List<Object?> assets) {
    for (final asset in assets) {
      if (asset is! Map<Object?, Object?>) {
        continue;
      }
      if (asset['name'] != expectedAssetName) {
        continue;
      }
      final state = asset['state'];
      if (state == 'uploaded') {
        return true;
      }
    }
    return false;
  }

  static bool _exceedsMaxBytes(String text, int maxBytes) {
    if (text.length > maxBytes) {
      return true;
    }
    // Fast-path: ASCII/BMP characters are at most 3 UTF-8 bytes each, and
    // surrogate pairs are 2 UTF-16 code units for 4 UTF-8 bytes (2x ratio).
    if (text.length * 3 <= maxBytes) {
      return false;
    }
    return utf8.encode(text).length > maxBytes;
  }

  Future<GithubUpdateResponse> _httpClientTransport(
    Uri uri,
    Map<String, String> headers,
  ) async {
    final client = HttpClient()..connectionTimeout = timeout;
    client.userAgent = userAgent;

    final operation = _performHttpRequest(client, uri, headers);
    operation.ignore();
    try {
      return await operation.timeout(timeout);
    } finally {
      client.close(force: true);
    }
  }

  Future<GithubUpdateResponse> _performHttpRequest(
    HttpClient client,
    Uri uri,
    Map<String, String> headers,
  ) async {
    final request = await client.getUrl(uri);
    request.followRedirects = false;
    request.maxRedirects = 0;
    headers.forEach(request.headers.set);

    final response = await request.close();
    if (response.statusCode != HttpStatus.ok) {
      return (statusCode: response.statusCode, body: '');
    }

    if (response.contentLength > maxResponseBytes) {
      throw const FormatException('Response body exceeds maximum allowed size.');
    }

    final bytes = BytesBuilder(copy: false);
    await for (final chunk in response) {
      if (bytes.length + chunk.length > maxResponseBytes) {
        throw const FormatException(
          'Response body exceeds maximum allowed size.',
        );
      }
      bytes.add(chunk);
    }

    final body = utf8.decode(bytes.takeBytes());
    return (statusCode: response.statusCode, body: body);
  }
}

final class _SemanticVersion implements Comparable<_SemanticVersion> {
  const _SemanticVersion(this.major, this.minor, this.patch);

  static final RegExp _pattern = RegExp(
    r'^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$',
  );

  final int major;
  final int minor;
  final int patch;

  String get normalized => '$major.$minor.$patch';

  static _SemanticVersion? tryParse(String raw) {
    final match = _pattern.firstMatch(raw);
    if (match == null) {
      return null;
    }
    final major = int.tryParse(match.group(1)!);
    final minor = int.tryParse(match.group(2)!);
    final patch = int.tryParse(match.group(3)!);
    if (major == null || minor == null || patch == null) {
      return null;
    }
    return _SemanticVersion(major, minor, patch);
  }

  @override
  int compareTo(_SemanticVersion other) {
    final majorDiff = major.compareTo(other.major);
    if (majorDiff != 0) {
      return majorDiff;
    }
    final minorDiff = minor.compareTo(other.minor);
    if (minorDiff != 0) {
      return minorDiff;
    }
    return patch.compareTo(other.patch);
  }

  bool operator >(_SemanticVersion other) => compareTo(other) > 0;
}
