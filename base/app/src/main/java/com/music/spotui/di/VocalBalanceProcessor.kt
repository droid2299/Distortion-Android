package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Real-time Vocal Balance / Karaoke control followed by [VocalBalanceProcessor] on the audio thread.
 *
 * Range: `-1.0f` (maximum center vocal reduction / karaoke) through `0.0f` (exact bit-for-bit bypass)
 * to `+1.0f` (maximum vocal / speech clarity boost).
 */
object VocalBalance {
    const val MIN = -1.0f
    const val MAX = 1.0f
    const val NEUTRAL = 0.0f
    const val KARAOKE_PRESET = -0.85f
    const val PODCAST_BOOST_PRESET = 0.75f
    const val STEP_COUNT = 20
    const val STEP_PERCENT = 5
    const val NEAR_ZERO_SNAP = 0.04f

    @Volatile
    var current: Float = NEUTRAL

    /**
     * Normalizes a vocal balance value into discrete 5% integer steps in `[-20, +20]`,
     * preserving the near-zero snap (`|v| < 0.04f -> 0`) so bit-exact bypass engages reliably.
     */
    fun normalizeStep(value: Float): Int {
        if (!value.isFinite()) return 0
        val clamped = value.coerceIn(MIN, MAX)
        if (abs(clamped) < NEAR_ZERO_SNAP) return 0
        return (clamped * STEP_COUNT).roundToInt().coerceIn(-STEP_COUNT, STEP_COUNT)
    }

    /** Converts a normalized integer step in `[-20, +20]` to its canonical float value. */
    fun stepToFloat(step: Int): Float =
        step.coerceIn(-STEP_COUNT, STEP_COUNT) / STEP_COUNT.toFloat()

    /** Returns the canonical stepped float value for [value]. */
    fun normalize(value: Float): Float = stepToFloat(normalizeStep(value))

    /** Returns the signed percentage (`-100..100` in 5% steps) matching [normalizeStep]. */
    fun toPercent(value: Float): Int = normalizeStep(value) * STEP_PERCENT

    /** Returns true only when [balance] and [presetValue] match the exact same normalized step. */
    fun isPresetSelected(balance: Float, presetValue: Float): Boolean =
        normalizeStep(balance) == normalizeStep(presetValue)
}

/**
 * Bass-preserving Mid/Side vocal balance DSP for [LocalPlayer] (local files, offline downloads,
 * and extension audio streams).
 *
 * Splits the stereo Mid channel `M = (L + R) / 2` with a first-order low-pass crossover at 180 Hz
 * into `M_low` (kick drums & bass) and `M_high` (centered vocals & speech):
 * - **Vocal Reduce (`balance < 0`)**: smoothly attenuates `M_high` while preserving `M_low` and
 *   gently reinforcing the stereo Side channel `S = (L - R) / 2` so karaoke playback keeps warm bass.
 * - **Vocal Boost (`balance > 0`)**: lifts `M_high` (up to ~+5.5 dB vocal presence) while gently
 *   trimming `S` and applying makeup gain + a `-0.1 dBFS` peak limiter so voices stay clear without clipping.
 * - **Neutral (`balance == 0` and settled)**: exact zero-allocation pass-through copy.
 */
