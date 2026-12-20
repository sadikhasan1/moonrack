package dev.rackrun.pool

import dev.rackrun.pool.core.Trig
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class TrigTest {
    /** The game's own sine and cosine give exactly StrictMath's bits, so the physics is unchanged. */
    @Test
    fun sameBitsAsStrictMath() {
        val r = Random(7)
        val xs = ArrayList<Double>()
        for (i in -2000..2000) xs += i * 0.001 * Math.PI
        for (k in -40..40) for (d in listOf(-1e-9, 0.0, 1e-9)) xs += k * Math.PI / 4 + d
        repeat(200_000) { xs += (r.nextFloat() * 2 - 1) * 40f.toDouble() }
        repeat(50_000) { xs += r.nextFloat().toDouble() * 1e-6 }
        repeat(20_000) { xs += (r.nextDouble() * 2 - 1) * 1e5 }
        for (x in xs) {
            assertEquals("sin $x", StrictMath.sin(x).toRawBits(), Trig.sin(x).toRawBits())
            assertEquals("cos $x", StrictMath.cos(x).toRawBits(), Trig.cos(x).toRawBits())
        }
    }
}
