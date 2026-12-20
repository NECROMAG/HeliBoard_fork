// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Watches MediaStore for newly saved screenshots and emits (uri, mimeType, displayName) on the main thread.
 */
class ScreenshotWatcher(
    private val context: Context,
    private val onScreenshotCaptured: (uri: Uri, mimeType: String, displayName: String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val seenIds = LinkedHashSet<Long>()

    @Volatile
    private var startedAtSec: Long = 0L
    private var registered = false

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            ioExecutor.execute { queryRecentScreenshots() }
        }
    }

    fun hasPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureStarted() {
        if (registered || !hasPermission()) return
        // Look back 5s so a screenshot taken right before IME startup is still captured
        startedAtSec = (System.currentTimeMillis() / 1000L) - 5L
        context.contentResolver.registerContentObserver(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            true,
            observer
        )
        registered = true
        ioExecutor.execute { queryRecentScreenshots() }
    }

    fun shutdown() {
        if (registered) {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
            registered = false
        }
        ioExecutor.shutdownNow()
    }

    private fun queryRecentScreenshots() {
        if (!hasPermission()) return

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.IS_PENDING
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATA
            )
        }

        val selection = "${MediaStore.Images.Media.DATE_ADDED} >= ?"
        val selectionArgs = arrayOf(startedAtSec.toString())
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                }
                val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                } else {
                    -1
                }

                if (idCol < 0) return

                var checked = 0
                while (cursor.moveToNext() && checked < 5) {
                    checked++

                    val id = cursor.getLong(idCol)
                    if (seenIds.contains(id)) continue

                    if (pendingCol >= 0 && cursor.getInt(pendingCol) == 1) continue
                    if (sizeCol >= 0 && cursor.getLong(sizeCol) <= 0L) continue

                    val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    val path = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""

                    val isScreenshot = path.contains("screenshot", ignoreCase = true) ||
                        name.startsWith("screenshot", ignoreCase = true)
                    if (!isScreenshot) continue

                    seenIds.add(id)
                    if (seenIds.size > 50) {
                        seenIds.iterator().let { it.next(); it.remove() }
                    }

                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val mimeType = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: "image/png"

                    mainHandler.post { onScreenshotCaptured(contentUri, mimeType, name) }
                    return
                }
            }
        }
    }
}
