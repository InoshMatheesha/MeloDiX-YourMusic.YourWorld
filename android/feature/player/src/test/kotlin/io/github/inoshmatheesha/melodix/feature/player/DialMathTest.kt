package io.github.inoshmatheesha.melodix.feature.player

import org.junit.Assert.assertEquals
import org.junit.Test

class DialMathTest {

    @Test
    fun aFullTurnIsTwoHours() {
        assertEquals(0f, DialMath.minutesAt(0f, -1f), 0.01f)
        assertEquals(30f, DialMath.minutesAt(1f, 0f), 0.01f)
        assertEquals(60f, DialMath.minutesAt(0f, 1f), 0.01f)
        assertEquals(90f, DialMath.minutesAt(-1f, 0f), 0.01f)
    }

    @Test
    fun turnsTheShortWayOverTheTop() {
        assertEquals(6f, DialMath.turned(117f, 3f), 0.01f)
        assertEquals(-6f, DialMath.turned(3f, 117f), 0.01f)
        assertEquals(20f, DialMath.turned(40f, 60f), 0.01f)
    }

    @Test
    fun aTapAtTheTopIsTheNearerEnd() {
        assertEquals(120f, DialMath.landed(1f, 100f), 0f)
        assertEquals(1f, DialMath.landed(1f, 20f), 0f)
        assertEquals(50f, DialMath.landed(50f, 100f), 0f)
    }

    @Test
    fun goesInFives() {
        assertEquals(5, DialMath.stepped(0f))
        assertEquals(45, DialMath.stepped(46.9f))
        assertEquals(120, DialMath.stepped(140f))
    }
}
