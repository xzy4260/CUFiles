package com.cufiles.ui.components

import com.cufiles.theme.CuToastTokens
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.1.67「轻墨」Toast 宿主状态机：排队 / 退场推进 / 动作 / 主动关闭。
 */
class CuToastHostStateTest {

    @Test
    fun `first toast shows immediately and second waits until exit finishes`() = runBlocking {
        val state = CuToastHostState()
        val first = async { state.showToast("第一条") }
        val second = async { state.showToast("第二条", actionLabel = "撤销") }
        yield()

        assertEquals("第一条", state.currentEntry?.message)
        assertEquals(CuToastTokens.ShortDurationMillis, state.currentEntry?.durationMillis)

        val firstId = state.currentEntry!!.id
        state.timeout(firstId)
        assertEquals(CuToastResult.Dismissed, first.await())
        assertNull("退场期间当前条为空，防止高度突缩", state.currentEntry)

        // 退场未播完：第二条仍在队列里。
        yield()
        assertNull(state.currentEntry)

        state.onExitFinished()
        assertEquals("第二条", state.currentEntry?.message)
        assertEquals("撤销", state.currentEntry?.actionLabel)
        assertEquals(CuToastTokens.ActionDurationMillis, state.currentEntry?.durationMillis)

        state.performAction(state.currentEntry!!.id)
        assertEquals(CuToastResult.ActionPerformed, second.await())
        assertNull(state.currentEntry)
        state.onExitFinished()
        assertNull(state.currentEntry)
    }

    @Test
    fun `dismissCurrent completes current and queues new toast during exit`() = runBlocking {
        val state = CuToastHostState()
        val first = async { state.showToast("旧提示") }
        yield()

        state.dismissCurrent()
        assertEquals(CuToastResult.Dismissed, first.await())
        assertNull(state.currentEntry)

        val second = async { state.showToast("再按一次退出") }
        yield()
        assertNull("退场中到达的新提示必须等退场结束", state.currentEntry)

        state.onExitFinished()
        assertEquals("再按一次退出", state.currentEntry?.message)
        state.dismissCurrent()
        assertEquals(CuToastResult.Dismissed, second.await())
        state.onExitFinished()
        assertNull(state.currentEntry)
    }

    @Test
    fun `stale timeout and action ids do not close the current toast`() = runBlocking {
        val state = CuToastHostState()
        val first = async { state.showToast("提示") }
        yield()
        val id = state.currentEntry!!.id

        state.timeout(id + 99)
        state.performAction(id + 99)
        assertEquals("过期的 id 不应关闭当前条", "提示", state.currentEntry?.message)

        state.performAction(id)
        assertEquals(CuToastResult.ActionPerformed, first.await())
        state.onExitFinished()
        assertNull(state.currentEntry)
    }
}
