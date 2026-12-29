package com.yanchi.music.data.source

import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** LiveState 的布尔判定口径 */
class LiveStateTest {

    @Test
    fun `ON 为真 OFF ROUND 为假 其它为空`() {
        assertEquals(true, LiveState(LiveRoom.STATUS_ON).isLive)
        assertEquals(false, LiveState(LiveRoom.STATUS_OFF).isLive)
        assertEquals(false, LiveState(LiveRoom.STATUS_ROUND).isLive)
        assertNull(LiveState("").isLive)
        assertNull(LiveState("OTHER").isLive)
    }
}
