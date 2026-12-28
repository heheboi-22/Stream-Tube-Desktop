package com.streamtube.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.DownloadEntity
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

class DownloadRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    val downloads: Flow<List<DownloadEntity>> = db.downloads().all()

    suspend fun enqueue(video: VideoItem, audioOnly: Boolean, quality: Int): Long {
        val label = if (audioOnly) "Audio" else "${quality}p"
        val id = db.downloads().insert(
            DownloadEntity(
                videoId = video.id, title = video.title, channelName = video.channelName,
                thumbnail = video.thumbnail, durationSec = video.durationSec, audioOnly = audioOnly,
                qualityLabel = label, status = DownloadEntity.QUEUED,
            )
        )
        start(id, quality)
        return id
    }

    private fun start(id: Long, quality: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.current.dlWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_ID to id, DownloadWorker.KEY_QUALITY to quality))
            .setConstraints(constraints)
            .addTag("download")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("download-$id", ExistingWorkPolicy.REPLACE, request)
    }

    suspend fun retry(d: DownloadEntity) {
        db.downloads().update(d.copy(status = DownloadEntity.QUEUED, progress = 0f, error = null))
        start(d.id, d.qualityLabel.removeSuffix("p").toIntOrNull() ?: settings.current.dlQuality)
    }

    suspend fun delete(d: DownloadEntity) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).cancelUniqueWork("download-${d.id}")
        d.contentUri?.let { runCatching { context.contentResolver.delete(Uri.parse(it), null, null) } }
        d.filePath?.let { runCatching { File(it).delete() } }
        db.downloads().delete(d.id)
    }

    /** A URI other apps (and the in-app player) can open. */
    fun uriFor(d: DownloadEntity): Uri? = when {
        d.contentUri != null -> Uri.parse(d.contentUri)
        d.filePath != null -> androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", File(d.filePath))
        else -> null
    }

    companion object {
        fun sanitize(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(120).let(::fitBytes).ifBlank { "video" }

        /** File names are limited to 255 bytes; leaves room for the video's id and the extension. */
        private fun fitBytes(name: String): String {
            var end = name.length
            while (name.substring(0, end).toByteArray().size > 200) end = name.offsetByCodePoints(end, -1)
            return name.substring(0, end).trim()
        }

        /** Inserts a pending entry in the public Downloads/StreamTube folder (Android 10+). */
        fun publicOutput(context: Context, fileName: String, mime: String): Uri? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/Stream Tube")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }
    }
}
