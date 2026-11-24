package com.piliang.batch.host

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.WindowCompat
import com.longbridge.nsh.NshView
import java.io.File

open class MainActivity : Activity() {
    private lateinit var nsh: NshView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)

        nsh = NshView(this)
        nsh.setErrorListener { message -> Log.e(TAG, message) }
        nsh.setStorageDirectory(File(filesDir, "nsh/session"))
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        nsh.setParams(
            mapOf(
                "versionName" to (packageInfo.versionName ?: ""),
                "versionCode" to PackageInfoCompat.getLongVersionCode(packageInfo),
            ),
        )

        bridges = Bridges(this, nsh)
        bridges.register()

        applySystemBars()
        setContentView(nsh)
        if (!nsh.loadAssetBundle("nsh")) {
            Log.e(TAG, "could not load assets/nsh/bundle.nshc")
        }
        sendTheme()
    }

    private lateinit var bridges: Bridges

    /** 深色主题下系统栏图标要用浅色，否则时间和电量在深底上看不清。 */
    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** TSX 的配色靠这条事件切换，系统主题一改就通知。 */
    private fun sendTheme() {
        nsh.send("theme", mapOf("dark" to isNight()))
    }

    private fun applySystemBars() {
        val night = isNight()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night
        window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        window.navigationBarColor = if (night) 0xFF0C120F.toInt() else 0xFFF3F6F2.toInt()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBars()
        sendTheme()
    }

    override fun onDestroy() {
        if (::bridges.isInitialized) bridges.destroy()
        nsh.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!nsh.handleBack()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::bridges.isInitialized) bridges.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (::bridges.isInitialized) bridges.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    companion object {
        private const val TAG = "wanchun-host"
    }
}
