import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

import 'package:lrecconverter/app/github_updates.dart';

String _releaseJson({
  Object? tagName = 'v1.2.0',
  Object? draft = false,
  Object? prerelease = false,
  Object? assets = const <Map<String, Object?>>[
    <String, Object?>{
      'name': 'LREC-Converter-Android.apk',
      'state': 'uploaded',
      'browser_download_url':
          'https://github.com/AMRZueib/LREC-Converter/releases/download/v1.2.0/LREC-Converter-Android.apk',
    },
  ],
  String? htmlUrl =
      'https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.2.0',
}) {
  return jsonEncode(<String, Object?>{
    'tag_name': tagName,
    'draft': draft,
    'prerelease': prerelease,
    'assets': assets,
    'html_url': htmlUrl,
  });
}

GithubUpdateChecker _checkerWithResponse({
  required int statusCode,
  required String body,
  Duration timeout = GithubUpdateChecker.defaultTimeout,
  int maxResponseBytes = GithubUpdateChecker.defaultMaxResponseBytes,
  void Function(Uri uri, Map<String, String> headers)? onRequest,
}) {
  return GithubUpdateChecker(
    timeout: timeout,
    maxResponseBytes: maxResponseBytes,
    transport: (uri, headers) async {
      onRequest?.call(uri, headers);
      return (statusCode: statusCode, body: body);
    },
  );
}

