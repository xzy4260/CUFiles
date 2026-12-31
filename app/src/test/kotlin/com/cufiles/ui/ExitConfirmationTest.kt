package com.cufiles.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「再按一次退出」状态机测试（1.4.0 用户第 ④ 条）。
 *
 * 用户原话：「返回至顶层时提示**再按一次退出程序**（而不是回到初始页）」。
 *
 * ## 为什么这条必须有单测
 *
 * 手点验证最难稳定覆盖的恰好是**时间**这两档：
 * - 两次按得**太快**（< 2s）→ 必须真退出；
 * - 中间隔了**很久**（> 2s）→ 必须重新提示，而不是"上一次的提示还算数"。
 *
 * 加上"时间倒流"（墙钟被拨、或调用方误传 `currentTimeMillis`）这一档：
 * `now - last` 会是**负数**，若实现写成 `if (now - last < windowMs)` 就会把
 * 倒流误判成"紧接着的第二次" → 用户按一下返回，应用直接消失。
 * 本测试把这条钉成显式断言。
 */
class ExitConfirmationTest {

    @Test
    fun `first press only prompts`() {
        val exit = ExitConfirmation()
        assertEquals(ExitOutcome.PROMPT, exit.press(1_000L))
        assertTrue(exit.isPending)
    }

    @Test
    fun `second press within the window exits`() {
        val exit = ExitConfirmation(windowMs = 2_000L)
        assertEquals(ExitOutcome.PROMPT, exit.press(1_000L))
        assertEquals(ExitOutcome.EXIT, exit.press(2_500L))
        assertFalse("确认退出后水位必须清掉", exit.isPending)
    }

    @Test
    fun `press exactly on the window boundary still exits`() {
        val exit = ExitConfirmation(windowMs = 2_000L)
        exit.press(1_000L)
        assertEquals(ExitOutcome.EXIT, exit.press(3_000L))
    }

    @Test
    fun `press after the window prompts again`() {
        val exit = ExitConfirmation(windowMs = 2_000L)
        assertEquals(ExitOutcome.PROMPT, exit.press(1_000L))
        assertEquals("隔了 3 秒，必须重新提示", ExitOutcome.PROMPT, exit.press(4_000L))
        // 新的水位从这一次算起：再过 1 秒按 = 确认退出。
        assertEquals(ExitOutcome.EXIT, exit.press(5_000L))
    }

    @Test
    fun `clock going backwards never counts as a confirmation`() {
        // 调用方若误用墙钟（可被用户拨动 / 网络对时回拨），`now - last` 会是负数。
        // 这条必须**提示**而不是退出 —— 否则一次时间回拨就让返回键变成"一键自杀"。
        val exit = ExitConfirmation(windowMs = 2_000L)
        assertEquals(ExitOutcome.PROMPT, exit.press(10_000L))
        assertEquals(ExitOutcome.PROMPT, exit.press(9_000L))
        assertEquals(ExitOutcome.PROMPT, exit.press(8_000L))
    }

    @Test
    fun `reset clears a pending confirmation`() {
        val exit = ExitConfirmation()
        exit.press(1_000L)
        exit.reset()
        assertFalse(exit.isPending)
        assertEquals("复位后第一下必须重新提示", ExitOutcome.PROMPT, exit.press(1_100L))
    }

    @Test
    fun `three presses exit on the second and start over on the third`() {
        val exit = ExitConfirmation(windowMs = 2_000L)
        assertEquals(ExitOutcome.PROMPT, exit.press(0L))
        assertEquals(ExitOutcome.EXIT, exit.press(1_000L))
        // 退出被系统拦下（例如前台服务）时水位已清：下一次按下重新提示。
        assertEquals(ExitOutcome.PROMPT, exit.press(1_100L))
    }

    @Test
    fun `default window matches the platform convention`() {
        assertEquals(2_000L, ExitConfirmation.DEFAULT_WINDOW_MS)
        // 1.9 秒 → 退出；2.1 秒 → 重新提示。
        val fast = ExitConfirmation()
        fast.press(0L)
        assertEquals(ExitOutcome.EXIT, fast.press(1_900L))
        val slow = ExitConfirmation()
        slow.press(0L)
        assertEquals(ExitOutcome.PROMPT, slow.press(2_100L))
    }
}
