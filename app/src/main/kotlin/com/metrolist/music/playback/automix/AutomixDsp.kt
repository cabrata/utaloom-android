package com.metrolist.music.playback.automix

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

data class TrackAnalysis(
    val mediaId: String,
    val bpm: Float,
    val bpmConfidence: Float,
    val beatPeriodMs: Long,
    val firstBeatMs: Long,
    val introEndMs: Long,
    val outroStartMs: Long,
    val durationMs: Long,
)

data class TempoEstimate(
    val bpm: Float,
    val confidence: Float,
    val beatPeriodMs: Long,
    val firstBeatMs: Long,
)

/**
 * Pure Kotlin DSP helpers for on-device tempo, beat-phase, and intro/outro detection.
 */
object AutomixDsp {

    const val DEFAULT_HOP_MS = 20
    private const val MIN_BPM = 70f
    private const val MAX_BPM = 180f

    fun computeEnergyEnvelope(
        monoSamples: FloatArray,
        sampleRate: Int,
        hopMs: Int = DEFAULT_HOP_MS,
    ): FloatArray {
        if (monoSamples.isEmpty() || sampleRate <= 0 || hopMs <= 0) return FloatArray(0)
        val hopSamples = max(1, (sampleRate * hopMs) / 1000)
        val count = monoSamples.size / hopSamples
        if (count <= 0) return FloatArray(0)
        val env = FloatArray(count)
        for (i in 0 until count) {
            val start = i * hopSamples
            var sumSq = 0.0
            for (j in start until start + hopSamples) {
                val s = monoSamples[j].toDouble()
                sumSq += s * s
            }
            env[i] = sqrt(sumSq / hopSamples).toFloat()
        }
        return env
    }

    fun estimateTempoAndBeatPhase(
        envelope: FloatArray,
        hopMs: Int = DEFAULT_HOP_MS,
    ): TempoEstimate {
        if (envelope.size < 32 || hopMs <= 0) {
            return TempoEstimate(bpm = 120f, confidence = 0f, beatPeriodMs = 500L, firstBeatMs = 0L)
        }

        // Half-wave rectified onset strength function.
        val flux = FloatArray(envelope.size)
        for (i in 1 until envelope.size) {
            val diff = envelope[i] - envelope[i - 1]
            flux[i] = if (diff > 0f) diff else 0f
        }

        var mean = 0.0
        for (v in flux) mean += v
        mean /= flux.size
        var energy = 0.0
        for (i in flux.indices) {
            val centered = flux[i] - mean
            flux[i] = max(0.0, centered).toFloat()
            energy += flux[i] * flux[i]
        }
        if (energy <= 1e-9) {
            return TempoEstimate(bpm = 120f, confidence = 0f, beatPeriodMs = 500L, firstBeatMs = 0L)
        }

        val minLag = max(1, (60_000f / (MAX_BPM * hopMs)).toInt())
        val maxLag = minOf(flux.size / 2, (60_000f / (MIN_BPM * hopMs)).toInt())
        if (maxLag <= minLag) {
            return TempoEstimate(bpm = 120f, confidence = 0f, beatPeriodMs = 500L, firstBeatMs = 0L)
        }

        var bestLag = minLag
        var bestScore = -1.0
        var bestNorm = 0.0

        for (lag in minLag..maxLag) {
            var corr = 0.0
            var normA = 0.0
            var normB = 0.0
            val n = flux.size - lag
            for (i in 0 until n) {
                val a = flux[i].toDouble()
                val b = flux[i + lag].toDouble()
                corr += a * b
                normA += a * a
                normB += b * b
            }
            val denom = sqrt(normA * normB)
            val normCorr = if (denom > 1e-12) corr / denom else 0.0
            val bpm = 60_000.0 / (lag * hopMs)
            // Mild Gaussian prior centered at 120 BPM to reduce octave ambiguity.
            val octavePrior = exp(-0.5 * ((bpm - 120.0) / 45.0) * ((bpm - 120.0) / 45.0))
            val weighted = normCorr * (0.85 + 0.15 * octavePrior)
            if (weighted > bestScore) {
                bestScore = weighted
                bestNorm = normCorr
                bestLag = lag
            }
        }

        // Parabolic refinement around bestLag if interior.
        val refinedLag = refineLag(flux, bestLag, minLag, maxLag)
        val beatPeriodMs = (refinedLag * hopMs).roundToLong().coerceAtLeast(250L)
        val bpm = (60_000.0 / (refinedLag * hopMs)).toFloat().coerceIn(MIN_BPM, MAX_BPM)

        // Find strongest beat phase within [0, bestLag).
        var bestPhase = 0
        var bestPhaseSum = -1.0
        for (phase in 0 until bestLag) {
            var sum = 0.0
            var idx = phase
            while (idx < flux.size) {
                sum += flux[idx]
                idx += bestLag
            }
            if (sum > bestPhaseSum) {
                bestPhaseSum = sum
                bestPhase = phase
            }
        }

        val confidence = bestNorm.toFloat().coerceIn(0f, 1f)
        return TempoEstimate(
            bpm = bpm,
            confidence = confidence,
            beatPeriodMs = beatPeriodMs,
            firstBeatMs = bestPhase.toLong() * hopMs,
        )
    }

