/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SegueDeckNanSafetyTest {
    private val rate = 44_100
    private val m = SegueFormat.T_MAX

    @Test fun nonFiniteSamplesNeverPoisonEqFilterOrSendStates() {
        val plan = SeguePlan(
            SeguePlan.Origin("t", "t"),
            SeguePlan.Side("a", null, 1_000_000L, SegueFormat.RATE_NOMINAL),
            SeguePlan.Side("b", null, 1_000_000L, SegueFormat.RATE_NOMINAL),
            SeguePlan.Span(1_000_000L, null, UnitKind.BAR, Clock.ELAPSED),
            SeguePlan.Pulse(PulseState.FREE, null, null),
            listOf(
                SeguePlan.Lane(LaneSide.OUTGOING, Target.LEVEL, Target.LEVEL.unit, listOf(SeguePlan.Knot(0, 0, KnotForm.Ramp), SeguePlan.Knot(m, -12_000, KnotForm.Ramp))),
                SeguePlan.Lane(LaneSide.OUTGOING, Target.SHELF_BOTTOM, Target.SHELF_BOTTOM.unit, listOf(SeguePlan.Knot(0, 0, KnotForm.Ramp), SeguePlan.Knot(m, -12_000, KnotForm.Ramp))),
                SeguePlan.Lane(LaneSide.OUTGOING, Target.SWEEP_HZ, Target.SWEEP_HZ.unit, listOf(SeguePlan.Knot(0, 16_000_000, KnotForm.Ramp), SeguePlan.Knot(m, 800_000, KnotForm.Ramp))),
                SeguePlan.Lane(LaneSide.OUTGOING, Target.SEND_ROOM, Target.SEND_ROOM.unit, listOf(SeguePlan.Knot(0, -12_000, KnotForm.Step), SeguePlan.Knot(m, -6_000, KnotForm.Step))),
                SeguePlan.Lane(LaneSide.OUTGOING, Target.SEND_ECHO, Target.SEND_ECHO.unit, listOf(SeguePlan.Knot(0, -12_000, KnotForm.Step), SeguePlan.Knot(m, -6_000, KnotForm.Step))),
            ),
        )
        val deck = SegueDeck(plan, LaneSide.OUTGOING, rate, channels = 2)
        val frames = 1024
        val buf = FloatArray(frames * 2) { i -> (0.4 * sin(2 * PI * 440.0 * (i / 2) / rate)).toFloat() }
        // Inject NaN and ±Infinity into the audio stream.
        buf[20] = Float.NaN
        buf[21] = Float.POSITIVE_INFINITY
        buf[22] = Float.NEGATIVE_INFINITY
        deck.process(buf, frames, 1_000_000L)
        assertTrue("All samples in poisoned block must stay finite", buf.all { it.isFinite() })

        // Verify subsequent clean audio remains finite (filter states were not poisoned).
        val clean = FloatArray(frames * 2) { i -> (0.4 * sin(2 * PI * 440.0 * (i / 2) / rate)).toFloat() }
        deck.process(clean, frames, 1_000_000L + frames * 1_000_000L / rate)
        assertTrue("Subsequent block must stay finite", clean.all { it.isFinite() })
    }
}
