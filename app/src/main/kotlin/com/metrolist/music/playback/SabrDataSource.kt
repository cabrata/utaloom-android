package com.metrolist.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.metrolist.music.utils.InnerTubeXPlayer.SabrPlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import java.io.EOFException
import java.io.IOException

/** Reads InnerTubeX's sequential audio segments through Media3's byte-oriented cache. */
@UnstableApi
internal class SabrDataSource : BaseDataSource(true) {
    private var uri: Uri? = null
    private var segments: ReceiveChannel<ByteArray>? = null
    private var segment = ByteArray(0)
    private var offset = 0
    private var skip = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val stream = dataSpec.customData as? SabrPlayback ?: throw IOException("Missing SABR stream")
        val size = stream.length?.takeIf { it > 0L }
        if (size != null && dataSpec.position > size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        // An uncached seek must resume at the exact byte, even inside a variable-size segment.
        skip = dataSpec.position
        remaining = when {
            size == null -> dataSpec.length
            dataSpec.length == C.LENGTH_UNSET.toLong() -> size - skip
            else -> minOf(dataSpec.length, size - skip)
        }
        uri = dataSpec.uri
        if (remaining != 0L) {
            segments = stream.bytes.buffer(1).produceIn(CoroutineScope(Dispatchers.IO))
        }
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        while (this.offset == segment.size) {
            val next = try {
                runBlocking { checkNotNull(segments).receiveCatching() }
            } catch (e: InterruptedException) {
                throw java.io.InterruptedIOException().apply { initCause(e) }
            }
            next.exceptionOrNull()?.let { throw IOException("SABR audio interrupted", it) }
            segment = next.getOrNull() ?: run {
                if (remaining > 0 || skip > 0) throw EOFException("Incomplete SABR audio")
                return C.RESULT_END_OF_INPUT
            }
            this.offset = minOf(skip, segment.size.toLong()).toInt()
            skip -= this.offset
        }
        val available = minOf(length, segment.size - this.offset)
        val count = if (remaining < 0) available else minOf(available.toLong(), remaining).toInt()
        segment.copyInto(buffer, offset, this.offset, this.offset + count)
        this.offset += count
        if (remaining > 0) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        segments?.cancel()
        segments = null
        segment = ByteArray(0)
        offset = 0
        remaining = 0L
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }
}
