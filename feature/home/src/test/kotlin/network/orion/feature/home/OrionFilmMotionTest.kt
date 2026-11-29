package network.orion.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class OrionFilmMotionTest {
    private val frame = 1f/30f

    @Test fun projectedStrandsMeetTheRimAndStayInsideIt() {
        val mesh = OrionFilmMesh()
        val motion = OrionFilmMotion(OrionPresencePosture.IDLE)
        for (posture in OrionPresencePosture.entries) {
            motion.contact(-.37f,.52f)
            repeat(14) { motion.advance(frame,posture,.91f) }
            motion.release()
            motion.advance(frame,posture,0f)
            for (i in 0..2) {
                mesh.project(i,motion)
                for (strand in mesh.strands) {
                    for (c in 0 until OrionFilmMesh.COLUMNS) {
                        val r = hypot(strand[2*c],strand[2*c+1])
                        assertTrue(r.isFinite() && r <= OrionFilmMesh.RADIUS+.005f)
                        if (c == 0 || c == OrionFilmMesh.COLUMNS-1) assertEquals(OrionFilmMesh.RADIUS,r,.005f)
                    }
                }
            }
        }
    }

    @Test fun syllablesTravelThroughTheFoldsAndLeaveNoEnvelopeAfterCapture() {
        val motion = OrionFilmMotion(OrionPresencePosture.LISTENING)
        repeat(3) { motion.advance(frame,OrionPresencePosture.LISTENING,1f) }
        assertEquals(1f,motion.sample(frame),.001f)
        assertEquals(0f,motion.sample(8*frame),.001f)
        repeat(7) { motion.advance(frame,OrionPresencePosture.LISTENING,0f) }
        assertEquals(0f,motion.sample(frame),.001f)
        assertEquals(1f,motion.sample(8*frame),.001f)
        motion.advance(frame,OrionPresencePosture.REVIEW,0f)
        assertEquals(0f,motion.sample(8*frame),0f)
    }

    @Test fun staticPosturesDifferButRepeatedInputsDoNotAnimateThem() {
        val motion = OrionFilmMotion(OrionPresencePosture.IDLE)
        val mesh = OrionFilmMesh()
        fun front(state: OrionPresencePosture): FloatArray {
            motion.advance(frame,state,.86f,still=true)
            mesh.project(2,motion)
            return mesh.strands[16].copyOf()
        }
        val idle = front(OrionPresencePosture.IDLE)
        val review = front(OrionPresencePosture.REVIEW)
        assertFalse(idle.contentEquals(review))
        motion.edit()
        motion.contact(.1f,.1f)
        assertTrue(review.contentEquals(front(OrionPresencePosture.REVIEW)))
    }

    @Test fun editingAndQuickTouchesDeformTheFilmAtTheSameElapsedTime() {
        val written = OrionFilmMotion(OrionPresencePosture.COMPOSING)
        val control = OrionFilmMotion(OrionPresencePosture.COMPOSING)
        val mesh = OrionFilmMesh()
        fun distance(): Float {
            mesh.project(2,control)
            val expected = mesh.strands[16].copyOf()
            mesh.project(2,written)
            return expected.indices.maxOf { abs(expected[it]-mesh.strands[16][it]) }
        }
        written.edit()
        repeat(10) {
            control.advance(frame,OrionPresencePosture.COMPOSING,0f)
            written.advance(frame,OrionPresencePosture.COMPOSING,0f)
        }
        assertTrue(distance() > .5f)
        repeat(35) {
            control.advance(frame,OrionPresencePosture.COMPOSING,0f)
            written.advance(frame,OrionPresencePosture.COMPOSING,0f)
        }
        assertEquals(0f,distance(),.0001f)
        written.contact(0f,0f)
        written.release()
        repeat(4) {
            control.advance(frame,OrionPresencePosture.COMPOSING,0f)
            written.advance(frame,OrionPresencePosture.COMPOSING,0f)
        }
        assertTrue(distance() > .1f)
    }

    @Test fun cloudParallaxTracksTheWholeStageWithoutPressingAFilm() {
        val motion = OrionFilmMotion(OrionPresencePosture.IDLE)
        motion.contact(2f,-3f,cloud=true)
        repeat(30) { motion.advance(frame,OrionPresencePosture.IDLE,0f) }
        assertEquals(.61f,motion.stageTime,.001f)
        assertEquals(.59f,motion.time,.001f)
        assertEquals(1f,motion.stagePanX,.01f)
        assertEquals(-1f,motion.stagePanY,.01f)
        assertEquals(0f,motion.pressure,0f)
        motion.release()
        repeat(30) { motion.advance(frame,OrionPresencePosture.IDLE,0f) }
        assertEquals(0f,motion.stagePanX,.01f)
        assertEquals(0f,motion.stagePanY,.01f)
        motion.contact(.5f,.7f)
        motion.advance(frame,OrionPresencePosture.IDLE,0f,still=true)
        assertFalse(motion.interacting)
        assertEquals(0f,motion.stageTime,0f)
    }

    @Test fun aPublishedFrameKeepsItsOwnPoseAndSyllableHistory() {
        val live = OrionFilmMotion(OrionPresencePosture.IDLE)
        live.contact(-.32f,.46f)
        repeat(12) { live.advance(frame,OrionPresencePosture.LISTENING,.67f) }
        live.release()
        live.advance(frame,OrionPresencePosture.LISTENING,.24f)
        val published = OrionFilmMotion(OrionPresencePosture.READING)
        published.copyFrameFrom(live)
        val mesh = OrionFilmMesh()
        fun coordinates(motion: OrionFilmMotion): FloatArray {
            mesh.project(2,motion)
            return mesh.strands[16].copyOf()
        }
        val presented = coordinates(live)
        assertTrue(presented.contentEquals(coordinates(published)))
        repeat(20) { live.advance(frame,OrionPresencePosture.REVIEW,0f) }
        assertFalse(presented.contentEquals(coordinates(live)))
        assertTrue(presented.contentEquals(coordinates(published)))
    }

    @Test fun staticFoldsMatchReferenceCanvasCoordinates() {
        // Sampled from foldedFilms.draw() in design/prototipos/orion.html at phase zero.
        val poses = listOf(
            OrionPresencePosture.IDLE to arrayOf(
                floatArrayOf(-98.0094f,70.4979f,42.4466f,45.5233f,80.5079f,-85.4373f),
                floatArrayOf(-61.5718f,-91.4172f,16.2089f,-40.7887f,102.4504f,54.1958f),
                floatArrayOf(-120.9853f,6.2430f,8.1359f,34.4290f,100.2718f,57.5111f),
            ),
            OrionPresencePosture.REVIEW to arrayOf(
                floatArrayOf(-113.1867f,25.6893f,20.5567f,68.7268f,109.4570f,-34.4551f),
                floatArrayOf(-106.7573f,-27.8352f,-16.6987f,-52.4280f,112.6028f,-20.9413f),
                floatArrayOf(-117.5003f,15.3031f,9.5278f,29.7562f,109.1443f,35.8221f),
            ),
        )
        val mesh = OrionFilmMesh()
        for ((posture, sheets) in poses) {
            val motion = OrionFilmMotion(posture)
            motion.advance(0f, posture, 0f, still=true)
            for ((i, xy) in sheets.withIndex()) {
                mesh.project(i,motion)
                for ((j, col) in listOf(9,29,51).withIndex()) {
                    val curve = mesh.strands[j*16]
                    assertEquals(xy[2*j],curve[2*col],.002f)
                    assertEquals(xy[2*j+1],curve[2*col+1],.002f)
                }
            }
        }
    }

    @Test fun triangleStripJoinsDoNotBridgeDifferentFilaments() {
        val mesh = OrionFilmMesh()
        mesh.project(2, OrionFilmMotion(OrionPresencePosture.IDLE))
        val strokes = OrionFilmStrokes(0xff557788.toInt(), -1, 0xffcceeef.toInt())
        val columns = OrionFilmMesh.COLUMNS
        val triangles = strokes.indices
        for (i in 2 until triangles.size) {
            val a = triangles[i-2].toInt()
            val b = triangles[i-1].toInt()
            val c = triangles[i].toInt()
            assertTrue(a >= 0 && c < strokes.colors.size)
            if (a==b || b==c || a==c) continue
            assertEquals(a/(4*columns),b/(4*columns))
            assertEquals(a/(4*columns),c/(4*columns))
        }
        for (scale in listOf(.5f,1.5f,3.4f)) {
            strokes.prepare(mesh,scale)
            for (row in mesh.strands.indices) for (col in 0 until columns) {
                val start = (row*columns+col)*4
                val o = start*2
                val xy = strokes.vertices
                val width = if (row==0 || row==mesh.strands.lastIndex) .89f else .64f
                assertEquals(width+1/scale,hypot(xy[o+6]-xy[o],xy[o+7]-xy[o+1]),.0001f)
                assertEquals(mesh.strands[row][2*col],(xy[o]+xy[o+6])*.5f,.0001f)
                assertEquals(mesh.strands[row][2*col+1],(xy[o+1]+xy[o+7])*.5f,.0001f)
                assertEquals(0, strokes.colors[start] ushr 24)
                assertTrue(strokes.colors[start+1] ushr 24 > 0)
                assertEquals(strokes.colors[start+1], strokes.colors[start+2])
                assertEquals(0, strokes.colors[start+3] ushr 24)
            }
        }
    }
}
