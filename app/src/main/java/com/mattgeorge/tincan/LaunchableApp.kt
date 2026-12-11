package com.mattgeorge.tincan

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

data class LaunchableApp(val label: String, val packageName: String, val uid: Int) {
    override fun toString() = label

    companion object {
        /**
         * Apps with a launcher activity. Visible to us through the MAIN/LAUNCHER <queries> entry
         * in the manifest, so QUERY_ALL_PACKAGES is not needed.
         */
        fun loadAll(pm: PackageManager, excludePackage: String): List<LaunchableApp> =
            query(pm, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
                .filter { it.packageName != excludePackage }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }

        /** One app, or null if it's not installed (or has no launcher activity). */
        fun forPackage(pm: PackageManager, packageName: String): LaunchableApp? =
            query(pm, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName))
                .firstOrNull()

        private fun query(pm: PackageManager, intent: Intent): List<LaunchableApp> {
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            return infos.map {
                LaunchableApp(
                    label = it.loadLabel(pm).toString(),
                    packageName = it.activityInfo.packageName,
                    uid = it.activityInfo.applicationInfo.uid,
                )
            }
        }
    }
}
