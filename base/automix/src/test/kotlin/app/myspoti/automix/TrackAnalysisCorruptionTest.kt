/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class TrackAnalysisCorruptionTest {
    private fun writeHeader(o: DataOutputStream) {
        o.writeInt(TrackAnalysis.VERSION)
        o.writeDouble(180.0); o.writeDouble(0.0); o.writeDouble(180.0); o.writeDouble(-14.0)
        o.writeInt(0); o.writeDouble(0.5); o.writeDouble(120.0); o.writeBoolean(true)
        o.writeBoolean(false); o.writeBoolean(false) // head & tail grids absent
    }

    @Test fun negativeBeatCountReturnsNullInsteadOfThrowing() {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            writeHeader(o)
            o.writeInt(-5)
        }
        assertNull(TrackAnalysis.read(ByteArrayInputStream(out.toByteArray())))
    }

    @Test fun hugeBeatCountReturnsNullInsteadOfOom() {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            writeHeader(o)
            o.writeInt(Int.MAX_VALUE)
        }
        assertNull(TrackAnalysis.read(ByteArrayInputStream(out.toByteArray())))
    }

    @Test fun hugeBarCountReturnsNullInsteadOfOom() {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { o ->
            writeHeader(o)
            o.writeInt(0) // 0 beats
            o.writeInt(1_000_000) // absurd bar count
        }
        assertNull(TrackAnalysis.read(ByteArrayInputStream(out.toByteArray())))
    }
}