void main() {
  group('GithubUpdateChecker request contract', () {
    test('uses fixed HTTPS endpoint and required headers without query or credentials', () async {
      late Uri capturedUri;
      late Map<String, String> capturedHeaders;

      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.0.0'),
        onRequest: (uri, headers) {
          capturedUri = uri;
          capturedHeaders = headers;
        },
      );

      await checker.check('1.0.0');

      expect(capturedUri.scheme, 'https');
      expect(capturedUri.host, 'api.github.com');
      expect(
        capturedUri.path,
        '/repos/AMRZueib/LREC-Converter/releases/latest',
      );
      expect(capturedUri.hasQuery, isFalse);
      expect(capturedUri.hasFragment, isFalse);
      expect(capturedUri.userInfo, isEmpty);
      expect(capturedHeaders, <String, String>{
        HttpHeaders.acceptHeader: 'application/vnd.github+json',
        HttpHeaders.userAgentHeader: 'LREC-Converter',
      });
    });

    test('validates constructor bounds', () {
      expect(
        () => GithubUpdateChecker(timeout: Duration.zero),
        throwsArgumentError,
      );
      expect(
        () => GithubUpdateChecker(maxResponseBytes: 0),
        throwsArgumentError,
      );
    });
  });

  group('GithubUpdateChecker version comparisons', () {
    test('returns available with normalized version when remote is newer', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.2.3'),
      );

      final result = await checker.check('1.2.2');

      expect(result.status, GithubUpdateStatus.available);
      expect(result.latestVersion, '1.2.3');
    });

    test('accepts remote tag without v prefix and installed version with v prefix', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: '2.0.0'),
      );

      final result = await checker.check('v1.9.9');

      expect(result, const GithubUpdateResult.available('2.0.0'));
    });

    test('returns current when remote version equals installed version', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.2.3'),
      );

      final result = await checker.check('1.2.3');

      expect(result.status, GithubUpdateStatus.current);
      expect(result.latestVersion, isNull);
    });

    test('returns current when remote version is older than installed version', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.2.0'),
      );

      final result = await checker.check('1.3.0');

      expect(result, const GithubUpdateResult.current());
    });

    test('compares version segments numerically rather than lexicographically', () async {
      final newerMinorChecker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.10.0'),
      );
      expect(
        await newerMinorChecker.check('1.2.0'),
        const GithubUpdateResult.available('1.10.0'),
      );

      final olderMinorChecker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.2.0'),
      );
      expect(
        await olderMinorChecker.check('1.10.0'),
        const GithubUpdateResult.current(),
      );

      final newerMajorChecker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: '10.0.0'),
      );
      expect(
        await newerMajorChecker.check('2.9.9'),
        const GithubUpdateResult.available('10.0.0'),
      );

      final newerPatchChecker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v1.2.10'),
      );
      expect(
        await newerPatchChecker.check('1.2.2'),
        const GithubUpdateResult.available('1.2.10'),
      );
    });
  });

  group('GithubUpdateChecker release eligibility gates', () {
    test('returns current when expected APK asset is missing or mismatched', () async {
      final emptyAssets = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(assets: const <Object?>[]),
      );
      expect(
        await emptyAssets.check('1.0.0'),
        const GithubUpdateResult.current(),
      );

      final wrongName = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(
          assets: const <Map<String, Object?>>[
            <String, Object?>{'name': 'lrec-converter-android.apk'},
            <String, Object?>{'name': 'LREC-Converter-Android.apk.sha256'},
            <String, Object?>{'name': 'LREC-Converter-Windows.zip'},
          ],
        ),
      );
      expect(
        await wrongName.check('1.0.0'),
        const GithubUpdateResult.current(),
      );

      final notUploaded = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(
          assets: const <Map<String, Object?>>[
            <String, Object?>{
              'name': 'LREC-Converter-Android.apk',
              'state': 'starter',
            },
          ],
        ),
      );
      expect(
        await notUploaded.check('1.0.0'),
        const GithubUpdateResult.current(),
      );
    });

    test('ignores a matching APK name when upload state is missing', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(
          tagName: 'v1.5.0',
          assets: const <Object?>[
            'unexpected-string-entry',
            <String, Object?>{'name': 'LREC-Converter-Android.apk'},
          ],
        ),
      );

      expect(
        await checker.check('1.0.0'),
        const GithubUpdateResult.current(),
      );
    });

    test('ignores prerelease releases', () async {
      final flagPrerelease = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v2.0.0', prerelease: true),
      );
      expect(
        await flagPrerelease.check('1.0.0'),
        const GithubUpdateResult.current(),
      );

      final tagPrerelease = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v2.0.0-beta.1', prerelease: false),
      );
      expect(
        await tagPrerelease.check('1.0.0'),
        const GithubUpdateResult.unavailable(),
      );
    });

    test('ignores draft releases', () async {
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v2.0.0', draft: true),
      );

      expect(
        await checker.check('1.0.0'),
        const GithubUpdateResult.current(),
      );
    });
  });

  group('GithubUpdateChecker invalid payloads, versions, and limits', () {
    test('returns unavailable for malformed JSON and non-map JSON without crashing', () async {
      for (final body in <String>[
        '',
        '{not valid json',
        '[]',
        '[1, 2, 3]',
        '"v2.0.0"',
        '42',
        'true',
        'null',
      ]) {
        final checker = _checkerWithResponse(statusCode: 200, body: body);
        expect(
          await checker.check('1.0.0'),
          const GithubUpdateResult.unavailable(),
          reason: 'Expected unavailable for body: $body',
        );
      }
    });

    test('returns unavailable when required JSON fields have invalid types', () async {
      for (final body in <String>[
        jsonEncode(<String, Object?>{'tag_name': 'v2.0.0'}),
        _releaseJson(draft: 'false'),
        _releaseJson(prerelease: 0),
        _releaseJson(tagName: 123),
        _releaseJson(tagName: null),
        _releaseJson(assets: <String, Object?>{}),
      ]) {
        final checker = _checkerWithResponse(statusCode: 200, body: body);
        expect(
          await checker.check('1.0.0'),
          const GithubUpdateResult.unavailable(),
          reason: 'Expected unavailable for payload: $body',
        );
      }
    });

    test('returns unavailable for invalid remote tag versions', () async {
      for (final invalidTag in <String>[
        '',
        'latest',
        '1.2',
        '1.2.3.4',
        '01.2.3',
        '1.02.3',
        'V1.2.3',
        'v1.2.3+1',
        '1.2.3-rc.1',
        ' v1.2.3 ',
      ]) {
        final checker = _checkerWithResponse(
          statusCode: 200,
          body: _releaseJson(tagName: invalidTag),
        );
        expect(
          await checker.check('1.0.0'),
          const GithubUpdateResult.unavailable(),
          reason: 'Expected unavailable for tag: $invalidTag',
        );
      }
    });

    test('returns unavailable for invalid installedVersion without calling transport', () async {
      var called = false;
      final checker = _checkerWithResponse(
        statusCode: 200,
        body: _releaseJson(tagName: 'v2.0.0'),
        onRequest: (_, _) => called = true,
      );

      for (final invalidInstalled in <String>[
        '',
        '1.0',
        '1.0.0.0',
        '01.0.0',
        '1.0.0-alpha',
        '1.0.0+5',
        'V1.0.0',
      ]) {
        expect(
          await checker.check(invalidInstalled),
          const GithubUpdateResult.unavailable(),
          reason: 'Expected unavailable for installed: $invalidInstalled',
        );
      }
      expect(called, isFalse);
    });

    test('returns unavailable when response exceeds 1 MiB limit', () async {
      final oversizedPadding = 'a' * GithubUpdateChecker.defaultMaxResponseBytes;
      final oversizedBody = _releaseJson(
        tagName: 'v2.0.0',
        htmlUrl: oversizedPadding,
      );
      expect(
        utf8.encode(oversizedBody).length,
        greaterThan(GithubUpdateChecker.defaultMaxResponseBytes),
      );

      final checker = _checkerWithResponse(
        statusCode: 200,
        body: oversizedBody,
      );

      expect(
        await checker.check('1.0.0'),
        const GithubUpdateResult.unavailable(),
      );
    });
  });

  group('GithubUpdateChecker HTTP errors and offline handling', () {
    test('interprets 404 as current (no published release)', () async {
      final checker = _checkerWithResponse(
        statusCode: 404,
        body: '{"message":"Not Found"}',
      );

      expect(
        await checker.check('1.0.0'),
        const GithubUpdateResult.current(),
      );
    });

    test('interprets 403, 429, redirects, and 5xx as unavailable', () async {
      for (final statusCode in <int>[301, 302, 307, 401, 403, 429, 500, 502, 503]) {
        final checker = _checkerWithResponse(
          statusCode: statusCode,
          body: '{"message":"error"}',
        );

        expect(
          await checker.check('1.0.0'),
          const GithubUpdateResult.unavailable(),
          reason: 'Expected unavailable for HTTP $statusCode',
        );
      }
    });

    test('returns unavailable when offline or transport throws', () async {
      final socketChecker = GithubUpdateChecker(
        transport: (_, _) async =>
            throw const SocketException('Network is unreachable'),
      );
      expect(
        await socketChecker.check('1.0.0'),
        const GithubUpdateResult.unavailable(),
      );

      final timeoutChecker = GithubUpdateChecker(
        transport: (_, _) async => throw TimeoutException('Timed out'),
      );
      expect(
        await timeoutChecker.check('1.0.0'),
        const GithubUpdateResult.unavailable(),
      );

      final genericErrorChecker = GithubUpdateChecker(
        transport: (_, _) async => throw StateError('Unexpected failure'),
      );
      expect(
        await genericErrorChecker.check('1.0.0'),
        const GithubUpdateResult.unavailable(),
      );
    });

    test('enforces bounded timeout when transport hangs', () async {
      final completer = Completer<GithubUpdateResponse>();
      final checker = GithubUpdateChecker(
        timeout: const Duration(milliseconds: 20),
        transport: (_, _) => completer.future,
      );

      final result = await checker.check('1.0.0');

      expect(result, const GithubUpdateResult.unavailable());
    });
  });
}
