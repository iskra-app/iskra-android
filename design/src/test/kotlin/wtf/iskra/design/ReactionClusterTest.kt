package wtf.iskra.design

import kotlin.test.Test
import kotlin.test.assertEquals

class ReactionClusterTest {
    @Test
    fun aRunStartsFromTheCornerOfItsSide() {
        assertEquals(4, reactionRunStart(isOwn = true, width = 100, run = 30, inset = 4))
        assertEquals(66, reactionRunStart(isOwn = false, width = 100, run = 30, inset = 4))
    }

    @Test
    fun aLongRunGoesPastTheFarEdge() {
        assertEquals(-50, reactionRunStart(isOwn = true, width = 100, run = 150, inset = 4))
        assertEquals(0, reactionRunStart(isOwn = false, width = 100, run = 150, inset = 4))
    }

}
