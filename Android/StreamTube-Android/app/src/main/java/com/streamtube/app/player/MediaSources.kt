package com.streamtube.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.streamtube.app.data.model.VideoDetails
import com.streamtube.app.data.net.Http
import java.io.ByteArrayInputStream

/** Turns a [VideoDetails] into the best ExoPlayer [MediaSource] for it. */
object MediaSources {
    val dataSourceFactory: DataSource.Factory by lazy {
        OkHttpDataSource.Factory(Http.mediaClient).setUserAgent(Http.BROWSER_UA)
    }

    fun metadata(d: VideoDetails): MediaMetadata = MediaMetadata.Builder()
        .setTitle(d.title)
        .setArtist(d.channelName)
        .setDisplayTitle(d.title)
        .setArtworkUri(Uri.parse(d.thumbnail))
        .setMediaType(if (d.isLive) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_VIDEO)
        .build()

    fun build(d: VideoDetails, audioOnly: Boolean): MediaSource {
        val base = MediaItem.Builder().setMediaId(d.id).setMediaMetadata(metadata(d))

        if (d.isLive) {
            val hls = d.hlsUrl ?: d.dashUrl ?: throw IllegalStateException("This live stream has no playable source")
            val item = base.setUri(hls)
                .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(8_000).build())
                .build()
            return if (d.hlsUrl != null) HlsMediaSource.Factory(dataSourceFactory).createMediaSource(item)
            else DashMediaSource.Factory(dataSourceFactory).createMediaSource(item)
        }

        val video = if (audioOnly) emptyList() else d.videoStreams.filter { it.hasIndex }
        val audio = d.audioStreams.filter { it.hasIndex }
        if (audio.isNotEmpty() && (audioOnly || video.isNotEmpty())) {
            val mpd = DashManifest.build(d.durationSec, video, audio, d.captions)
            val uri = Uri.parse("https://www.youtube.com/watch?v=${d.id}")
            val manifest = DashManifestParser().parse(uri, ByteArrayInputStream(mpd.toByteArray()))
            val item = base.setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build()
            return DashMediaSource.Factory(dataSourceFactory).createMediaSource(manifest, item)
        }

        // Older or unusual videos: a muxed progressive stream, then YouTube's own manifests.
        d.muxedStreams.maxByOrNull { it.height }?.let { s ->
            return ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(base.setUri(s.url).build())
        }
        d.hlsUrl?.let { return HlsMediaSource.Factory(dataSourceFactory).createMediaSource(base.setUri(it).build()) }
        d.dashUrl?.let { return DashMediaSource.Factory(dataSourceFactory).createMediaSource(base.setUri(it).build()) }
        throw IllegalStateException("No playable streams were found for this video")
    }

    const val UNSET = C.TIME_UNSET
}
