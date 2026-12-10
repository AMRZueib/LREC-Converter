import 'package:flutter/material.dart';
import 'package:lrecconverter/app/app.dart';
import 'package:lrecconverter/app/license_notices.dart';

void main() {
  registerLameLicense();
  registerFfmpegLicense();
  runApp(const LrecConverterApp());
}
