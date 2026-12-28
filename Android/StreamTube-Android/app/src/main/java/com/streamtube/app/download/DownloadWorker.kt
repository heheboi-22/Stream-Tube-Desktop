package com.streamtube.app.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.streamtube.app.StreamTubeActivity
import com.streamtube.app.R
import com.streamtube.app.StreamTubeApp
import com.streamtube.app.data.db.DownloadEntity
import com.streamtube.app.data.model.MediaStream
import com.streamtube.app.data.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/**
 * Downloads a video's separate video and audio streams in byte ranges, then joins them
 * into a regular MP4 (or an M4A for audio) with MediaMuxer: no re-encoding, no FFmpeg.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container = (context.applicationContext as StreamTubeApp).container
    private val dao = container.db.downloads()
    private val notifications = context.getSystemService(NotificationManager::class.java)

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        val quality = inputData.getInt(KEY_QUALITY, 720)
        val entity = dao.get(id) ?: return Result.failure()
        ensureChannel()
        setForegroundSafely(entity, 0f)
        val work = File(applicationContext.cacheDir, "dl-$id").apply { mkdirs() }
        return try {
            dao.progress(id, 0f, DownloadEntity.RUNNING, 0)
            val details = container.youtube.video(entity.videoId, forceRefresh = true)
            val audio = pickAudio(details.audioStreams)
            val video = if (entity.audioOnly) null else pickVideo(details.videoStreams, quality)
            val muxed = if (!entity.audioOnly && (video == null || audio == null)) details.muxedStreams.maxByOrNull { it.height } else null

            val parts = listOfNotNull(if (muxed == null) video else muxed, if (muxed == null) audio else null)
            if (parts.isEmpty()) throw IOException("No downloadable streams for this video")
            val total = parts.sumOf { it.contentLength.coerceAtLeast(1) }
            var doneBytes = 0L
            val files = parts.mapIndexed { i, s ->
                val f = File(work, "part$i")
                fetch(s, f) { got ->
                    val p = (doneBytes + got).toFloat() / total
                    updateProgress(entity, p * 0.97f, total)
                }
                doneBytes += f.length()
                f
            }
            dao.progress(id, 0.98f, DownloadEntity.MERGING, total)
            val audioFile = entity.audioOnly
            val ext = if (audioFile) "m4a" else "mp4"
            val mime = if (audioFile) "audio/mp4" else "video/mp4"
            val merged = File(work, "out.$ext")
            if (muxed != null) files[0].copyTo(merged, overwrite = true) else mux(files, merged)

            val name = DownloadRepository.sanitize(details.title) + " [" + details.id + "].$ext"
            val (path, uri) = publish(merged, name, mime)
            val label = when {
                audioFile -> "Audio • ${audio?.bitrate?.div(1000) ?: 128} kbps"
                muxed != null -> "${muxed.height}p"
                else -> "${minOf(video!!.width, video.height)}p"
            }
            val row = dao.get(id)
            if (row == null) { // removed from the list while it was being saved
                path?.let { File(it).delete() }
                uri?.let { applicationContext.contentResolver.delete(android.net.Uri.parse(it), null, null) }
                return Result.success()
            }
            dao.update(row.copy(status = DownloadEntity.DONE, progress = 1f, totalBytes = merged.length(),
                filePath = path, contentUri = uri, mimeType = mime, qualityLabel = label, error = null))
            notifyDone(entity, true, null)
            Result.success()
        } catch (e: CancellationException) {
            dao.get(id)?.let { dao.update(it.copy(status = DownloadEntity.FAILED, error = "Cancelled")) }
            throw e
        } catch (e: Exception) {
            dao.get(id)?.let { dao.update(it.copy(status = DownloadEntity.FAILED, error = e.message ?: e.javaClass.simpleName)) }
            notifyDone(entity, false, e.message)
            Result.failure()
        } finally {
            work.deleteRecursively()
        }
    }

    private var lastUpdate = 0L
    private suspend fun updateProgress(entity: DownloadEntity, p: Float, total: Long) {
        val now = System.currentTimeMillis()
        if (now - lastUpdate < 500) return
        lastUpdate = now
        dao.progress(entity.id, p, DownloadEntity.RUNNING, total)
        setForegroundSafely(entity, p)
    }

    private fun pickAudio(list: List<MediaStream>): MediaStream? {
        val mp4 = list.filter { it.mimeType.contains("mp4") && it.codec.startsWith("mp4a") }
        return (mp4.filter { it.isOriginalAudio }.ifEmpty { mp4 }).maxByOrNull { it.bitrate }
    }

    private fun pickVideo(list: List<MediaStream>, quality: Int): MediaStream? {
        val h264 = list.filter { it.codec.startsWith("avc1") }
        fun q(s: MediaStream) = minOf(s.width, s.height)
        return h264.filter { q(it) <= quality }.maxWithOrNull(compareBy({ q(it) }, { it.fps }))
            ?: h264.minByOrNull { q(it) }
    }

    /** Fetches in 8 MiB ranges: YouTube throttles or cuts off long single requests. */
    private suspend fun fetch(s: MediaStream, out: File, onProgress: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
        val chunk = 8L * 1024 * 1024
        var pos = 0L
        val length = s.contentLength
        FileOutputStream(out).use { fos ->
            val buf = ByteArray(64 * 1024)
            while (length <= 0 || pos < length) {
                coroutineContext.ensureActive()
                val end = if (length > 0) minOf(pos + chunk, length) - 1 else pos + chunk - 1
                val req = Request.Builder().url(s.url).header("Range", "bytes=$pos-$end").header("User-Agent", Http.BROWSER_UA).build()
                var got = 0L
                Http.mediaClient.newCall(req).execute().use { r ->
                    if (r.code == 416 && length <= 0 && pos > 0) return@withContext
                    if (!r.isSuccessful) throw IOException("Server answered HTTP ${r.code}")
                    r.body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                            got += n
                            pos += n
                            onProgress(pos)
                        }
                    }
                }
                if (got == 0L && (length > 0 || pos == 0L)) throw IOException("The download stopped before it was complete")
                if (length <= 0 && got < chunk) break
            }
        }
    }

    private fun mux(inputs: List<File>, out: File) {
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val extractors = mutableListOf<Pair<MediaExtractor, Int>>()
        try {
            for (f in inputs) {
                val ex = MediaExtractor().apply { setDataSource(f.absolutePath) }
                for (t in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(t)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        ex.selectTrack(t)
                        extractors += ex to muxer.addTrack(fmt)
                        break
                    }
                }
            }
            muxer.start()
            val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            for ((ex, track) in extractors) {
                while (true) {
                    buffer.clear()
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(track, buffer, info)
                    ex.advance()
                }
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            extractors.forEach { runCatching { it.first.release() } }
        }
    }

    /** Moves the finished file to Downloads/StreamTube, or the app's own folder before Android 10. */
    private fun publish(file: File, name: String, mime: String): Pair<String?, String?> {
        val ctx = applicationContext
        if (container.settings.current.dlPublicFolder && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = DownloadRepository.publicOutput(ctx, name, mime)
            if (uri != null) {
                try {
                    val os = ctx.contentResolver.openOutputStream(uri) ?: throw IOException("Couldn't write to the Downloads folder")
                    os.use { file.inputStream().use { input -> input.copyTo(it) } }
                } catch (e: Exception) {
                    ctx.contentResolver.delete(uri, null, null)
                    throw e
                }
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                return null to uri.toString()
            }
        }
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "Stream Tube").apply { mkdirs() }
        val dest = File(dir, name)
        file.copyTo(dest, overwrite = true)
        return dest.absolutePath to null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notifications.getNotificationChannel(CHANNEL) == null) {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        applicationContext, 1,
        Intent(applicationContext, StreamTubeActivity::class.java).putExtra(StreamTubeActivity.EXTRA_OPEN_DOWNLOADS, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private suspend fun setForegroundSafely(e: DownloadEntity, p: Float) {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(e.title)
            .setContentText(if (p >= 0.97f) "Finishing…" else "Downloading • ${(p * 100).toInt()}%")
            .setProgress(100, (p * 100).toInt(), p <= 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(e.id.toInt() + 1000, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(e.id.toInt() + 1000, n)
            setForeground(info)
        }
    }

    private fun notifyDone(e: DownloadEntity, ok: Boolean, error: String?) {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(e.title)
            .setContentText(if (ok) "Download complete" else "Download failed${error?.let { ": $it" } ?: ""}")
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        runCatching { notifications.notify(e.id.toInt() + 5000, n) }
    }

    companion object {
        const val KEY_ID = "id"
        const val KEY_QUALITY = "quality"
        const val CHANNEL = "downloads"
    }
}
