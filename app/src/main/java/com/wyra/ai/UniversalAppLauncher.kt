package com.wyra.ai

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Locale

class UniversalAppLauncher(private val context: Context) {

    fun openAppByName(spokenName: String): String? {
        val target = spokenName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("^(please |can you |could you |would you )+"), "")
            .replace(Regex("^(open |launch |start |run |the )+"), "")
            .replace(Regex(" app$"), "")
            .trim()

        if (target.isBlank()) return null

        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val apps = try {
            pm.queryIntentActivities(launchIntent, PackageManager.MATCH_ALL)
        } catch (_: Exception) {
            emptyList()
        }

        var bestLabel: String? = null
        var bestPackage: String? = null
        var bestScore = 0

        for (resolveInfo in apps) {
            val label = resolveInfo.loadLabel(pm).toString()
            val normalizedLabel = label.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val pkg = resolveInfo.activityInfo.packageName
            val packageWords = pkg.substringAfterLast('.').replace(Regex("[^a-z0-9]"), " ")

            val score = when {
                normalizedLabel == target -> 120
                normalizedLabel.startsWith("$target ") -> 105
                target.startsWith("$normalizedLabel ") && normalizedLabel.length >= 3 -> 95
                normalizedLabel.contains(target) -> 85
                target.contains(normalizedLabel) && normalizedLabel.length >= 4 -> 75
                packageWords.contains(target.replace(" ", "")) && target.length >= 4 -> 60
                else -> 0
            }

            if (score > bestScore) {
                bestScore = score
                bestLabel = label
                bestPackage = pkg
            }
        }

        val packageToOpen = bestPackage ?: return null
        val intent = pm.getLaunchIntentForPackage(packageToOpen) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

        return try {
            context.startActivity(intent)
            bestLabel
        } catch (_: Exception) {
            null
        }
    }
}
