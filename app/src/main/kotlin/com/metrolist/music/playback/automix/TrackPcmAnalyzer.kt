package com.metrolist.music.playback.automix

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * On-device PCM analyzer that reads strictly from locally cached audio spans
 * in [downloadCache] or [playerCache] — never issuing network requests.
 */
@OptIn(UnstableApi::class)
class TrackPcmAnalyzer(
    private val downloadCache: Cache,
    private val playerCache: Cache,
) {
    private val cacheLock = Mutex()
    private val results = object : LinkedHashMap<String, TrackAnalysis>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackAnalysis>?): Boolean =
            size > MAX_CACHED_ANALYSES
    }

    fun getCached(mediaId: String): TrackAnalysis? = synchronized(results) { results[mediaId] }

    suspend fun analyzeIfCached(
        mediaId: String,
        durationMs: Long,
    ): TrackAnalysis? {
        getCached(mediaId)?.let { return it }
        if (durationMs <= 0L) return null

        return cacheLock.withLock {
            getCached(mediaId)?.let { return@withLock it }
            val analyzed = withContext(Dispatchers.IO) {
                runCatching { performAnalysis(mediaId, durationMs) }
                    .onFailure { Timber.tag(TAG).d(it, "Automix cache analysis skipped for %s", mediaId) }
                    .getOrNull()
            }
            if (analyzed != null) {
                synchronized(results) {
                    results[mediaId] = analyzed
                }
            }
            analyzed
        }
    }

    private fun performAnalysis(mediaId: String, durationMs: Long): TrackAnalysis? {
        val (backingCache, length) = findCachedSource(mediaId) ?: return null
        val dataSource = CacheMediaDataSource(backingCache, mediaId, length)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(dataSource)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            val format = audioFormat ?: return null
            if (audioTrackIndex < 0) return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(audioTrackIndex)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val introEnvelope = decodeEnvelopeWindow(
                extractor = extractor,
                codec = codec,
                startUs = 0L,
                maxDurationUs = INTRO_WINDOW_US,
                defaultSampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100),
                defaultChannels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2),
            )
            if (introEnvelope.size < 32) return null

            var outroEnvelope: FloatArray? = null
            var outroWindowStartMs = 0L
            if (durationMs > 35_000L && backingCache.isCached(mediaId, (length * 0.7f).toLong(), (length * 0.25f).toLong().coerceAtLeast(1L))) {
                val tailStartMs = (durationMs - 30_000L).coerceAtLeast(0L)
                outroWindowStartMs = tailStartMs
                codec.flush()
                extractor.seekTo(tailStartMs * 1_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                outroEnvelope = decodeEnvelopeWindow(
                    extractor = extractor,
                    codec = codec,
                    startUs = tailStartMs * 1_000L,
                    maxDurationUs = OUTRO_WINDOW_US,
                    defaultSampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100),
                    defaultChannels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2),
                )
            }

            val tempo = AutomixDsp.estimateTempoAndBeatPhase(introEnvelope, AutomixDsp.DEFAULT_HOP_MS)
            val (introEndMs, outroStartMs) = AutomixDsp.detectIntroOutro(
                introEnvelope = introEnvelope,
                hopMs = AutomixDsp.DEFAULT_HOP_MS,
                durationMs = durationMs,
                outroWindowStartMs = outroWindowStartMs,
                outroEnvelope = outroEnvelope,
            )

            return TrackAnalysis(
                mediaId = mediaId,
                bpm = tempo.bpm,
                bpmConfidence = tempo.confidence,
                beatPeriodMs = tempo.beatPeriodMs,
                firstBeatMs = tempo.firstBeatMs,
                introEndMs = introEndMs,
                outroStartMs = outroStartMs,
                durationMs = durationMs,
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { dataSource.close() }
        }
    }

    private fun decodeEnvelopeWindow(
        extractor: MediaExtractor,
        codec: MediaCodec,
        startUs: Long,
        maxDurationUs: Long,
        defaultSampleRate: Int,
        defaultChannels: Int,
    ): FloatArray {
        val info = MediaCodec.BufferInfo()
        var sampleRate = defaultSampleRate
        var channels = defaultChannels
        var hopSamples = maxOf(1, (sampleRate * AutomixDsp.DEFAULT_HOP_MS) / 1000)
        var accSq = 0.0
        var accCount = 0
        val hops = ArrayList<Float>(1500)

        var inputDone = false
        var outputDone = false
        var decodedSamples = 0L
        val maxSamples = (maxDurationUs * sampleRate) / 1_000_000L

        while (!outputDone && decodedSamples < maxSamples) {
            if (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        val size = extractor.readSampleData(inBuf, 0)
                        val pts = extractor.sampleTime
                        if (size < 0 || (pts >= 0 && pts - startUs > maxDurationUs)) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, pts, 0)
                            extractor.advance()
                        }
                    }
                }
            }

            val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outFmt = codec.outputFormat
                    sampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                    channels = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
                    hopSamples = maxOf(1, (sampleRate * AutomixDsp.DEFAULT_HOP_MS) / 1000)
                }
                outIdx >= 0 -> {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val frameCount = info.size / (2 * channels)
                        for (f in 0 until frameCount) {
                            var mono = 0.0
                            for (c in 0 until channels) {
                                mono += outBuf.getShort() / 32768.0
                            }
                            mono /= channels
                            accSq += mono * mono
                            accCount++
                            decodedSamples++
                            if (accCount >= hopSamples) {
                                hops.add(sqrt(accSq / accCount).toFloat())
                                accSq = 0.0
                                accCount = 0
                            }
                            if (decodedSamples >= maxSamples) break
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        }
        return hops.toFloatArray()
    }

    private fun findCachedSource(mediaId: String): Pair<Cache, Long>? {
        for (cache in listOf(downloadCache, playerCache)) {
            val spans = runCatching { cache.getCachedSpans(mediaId) }.getOrNull().orEmpty()
            if (spans.isEmpty()) continue
            val firstSpan = spans.firstOrNull { it.position == 0L } ?: continue
            if (firstSpan.length < MIN_PREFIX_BYTES && spans.sumOf { it.length } < MIN_PREFIX_BYTES) continue
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(mediaId))
                .takeIf { it > 0L }
                ?: spans.maxOfOrNull { it.position + it.length }?.takeIf { it >= MIN_PREFIX_BYTES }
                ?: continue
            return cache to contentLength
        }
        return null
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) getInteger(key) else defaultValue

    /**
     * Read-only [MediaDataSource] backed strictly by ExoPlayer [Cache] with zero network fallback.
     */
    private class CacheMediaDataSource(
        cache: Cache,
        private val key: String,
        private val totalSize: Long,
    ) : MediaDataSource() {
        private val cacheDataSource = CacheDataSource(
            cache,
            /* upstream = */ null,
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
        )
        private var currentPosition = -1L

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= totalSize) return -1
            val toRead = minOf(size.toLong(), totalSize - position).toInt()
            if (toRead <= 0) return 0

            if (currentPosition != position) {
                runCatching { cacheDataSource.close() }
                val spec = DataSpec.Builder()
                    .setUri(Uri.EMPTY)
                    .setKey(key)
                    .setPosition(position)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .build()
                val opened = runCatching { cacheDataSource.open(spec) }.getOrElse { return -1 }
                if (opened == 0L) return -1
                currentPosition = position
            }

            val read = runCatching { cacheDataSource.read(buffer, offset, toRead) }.getOrElse {
                currentPosition = -1L
                return -1
            }
            if (read == C.RESULT_END_OF_INPUT || read < 0) {
                currentPosition = -1L
                return -1
            }
            currentPosition += read
            return read
        }

        override fun getSize(): Long = totalSize

        @Synchronized
        override fun close() {
            runCatching { cacheDataSource.close() }
            currentPosition = -1L
        }
    }

    companion object {
        private const val TAG = "TrackPcmAnalyzer"
        private const val MAX_CACHED_ANALYSES = 64
        private const val MIN_PREFIX_BYTES = 64L * 1024L
        private const val INTRO_WINDOW_US = 25_000_000L
        private const val OUTRO_WINDOW_US = 30_000_000L
        private const val TIMEOUT_US = 5_000L
    }
}
