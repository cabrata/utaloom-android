package com.metrolist.music.playback.automix

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.music.constants.AutomixStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AutomixDspAndPlannerTest {

    private fun synthesizeClickTrack(bpm: Float, durationSec: Int, sampleRate: Int = 8000): FloatArray {
        val totalSamples = durationSec * sampleRate
        val samples = FloatArray(totalSamples)
        val periodSamples = (sampleRate * 60f / bpm).toInt()
        val clickLen = (sampleRate * 0.04f).toInt()
        var pos = 0
        while (pos < totalSamples) {
            for (i in 0 until clickLen) {
                if (pos + i >= totalSamples) break
                val env = 1f - (i.toFloat() / clickLen)
                samples[pos + i] = env * sin(2.0 * PI * 440.0 * i / sampleRate).toFloat()
            }
            pos += periodSamples
        }
        return samples
    }

    @Test
    fun estimateTempo_detects120BpmClickTrack() {
        val samples = synthesizeClickTrack(bpm = 120f, durationSec = 16)
        val env = AutomixDsp.computeEnergyEnvelope(samples, sampleRate = 8000)
        val estimate = AutomixDsp.estimateTempoAndBeatPhase(env)
        assertTrue("Expected ~120 BPM, got ${estimate.bpm}", estimate.bpm in 116f..124f)
        assertTrue("Expected high confidence, got ${estimate.confidence}", estimate.confidence > 0.5f)
    }

    @Test
    fun estimateTempo_detects96BpmClickTrack() {
        val samples = synthesizeClickTrack(bpm = 96f, durationSec = 18)
        val env = AutomixDsp.computeEnergyEnvelope(samples, sampleRate = 8000)
        val estimate = AutomixDsp.estimateTempoAndBeatPhase(env)
        assertTrue("Expected ~96 BPM, got ${estimate.bpm}", estimate.bpm in 92f..100f)
        assertTrue("Expected high confidence, got ${estimate.confidence}", estimate.confidence > 0.45f)
    }

    @Test
    fun detectIntroOutro_findsPaddedSilenceBoundaries() {
        val hopMs = AutomixDsp.DEFAULT_HOP_MS
        val totalHops = 500 // 10 seconds
        val introEnv = FloatArray(totalHops) { idx ->
            when {
                idx < 100 -> 0.001f // 2s quiet intro
                idx > 400 -> 0.001f // last 2s quiet outro
                else -> 0.8f
            }
        }
        val (introEndMs, outroStartMs) = AutomixDsp.detectIntroOutro(
            introEnvelope = introEnv,
            hopMs = hopMs,
            durationMs = 180_000L,
            outroWindowStartMs = 170_000L,
            outroEnvelope = introEnv,
        )
        assertEquals(2000L, introEndMs)
        assertTrue("outroStartMs=$outroStartMs should be near 173000", outroStartMs in 170_000L..176_000L)
    }

    @Test
    fun planner_alignsBeatsAndPreservesEqualPowerHeadroom() {
        val out = TrackAnalysis(
            mediaId = "out",
            bpm = 120f,
            bpmConfidence = 0.8f,
            beatPeriodMs = 500L,
            firstBeatMs = 0L,
            introEndMs = 0L,
            outroStartMs = 172_200L,
            durationMs = 180_000L,
        )
        val incoming = TrackAnalysis(
            mediaId = "in",
            bpm = 124f,
            bpmConfidence = 0.8f,
            beatPeriodMs = 484L,
            firstBeatMs = 0L,
            introEndMs = 2_000L,
            outroStartMs = 170_000L,
            durationMs = 180_000L,
        )
        val plan = AutomixPlanner.plan(
            outgoingDurationMs = 180_000L,
            outgoing = out,
            incoming = incoming,
            style = AutomixStyle.BASS_SWAP,
            fallbackDurationMs = 6_000L,
            baseSpeed = 1.0f,
        )
        assertNotNull(plan)
        val p = plan!!
        assertTrue(p.beatMatched)
        assertEquals(4_000L, p.blendDurationMs)
        assertEquals(0L, p.triggerPositionMs % 500L)
        assertTrue(p.incomingStartSpeed in 0.95f..1.05f)

        // Check equal-power sum of squares = 1 and individual gains <= 1
        for (step in 0..20) {
            val frame = p.evaluateFrame(step / 20f)
            assertTrue(frame.outgoingGain in 0f..1f)
            assertTrue(frame.incomingGain in 0f..1f)
            val power = frame.outgoingGain * frame.outgoingGain + frame.incomingGain * frame.incomingGain
            assertEquals(1f, power, 0.01f)
        }
    }

    @Test
    fun transitionFilterProcessor_bypassAndActiveFilteringAreStable() {
        val processor = TransitionFilterProcessor()
        val fmt = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(fmt, processor.configure(fmt))
        processor.flush()

        val frames = 512
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = sin(2.0 * PI * 1000.0 * i / 44_100.0).toFloat() * 0.5f
            input.putFloat(s).putFloat(-s)
        }
        input.flip()

        // Bypass mode: identical output
        processor.queueInput(input.duplicate())
        val bypassOut = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 2 * 4, bypassOut.remaining())
        assertEquals(input.duplicate().getFloat(), bypassOut.getFloat(), 1e-6f)

        // Active filter mode: no NaN/Inf, finite bounded samples
        processor.setCutoffs(lowPassHz = 1_200f, highPassHz = 250f)
        processor.queueInput(input)
        val filteredOut = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 2 * 4, filteredOut.remaining())
        while (filteredOut.hasRemaining()) {
            val sample = filteredOut.getFloat()
            assertFalse("NaN detected", sample.isNaN())
            assertTrue("Sample out of bounds: $sample", sample in -1f..1f)
        }
    }
}
