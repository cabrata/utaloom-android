package com.metrolist.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.metrolist.music.utils.InnerTubeXPlayer.SabrPlayback
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.EOFException

@RunWith(RobolectricTestRunner::class)
class ChunkedDataSourceTest {
    private val data = ByteArray(10) { it.toByte() }

    private class Recording(private val upstream: DataSource) : DataSource by upstream {
        val opened = mutableListOf<Pair<Long, Long>>()

        override fun open(dataSpec: DataSpec): Long {
            opened += dataSpec.position to dataSpec.length
            return upstream.open(dataSpec)
        }

        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    private fun readAll(source: DataSource, spec: DataSpec): ByteArray {
        val length = source.open(spec)
        val out = ByteArray(length.toInt())
        var offset = 0
        while (offset < out.size) {
            val read = source.read(out, offset, out.size - offset)
            if (read == C.RESULT_END_OF_INPUT) break
            offset += read
        }
        assertEquals(out.size, offset)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
        source.close()
        return out
    }

    @Test
    fun `open ended read is split into bounded ranges`() {
        val upstream = Recording(ByteArrayDataSource(data))
        val source = ChunkedDataSource(upstream, chunkBytes = 4)

        val bytes = readAll(source, DataSpec(Uri.parse("https://r1.googlevideo.com/videoplayback?clen=10")))

        assertArrayEquals(data, bytes)
        assertEquals(listOf(0L to 4L, 4L to 4L, 8L to 2L), upstream.opened)
    }

    @Test
    fun `read from an offset stays within the requested length`() {
        val upstream = Recording(ByteArrayDataSource(data))
        val source = ChunkedDataSource(upstream, chunkBytes = 4)
        val spec = DataSpec.Builder()
            .setUri("https://r1.googlevideo.com/videoplayback?clen=10")
            .setPosition(3)
            .setLength(5)
            .build()

        val bytes = readAll(source, spec)

        assertArrayEquals(data.copyOfRange(3, 8), bytes)
        assertEquals(listOf(3L to 4L, 7L to 1L), upstream.opened)
    }

    @Test
    fun `url without clen is passed through`() {
        val upstream = Recording(ByteArrayDataSource(data))
        val source = ChunkedDataSource(upstream, chunkBytes = 4)

        val bytes = readAll(source, DataSpec(Uri.parse("https://example.com/addon.flac")))

        assertArrayEquals(data, bytes)
        assertEquals(listOf(0L to C.LENGTH_UNSET.toLong()), upstream.opened)
    }

    @Test
    fun `playback reads past the first restricted range while downloads stay bounded`() {
        val upstream = Recording(ByteArrayDataSource(data))
        val stream = CachedStreamUrl(
            url = "https://r1.googlevideo.com/videoplayback?clen=10&c=TVHTML5_SIMPLY",
            requestHeaders = emptyMap(),
            clientName = "TVHTML5_SIMPLY",
            requireBoundedRange = true,
            rangeChunkSizeBytes = 4,
            useRangeChunks = true,
        )
        val request = DataSpec.Builder().setUri("song").setKey("song").setPosition(1).build()
        val playback = request.withResolvedStream(stream, fullRange = true)

        assertArrayEquals(data.copyOfRange(1, 10), readAll(ChunkedDataSource(upstream, 4), playback))
        assertEquals(listOf(1L to 4L, 5L to 4L, 9L to 1L), upstream.opened)
        assertEquals(4L, request.withResolvedStream(stream).length)
        assertEquals(4L, request.withResolvedStream(stream.copy(url = "https://example.com/audio"), fullRange = true).length)
    }

    @Test
    fun `prefetched SABR stream supports a cache hole across segments and a fresh read`() {
        val upstream = Recording(ByteArrayDataSource(data))
        val source = ChunkedDataSource(upstream, 4)
        val cache = StreamUrlCache()
        val bytes = flowOf(data.copyOfRange(0, 2), data.copyOfRange(2, 6), data.copyOfRange(6, 10))
        cache.put("song", "sabr://song", emptyMap(), "WEB_REMIX", 60, sabr = SabrPlayback(10, bytes))
        val request = DataSpec.Builder().setUri("song").setKey("song").build()
            .withResolvedStream(requireNotNull(cache["song"]), fullRange = true)

        assertArrayEquals(data.copyOfRange(3, 8), readAll(source, request.subrange(3, 5)))
        assertArrayEquals(data, readAll(source, request))
        assertTrue(upstream.opened.isEmpty())
    }

    @Test
    fun `truncated SABR audio is not cached as a completed song`() {
        val source = SabrDataSource()
        val spec = DataSpec.Builder().setUri("sabr://song").setCustomData(SabrPlayback(12, flowOf(data))).build()
        try {
            assertEquals(12L, source.open(spec))
            assertEquals(10, source.read(ByteArray(10), 0, 10))
            assertThrows(EOFException::class.java) { source.read(ByteArray(2), 0, 2) }
        } finally {
            source.close()
        }
    }

    @Test
    fun `narrow clients get 512KiB ranges`() {
        assertEquals(512L * 1024, ChunkedDataSource.rangeBytesFor(Uri.parse("https://x.googlevideo.com/v?c=ANDROID_VR")))
        assertEquals(512L * 1024, ChunkedDataSource.rangeBytesFor(Uri.parse("https://x.googlevideo.com/v?c=TVHTML5_SIMPLY")))
        assertEquals(1024L * 1024, ChunkedDataSource.rangeBytesFor(Uri.parse("https://x.googlevideo.com/v?c=WEB_REMIX")))
    }
}
