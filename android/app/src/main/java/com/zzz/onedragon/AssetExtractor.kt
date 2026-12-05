package com.zzz.onedragon

import android.content.Context
import java.io.File
import java.io.FileOutputStream

object AssetExtractor {
    fun ensureExtracted(context: Context): File {
        val workDir = File(context.filesDir, "onedragon")
        val lastUpdate = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        val stamp = File(workDir, ".extracted_${BuildConfig.VERSION_CODE}_$lastUpdate")
        if (stamp.exists()
            && File(workDir, "assets/game_data/platform/ios_gamepad").exists()
            && File(workDir, "assets/template/ios_gamepad").exists()
            && File(workDir, "assets/template/ios_trigrams").exists()
            && File(workDir, "config").exists()
        ) {
            return workDir
        }
        workDir.mkdirs()
        copyAssetDir(context, "onedragon", workDir)
        stamp.createNewFile()
        return workDir
    }

    private fun copyAssetDir(context: Context, assetPath: String, targetDir: File) {
        val children = context.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            targetDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { inp ->
                FileOutputStream(targetDir).use { out -> inp.copyTo(out) }
            }
            return
        }
        targetDir.mkdirs()
        for (child in children) {
            copyAssetDir(context, "$assetPath/$child", File(targetDir, child))
        }
    }
}
