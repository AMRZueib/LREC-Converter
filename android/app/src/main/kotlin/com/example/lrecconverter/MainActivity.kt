package com.example.lrecconverter

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.example.lrecconverter.bridge.LrecBridgePlugin
import com.example.lrecconverter.bridge.BridgeServiceRegistry
import com.example.lrecconverter.bridge.CompletionNotifications
import com.example.lrecconverter.export.ExportPlugin
import com.example.lrecconverter.importing.LrecImportPlugin
import com.example.lrecconverter.playback.LrecPlaybackPlugin
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val exportPlugin = ExportPlugin()

    override fun onCreate(savedInstanceState: Bundle?) {
        CompletionNotifications.capturePendingSaveAttempt(intent, savedInstanceState != null)
        super.onCreate(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (CompletionNotifications.capturePendingSaveAttempt(intent) != null) {
            exportPlugin.notifyCompletionOpened()
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        BridgeServiceRegistry.mainActivityClass = MainActivity::class.java
        flutterEngine.plugins.add(LrecBridgePlugin(::openConversionNotifications))
        flutterEngine.plugins.add(LrecImportPlugin(LrecBridgePlugin.importRegistry(applicationContext)))
        flutterEngine.plugins.add(LrecPlaybackPlugin())
        flutterEngine.plugins.add(exportPlugin)
        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            "com.example.lrecconverter/project",
        ).setMethodCallHandler { call, result ->
            if (call.method == "installedGithubVersion") {
                @Suppress("DEPRECATION")
                val version = if (packageName == "io.github.amrzueib.lrecconverter") {
                    packageManager.getPackageInfo(packageName, 0).versionName
                } else null
                result.success(version)
                return@setMethodCallHandler
            }
            val project = "https://github.com/AMRZueib/LREC-Converter"
            val url = when (call.method) {
                "openSource" -> project
                "openReleases" -> "$project/releases"
                else -> {
                    result.notImplemented()
                    return@setMethodCallHandler
                }
            }
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                })
                result.success(true)
            } catch (_: ActivityNotFoundException) {
                result.success(false)
            }
        }
    }

    private fun openConversionNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1306)
        } else {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            })
        }
    }
}
