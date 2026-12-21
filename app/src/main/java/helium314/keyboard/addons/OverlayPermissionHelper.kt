// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.addons

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import helium314.keyboard.latin.utils.Log

object OverlayPermissionHelper {
    private const val TAG = "OverlayPermissionHelper"

    @JvmStatic
    fun canDrawOverlays(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    @JvmStatic
    fun requestOverlayPermission(context: Context, showToast: Boolean = true) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (showToast) {
            Toast.makeText(
                context,
                "Включи «Поверх других окон» для клавиатуры",
                Toast.LENGTH_LONG
            ).show()
        }
        val scopedIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        try {
            context.startActivity(scopedIntent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Scoped overlay settings not found, trying generic", e)
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to open overlay permission screen", t)
        }
    }
}
