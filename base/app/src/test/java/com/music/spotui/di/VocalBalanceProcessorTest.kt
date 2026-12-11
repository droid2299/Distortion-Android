package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

@UnstableApi
class VocalBalanceProcessorTest {

    private val stereoFloat = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)
    private val stereo16 = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun rejectsMonoAndUnsupportedFormats() {
        val processor = VocalBalanceProcessor { VocalBalance.KARAOKE_PRESET }
        val mono = AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(mono))
        assertFalse(processor.isActive)
    }

    @Test
    fun neutralBalanceIsBitExactBypass() {
        val processor = VocalBalanceProcessor { VocalBalance.NEUTRAL }
        processor.configure(stereo16)
        processor.flush()

        val inputBytes = ByteArray(1024) { i -> ((i * 37) and 0xFF).toByte() }
        val input = ByteBuffer.wrap(inputBytes).order(ByteOrder.nativeOrder())
        processor.queueInput(input)

        val out = processor.output
        val actual = ByteArray(out.remaining())
        out.get(actual)
        assertArrayEquals(inputBytes, actual)
    }

    @Test
    fun karaokeReducesCenteredMidVocalWhilePreservingLowBass() {
        val processor = VocalBalanceProcessor { -1.0f }
        processor.configure(stereoFloat)
        processor.flush()

        val frames = 4096
        val vocalRmsIn = rmsOf(generateCenteredSine(frames, 1000.0, 0.5f))
        val vocalOut = runFloat(processor, generateCenteredSine(frames, 1000.0, 0.5f))
        val vocalRmsOut = rmsOf(vocalOut, startFrame = 1024)

        // Centered 1 kHz vocal should be strongly attenuated (> 65% reduction).
        assertTrue(
            "Expected vocal RMS ($vocalRmsOut) to be much lower than input ($vocalRmsIn)",
            vocalRmsOut < vocalRmsIn * 0.30f,
        )

        processor.flush()
        val bassIn = generateCenteredSine(frames, 70.0, 0.5f)
        val bassRmsIn = rmsOf(bassIn, startFrame = 1024)
        val bassOut = runFloat(processor, bassIn)
        val bassRmsOut = rmsOf(bassOut, startFrame = 1024)

        // Centered 70 Hz kick/bass should remain strong (> 75% retained).
        assertTrue(
            "Expected 70 Hz bass RMS ($bassRmsOut) to stay preserved relative to ($bassRmsIn)",
            bassRmsOut > bassRmsIn * 0.75f,
        )
    }

    @Test
    fun podcastBoostLiftsCenteredSpeechWithoutClipping() {
        val processor = VocalBalanceProcessor { 1.0f }
        processor.configure(stereoFloat)
        processor.flush()

        val frames = 4096
        val speechIn = generateCenteredSine(frames, 1200.0, 0.35f)
        val inRms = rmsOf(speechIn, startFrame = 1024)
        val speechOut = runFloat(processor, speechIn)
        val outRms = rmsOf(speechOut, startFrame = 1024)

        assertTrue(
            "Expected boosted vocal RMS ($outRms) > input RMS ($inRms)",
            outRms > inRms * 1.25f,
        )

        // Even with hot input near 0 dBFS, ceiling limiter prevents clipping above 1.0.
        processor.flush()
        val hotOut = runFloat(processor, generateCenteredSine(frames, 1200.0, 0.95f))
        var maxPeak = 0f
        for (sample in hotOut) {
            val a = abs(sample)
            if (a > maxPeak) maxPeak = a
        }
        assertTrue("Expected peak ($maxPeak) <= 1.0f", maxPeak <= 1.0f)
    }

    private fun generateCenteredSine(frames: Int, freqHz: Double, amp: Float): FloatArray {
        val samples = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val v = (sin(2.0 * PI * freqHz * i / 44_100.0) * amp).toFloat()
            samples[i * 2] = v
            samples[i * 2 + 1] = v
        }
        return samples
    }

    private fun runFloat(processor: VocalBalanceProcessor, stereoSamples: FloatArray): FloatArray {
        val buf = ByteBuffer.allocateDirect(stereoSamples.size * 4).order(ByteOrder.nativeOrder())
        for (s in stereoSamples) buf.putFloat(s)
        buf.flip()
        processor.queueInput(buf)
        val out = processor.output.order(ByteOrder.nativeOrder())
        val result = FloatArray(out.remaining() / 4)
        for (i in result.indices) result[i] = out.float
        return result
    }

    private fun rmsOf(samples: FloatArray, startFrame: Int = 0): Float {
        var sumSq = 0.0
        var count = 0
        for (i in (startFrame * 2) until samples.size) {
            sumSq += samples[i] * samples[i]
            count++
        }
        return if (count == 0) 0f else sqrt(sumSq / count).toFloat()
    }
}
