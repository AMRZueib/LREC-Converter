
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lrecconverter/app/license_notices.dart';

class _FakeAssetBundle extends CachingAssetBundle {
  _FakeAssetBundle(this.assets);

  final Map<String, String> assets;
  int loadCount = 0;

  @override
  Future<ByteData> load(String key) async {
    loadCount += 1;
    final String? value = assets[key];
    if (value == null) {
      throw FlutterError('Asset not found: $key');
    }
    final Uint8List bytes = Uint8List.fromList(value.codeUnits);
    return ByteData.view(bytes.buffer);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    resetLameLicenseRegistrationForTest();
  });

  test(
    'registerLameLicense registers LAME entry once from bundled asset',
    () async {
      const String sampleText = 'GNU LIBRARY GENERAL PUBLIC LICENSE\nVersion 2';
      final _FakeAssetBundle bundle = _FakeAssetBundle(<String, String>{
        lameLicenseAssetPath: sampleText,
      });

      registerLameLicense(bundle: bundle);
      registerLameLicense(bundle: bundle);

      final List<LicenseEntry> entries = await LicenseRegistry.licenses
          .where(
            (LicenseEntry entry) => entry.packages.contains(lamePackageName),
          )
          .toList();

      expect(entries, hasLength(1));
      expect(bundle.loadCount, 1);
      expect(
        entries.single.paragraphs
            .map((LicenseParagraph p) => p.text)
            .join('\n'),
        contains('Version 2'),
      );
    },
  );
}
