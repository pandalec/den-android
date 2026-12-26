package de.pandale.den.android.ui

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import de.pandale.den.android.BuildConfig

data class AppInfo(
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val packageName: String,
    val isDebug: Boolean,
)

object AppInfoProvider {
    fun load(context: Context): AppInfo {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        return AppInfo(
            appName = pm.getApplicationLabel(context.applicationInfo).toString(),
            versionName = info.versionName ?: "unknown",
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            packageName = context.packageName,
            isDebug = BuildConfig.DEBUG,
        )
    }
}