@UnstableApi
class VocalBalanceProcessor(
    private val source: () -> Float = { VocalBalance.current },
) : BaseAudioProcessor() {

    private var isFloat = false
    private var balance = 0f
    private var lowPassAlpha = 0f
    private var midLowState = 0f
    private var limiterGain = 1f
    private var release = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if ((enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) ||
            inputAudioFormat.channelCount != 2 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        isFloat = enc == C.ENCODING_PCM_FLOAT
        lowPassAlpha = (1.0 - exp(-2.0 * PI * BASS_CROSSOVER_HZ / inputAudioFormat.sampleRate)).toFloat()
            .coerceIn(0.0001f, 0.9999f)
        release = 1f - exp(-1f / (0.2f * inputAudioFormat.sampleRate))
        return inputAudioFormat
    }

    override fun onFlush() {
        balance = target()
        midLowState = 0f
        limiterGain = 1f
    }

    override fun onReset() {
        balance = 0f
        midLowState = 0f
        limiterGain = 1f
    }

    private fun target(): Float {
        val raw = source()
        return if (raw.isFinite()) raw.coerceIn(VocalBalance.MIN, VocalBalance.MAX) else VocalBalance.NEUTRAL
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val targetBalance = target()
        if (abs(targetBalance) < SETTLED && abs(balance) < SETTLED && limiterGain > 1f - SETTLED) {
            balance = 0f
            midLowState = 0f
            limiterGain = 1f
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer)
            out.flip()
            return
        }

        val frameBytes = if (isFloat) 8 else 4
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return

        val out = replaceOutputBuffer(frames * frameBytes)
        inputBuffer.order(ByteOrder.nativeOrder())

        var remaining = frames
        while (remaining > 0) {
            val block = min(remaining, GLIDE_FRAMES)
            balance += (targetBalance - balance) * GLIDE_RATE
            if (abs(targetBalance - balance) < SETTLED) balance = targetBalance

            val unwinding = balance == 0f
            if (unwinding) {
                limiterGain += (1f - limiterGain) * GLIDE_RATE
            }

            val midHighGain: Float
            val sideGain: Float
            val makeupGain: Float
            if (balance < 0f) {
                val reduce = -balance
                midHighGain = 1f - reduce * MAX_VOCAL_CUT
                sideGain = 1f + reduce * KARAOKE_SIDE_LIFT
                makeupGain = 1f
            } else {
                val boost = balance
                midHighGain = 1f + boost * MAX_VOCAL_BOOST
                sideGain = 1f - boost * BOOST_SIDE_TRIM
                makeupGain = 1f / (1f + boost * BOOST_MAKEUP_SCALE)
            }

            repeat(block) {
                val l = if (isFloat) inputBuffer.float else inputBuffer.short * (1f / 32768f)
                val r = if (isFloat) inputBuffer.float else inputBuffer.short * (1f / 32768f)

                val mid = (l + r) * 0.5f
                val side = (l - r) * 0.5f

                // First-order 180 Hz low-pass keeps kick drums and bass intact in Mid.
                midLowState += lowPassAlpha * (mid - midLowState)
                val midHigh = mid - midLowState

                val processedMid = midLowState + midHigh * midHighGain
                val processedSide = side * sideGain

                var outL = (processedMid + processedSide) * makeupGain
                var outR = (processedMid - processedSide) * makeupGain

                if (!unwinding) {
                    val peak = max(abs(outL), abs(outR))
                    limiterGain += (1f - limiterGain) * release
                    if (peak * limiterGain > CEILING) {
                        limiterGain = CEILING / peak
                    }
                }

                outL *= limiterGain
                outR *= limiterGain

                if (isFloat) {
                    out.putFloat(outL)
                    out.putFloat(outR)
                } else {
                    out.putShort((outL * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
                    out.putShort((outR * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
                }
            }
            remaining -= block
        }
        out.flip()
    }

    companion object {
        private const val BASS_CROSSOVER_HZ = 180.0
        private const val MAX_VOCAL_CUT = 0.92f
        private const val KARAOKE_SIDE_LIFT = 0.22f
        private const val MAX_VOCAL_BOOST = 0.90f
        private const val BOOST_SIDE_TRIM = 0.25f
        private const val BOOST_MAKEUP_SCALE = 0.22f
        private const val GLIDE_FRAMES = 64
        private const val GLIDE_RATE = 0.08f
        private const val SETTLED = 0.001f
        /** -0.1 dBFS ceiling limiter. */
        private const val CEILING = 0.9886f
    }
}
