package com.tamer.toma

import com.tamer.toma.access.CursorPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * مسار القطرة الطائرة: البداية والوصول بالظبط، والقوس مرفوع لفوق،
 * ومكان البداية لما القطرة لسه مظهرتش.
 */
class FlyingDropletCursorTest {

    @Test
    fun startsExactlyAtStartPoint() {
        val (x, y) = CursorPath.point(100f, 400f, 600f, 900f, 0f)
        assertEquals(100f, x, 0.01f)
        assertEquals(400f, y, 0.01f)
    }

    @Test
    fun landsExactlyOnTarget() {
        val (x, y) = CursorPath.point(100f, 400f, 600f, 900f, 1f)
        assertEquals(600f, x, 0.01f)
        assertEquals(900f, y, 0.01f)
    }

    @Test
    fun outOfRangeTIsClampedToTheEnds() {
        val (x1, _) = CursorPath.point(10f, 10f, 50f, 50f, -3f)
        assertEquals(10f, x1, 0.01f)
        val (x2, _) = CursorPath.point(10f, 10f, 50f, 50f, 7f)
        assertEquals(50f, x2, 0.01f)
    }

    @Test
    fun arcLiftsAboveTheStraightLine() {
        // حركة أفقية: منتصف المسار لازم يكون أعلى من الخط المستقيم
        val (_, y) = CursorPath.point(0f, 500f, 600f, 500f, 0.5f)
        assertTrue("القوس لازم يطلع فوق: $y", y < 500f)
    }

    @Test
    fun horizontalMidpointStaysBetweenTheEnds() {
        val (x, _) = CursorPath.point(0f, 500f, 600f, 500f, 0.5f)
        assertTrue("النص لازم يبقى في النص: $x", x in 290f..310f)
    }

    @Test
    fun firstFlightStartsFromTheRightEdge() {
        val (x, y) = CursorPath.startPoint(-1f, -1f, 720f, 1600f)
        assertTrue("يبدأ من اليمين: $x", x > 700f)
        assertEquals(960f, y, 0.5f)
    }

    @Test
    fun laterFlightsStartWhereTheDropletIs() {
        val (x, y) = CursorPath.startPoint(321f, 654f, 720f, 1600f)
        assertEquals(321f, x, 0.01f)
        assertEquals(654f, y, 0.01f)
    }
}
