import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart' show AssetBundle, rootBundle;

const String lameLicenseAssetPath = 'licenses/LAME-LGPL-2.0.txt';
const String lamePackageName = 'LAME';

bool _lameLicenseRegistered = false;
bool _ffmpegLicenseRegistered = false;

void registerFfmpegLicense() {
  if (_ffmpegLicenseRegistered) return;
  _ffmpegLicenseRegistered = true;
  LicenseRegistry.addLicense(() async* {
    final text = await rootBundle.loadString('licenses/FFmpeg-LGPL-2.1.txt');
    yield LicenseEntryWithLineBreaks(const ['FFmpeg'], text);
  });
}

/// Registers the bundled LAME LGPL-2.0 license with [LicenseRegistry] once.
///
/// Subsequent calls are no-ops so repeated app/test initialization does not
/// duplicate the entry.
void registerLameLicense({AssetBundle? bundle}) {
  if (_lameLicenseRegistered) {
    return;
  }
  _lameLicenseRegistered = true;

  final AssetBundle assetBundle = bundle ?? rootBundle;
  LicenseRegistry.addLicense(() async* {
    final String licenseText = await assetBundle.loadString(
      lameLicenseAssetPath,
    );
    yield LicenseEntryWithLineBreaks(<String>[lamePackageName], licenseText);
  });
}

/// Resets registration state for isolated unit tests.
@visibleForTesting
void resetLameLicenseRegistrationForTest() {
  _lameLicenseRegistered = false;
}