    private fun refineLag(flux: FloatArray, bestLag: Int, minLag: Int, maxLag: Int): Double {
        if (bestLag <= minLag || bestLag >= maxLag) return bestLag.toDouble()
        fun rawCorr(lag: Int): Double {
            var sum = 0.0
            val n = flux.size - lag
            for (i in 0 until n) sum += flux[i] * flux[i + lag]
            return sum
        }
        val y0 = rawCorr(bestLag - 1)
        val y1 = rawCorr(bestLag)
        val y2 = rawCorr(bestLag + 1)
        val denom = 2.0 * (y0 - 2.0 * y1 + y2)
        if (kotlin.math.abs(denom) < 1e-12) return bestLag.toDouble()
        val delta = ((y0 - y2) / denom).coerceIn(-0.5, 0.5)
        return bestLag + delta
    }

    fun detectIntroOutro(
        introEnvelope: FloatArray,
        hopMs: Int = DEFAULT_HOP_MS,
        durationMs: Long,
        outroWindowStartMs: Long = 0L,
        outroEnvelope: FloatArray? = null,
    ): Pair<Long, Long> {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val introPeak = introEnvelope.maxOrNull() ?: 0f
        val introThreshold = introPeak * 0.125f // roughly -18 dB of peak

        // Find first sustained window (3 consecutive hops = 60 ms) above threshold.
        var introEndMs = 0L
        if (introPeak > 1e-5f && introEnvelope.size >= 3) {
            for (i in 0..introEnvelope.size - 3) {
                if (introEnvelope[i] >= introThreshold &&
                    introEnvelope[i + 1] >= introThreshold &&
                    introEnvelope[i + 2] >= introThreshold
                ) {
                    introEndMs = (i.toLong() * hopMs).coerceIn(0L, 15_000L)
                    break
                }
            }
        }

        val tail = outroEnvelope?.takeIf { it.isNotEmpty() } ?: introEnvelope
        val tailStartMs = if (outroEnvelope != null && outroEnvelope.isNotEmpty()) outroWindowStartMs else 0L
        val tailPeak = max(introPeak, tail.maxOrNull() ?: 0f)
        val outroThreshold = tailPeak * 0.125f

        val minOutro = (safeDuration - 25_000L).coerceAtLeast(0L)
        val maxOutro = (safeDuration - 4_000L).coerceAtLeast(minOutro)
        var outroStartMs = (safeDuration - 8_000L).coerceIn(minOutro, maxOutro)

        if (tailPeak > 1e-5f && tail.size >= 3) {
            for (i in tail.size - 3 downTo 0) {
                if (tail[i] >= outroThreshold &&
                    tail[i + 1] >= outroThreshold &&
                    tail[i + 2] >= outroThreshold
                ) {
                    val activeEndMs = tailStartMs + (i + 3).toLong() * hopMs
                    // Start blending slightly before energy drops off completely.
                    outroStartMs = (activeEndMs - 5_000L).coerceIn(minOutro, maxOutro)
                    break
                }
            }
        }

        return introEndMs to outroStartMs
    }
}
