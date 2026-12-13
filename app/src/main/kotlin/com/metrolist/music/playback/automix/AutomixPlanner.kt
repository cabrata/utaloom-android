package com.metrolist.music.playback.automix

import com.metrolist.music.constants.AutomixStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

data class MixFrame(
    val outgoingGain: Float,
    val incomingGain: Float,
    val outgoingLowPassHz: Float,
    val outgoingHighPassHz: Float,
    val incomingLowPassHz: Float,
    val incomingHighPassHz: Float,
    val incomingSpeed: Float,
)

data class AutomixPlan(
    val triggerPositionMs: Long,
    val incomingStartMs: Long,
    val blendDurationMs: Long,
    val incomingStartSpeed: Float,
    val baseSpeed: Float,
    val style: AutomixStyle,
    val beatMatched: Boolean,
) {
    fun evaluateFrame(progress: Float): MixFrame {
        val p = progress.coerceIn(0f, 1f)
        // Equal-power fade preserves perceived loudness without summing > 1.0 peak.
        val angle = (p * PI / 2.0)
        val outgoingGain = cos(angle).toFloat().coerceIn(0f, 1f)
        val incomingGain = sin(angle).toFloat().coerceIn(0f, 1f)

        val incomingSpeed = if (p < 0.45f) {
            incomingStartSpeed
        } else {
            val t = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            incomingStartSpeed + (baseSpeed - incomingStartSpeed) * smooth
        }

        val outLp: Float
        val outHp: Float
        val inLp: Float
        val inHp: Float

        when (style) {
            AutomixStyle.SMOOTH -> {
                outLp = expLerp(20_000f, 5_000f, p)
                outHp = 20f
                inLp = 20_000f
                inHp = 20f
            }
            AutomixStyle.BEAT_MATCH -> {
                inLp = 20_000f
                inHp = when {
                    p < 0.35f -> 220f
                    p < 0.60f -> expLerp(220f, 20f, (p - 0.35f) / 0.25f)
                    else -> 20f
                }
                outHp = when {
                    p < 0.45f -> 20f
                    p < 0.75f -> expLerp(20f, 240f, (p - 0.45f) / 0.30f)
                    else -> 240f
                }
                outLp = when {
                    p < 0.45f -> 20_000f
                    else -> expLerp(20_000f, 3_500f, (p - 0.45f) / 0.55f)
                }
            }
            AutomixStyle.BASS_SWAP -> {
                inLp = 20_000f
                inHp = when {
                    p < 0.45f -> 280f
                    p < 0.55f -> expLerp(280f, 20f, (p - 0.45f) / 0.10f)
                    else -> 20f
                }
                outHp = when {
                    p < 0.45f -> 20f
                    p < 0.55f -> expLerp(20f, 320f, (p - 0.45f) / 0.10f)
                    else -> 320f
                }
                outLp = when {
                    p < 0.55f -> 20_000f
                    else -> expLerp(20_000f, 1_200f, (p - 0.55f) / 0.45f)
                }
            }
        }

        return MixFrame(
            outgoingGain = outgoingGain,
            incomingGain = incomingGain,
            outgoingLowPassHz = outLp,
            outgoingHighPassHz = outHp,
            incomingLowPassHz = inLp,
            incomingHighPassHz = inHp,
            incomingSpeed = incomingSpeed,
        )
    }

    private fun expLerp(start: Float, end: Float, t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return (start * (end / start).toDouble().pow(clamped.toDouble())).toFloat()
    }
}

object AutomixPlanner {

    private const val MIN_BLEND_MS = 3_000L
    private const val MAX_BLEND_MS = 12_000L
    private const val MIN_CONFIDENCE = 0.35f

    fun plan(
        outgoingDurationMs: Long,
        outgoing: TrackAnalysis?,
        incoming: TrackAnalysis?,
        style: AutomixStyle,
        fallbackDurationMs: Long,
        baseSpeed: Float,
    ): AutomixPlan? {
        if (outgoingDurationMs <= MIN_BLEND_MS + 1_000L) return null
        val safeBaseSpeed = baseSpeed.coerceIn(0.25f, 4f)

        val outConfident = outgoing != null && outgoing.bpmConfidence >= MIN_CONFIDENCE && outgoing.beatPeriodMs > 0L
        val inConfident = incoming != null && incoming.bpmConfidence >= MIN_CONFIDENCE && incoming.beatPeriodMs > 0L

        val blendDurationMs = if (outConfident) {
            val eightBeats = outgoing!!.beatPeriodMs * 8L
            val fourBeats = outgoing.beatPeriodMs * 4L
            when {
                eightBeats in MIN_BLEND_MS..MAX_BLEND_MS -> eightBeats
                fourBeats in MIN_BLEND_MS..MAX_BLEND_MS -> fourBeats
                else -> eightBeats.coerceIn(MIN_BLEND_MS, MAX_BLEND_MS)
            }
        } else {
            fallbackDurationMs.coerceIn(MIN_BLEND_MS, MAX_BLEND_MS)
        }.coerceAtMost(outgoingDurationMs - 1_000L)

        if (blendDurationMs < 1_000L) return null

        val maxTrigger = (outgoingDurationMs - blendDurationMs).coerceAtLeast(1_000L)
        val rawTrigger = outgoing?.outroStartMs?.takeIf { it > 0L }
            ?.coerceIn(1_000L, maxTrigger)
            ?: maxTrigger

        val triggerPositionMs = if (outConfident) {
            snapToBeat(rawTrigger, outgoing!!.firstBeatMs, outgoing.beatPeriodMs)
                .coerceIn(1_000L, maxTrigger)
        } else {
            rawTrigger
        }

        val rawIncomingStart = incoming?.introEndMs?.coerceIn(0L, 12_000L) ?: 0L
        val incomingStartMs = if (inConfident) {
            snapToBeat(rawIncomingStart, incoming!!.firstBeatMs, incoming.beatPeriodMs)
                .coerceIn(0L, 12_000L)
        } else {
            rawIncomingStart
        }

        val tempoRatio = if (outConfident && inConfident) {
            bestTempoRatio(outgoing!!.bpm, incoming!!.bpm)
        } else {
            1f
        }
        val incomingStartSpeed = (safeBaseSpeed * tempoRatio).coerceIn(0.5f, 2f)

        return AutomixPlan(
            triggerPositionMs = triggerPositionMs,
            incomingStartMs = incomingStartMs,
            blendDurationMs = blendDurationMs,
            incomingStartSpeed = incomingStartSpeed,
            baseSpeed = safeBaseSpeed,
            style = style,
            beatMatched = outConfident && inConfident,
        )
    }

    internal fun bestTempoRatio(outgoingBpm: Float, incomingBpm: Float): Float {
        if (outgoingBpm <= 0f || incomingBpm <= 0f) return 1f
        val candidates = listOf(
            outgoingBpm / incomingBpm,
            (outgoingBpm * 2f) / incomingBpm,
            (outgoingBpm * 0.5f) / incomingBpm,
        )
        val best = candidates.minByOrNull { abs(it - 1f) } ?: 1f
        return if (best in 0.92f..1.08f) best else 1f
    }

    internal fun snapToBeat(positionMs: Long, firstBeatMs: Long, beatPeriodMs: Long): Long {
        if (beatPeriodMs <= 0L) return positionMs
        val delta = positionMs - firstBeatMs
        val index = (delta.toDouble() / beatPeriodMs).roundToLong()
        return (firstBeatMs + index * beatPeriodMs).coerceAtLeast(0L)
    }
}
