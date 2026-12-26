package com.videoqa.reviewer.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.videoqa.reviewer.data.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

object FileHasher {
    suspend fun inspectVideo(context: Context, uri: Uri): VideoMetadata = withContext(Dispatchers.IO) {
        var name = "video.mp4"
        var size = 0L

        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0 && !c.isNull(nIdx)) name = c.getString(nIdx)
                if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 64)
        context.contentResolver.openInputStream(uri)?.use { stream ->
            var read = stream.read(buffer)
            while (read > 0) {
                digest.update(buffer, 0, read)
                read = stream.read(buffer)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }

        var width = 0
        var height = 0
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) {
                width = rawH
                height = rawW
            } else {
                width = rawW
                height = rawH
            }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            // Keep zeros if unreadable
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        VideoMetadata(
            uriString = uri.toString(),
            fileName = name,
            fileSizeBytes = size,
            durationMs = durationMs,
            width = width,
            height = height,
            sha256 = sha256
        )
    }
}
