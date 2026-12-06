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
        fun loadAll(pm: PackageManager, excludePackage: String): List<LaunchableApp> {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            return infos
                .map {
                    LaunchableApp(
                        label = it.loadLabel(pm).toString(),
                        packageName = it.activityInfo.packageName,
                        uid = it.activityInfo.applicationInfo.uid,
                    )
                }
                .filter { it.packageName != excludePackage }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        }
    }
}
