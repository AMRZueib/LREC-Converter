package com.example.lrecconverter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
