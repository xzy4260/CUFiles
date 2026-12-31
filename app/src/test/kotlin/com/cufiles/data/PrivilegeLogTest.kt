package com.cufiles.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 特权通道诊断日志的测试。
 *
 * ## 为什么这些断言值得写
 *
 * 用户对 Shizuku 的原话是「小概率会报错」。这类偶发问题在**没有日志**时无法定位：
 * 六条不同的失败路径都会收敛成同一句「Shizuku 拒绝执行命令」。契约是
 * 「**每条通道级失败都必须留痕，且痕迹里带得上定位所需的最小信息**」——
 * 它本身就是可被测的：把 [PrivilegeLog.sink] 换成捕获器，逐个触发路径断言。
 *
 * 日志内容不追求完整（完整命令可能含用户隐私路径），只要求：
 * - 通道名（`[Shizuku]` / `[Dhizuku]` / `[Root]`）在开头；
 * - 有异常类型（`SecurityException` 还是 `RemoteException` 决定用户该做什么）；
 * - 有命令摘要（定位「是 `find` 超时还是 `test -d` 就失败」）；
 * - 单条不超长（`android.util.Log` 会截断超长消息）。
 */
class PrivilegeLogTest {

    private val captured = ArrayList<String>()

    @After
    fun restoreSink() {
        PrivilegeLog.setSinkForTest(null)
        captured.clear()
    }

    private fun capture(): List<String> {
        PrivilegeLog.setSinkForTest { _, message -> captured.add(message) }
        return captured
    }

    @Test
    fun `warn records the channel tag and the exception type`() {
        capture()
        PrivilegeLog.warn("Shizuku", "newProcess 失败", IllegalStateException("binder haven't been received"))

        assertEquals(1, captured.size)
        val line = captured.single()
        assertTrue("缺少通道名：$line", line.startsWith("[Shizuku] "))
        assertTrue("缺少原因：$line", line.contains("newProcess 失败"))
        assertTrue(
            "必须带异常类型（决定用户该去授权还是该重试）：$line",
            line.contains("IllegalStateException"),
        )
    }

    @Test
    fun `message is clipped so that logcat does not truncate it mid line`() {
        capture()
        PrivilegeLog.warn("Dhizuku", "x".repeat(PrivilegeLog.MAX_MESSAGE_LENGTH * 2))

        val line = captured.single()
        assertTrue(
            "单条日志不能超过 ${PrivilegeLog.MAX_MESSAGE_LENGTH} 字符，实际 ${line.length}",
            line.length <= PrivilegeLog.MAX_MESSAGE_LENGTH,
        )
        assertTrue("截断要有明确标记：$line", line.endsWith("…"))
    }

    @Test
    fun `a throwing sink never breaks the caller`() {
        PrivilegeLog.setSinkForTest { _, _ -> throw IllegalStateException("logcat 挂了") }
        // 不抛就是通过：日志本身绝不能成为新的故障源。
        PrivilegeLog.warn("Root", "su 探测失败", SecurityException("denied"))
    }

    @Test
    fun `debug level is separable from warn`() {
        val levels = ArrayList<PrivilegeLog.Level>()
        PrivilegeLog.setSinkForTest { level, _ -> levels.add(level) }
        PrivilegeLog.warn("Shizuku", "失败")
        PrivilegeLog.debug("Shizuku", "重连成功")
        assertEquals(listOf(PrivilegeLog.Level.WARN, PrivilegeLog.Level.DEBUG), levels)
    }

    // ---------------------------------------------------------------------
    // 命令摘要
    // ---------------------------------------------------------------------

    @Test
    fun `command summary keeps short commands verbatim`() {
        assertEquals(
            "test -d '/storage/emulated/0' || exit 4",
            summarizeCommand("test -d '/storage/emulated/0' || exit 4"),
        )
    }

    @Test
    fun `command summary collapses newlines so one log line stays one line`() {
        val summary = summarizeCommand("find '/a'\n-printf '%f\\0'")
        assertTrue("换行必须单行化：$summary", !summary.contains('\n'))
        assertTrue("应保留原文可读性：$summary", summary.contains("find '/a'"))
    }

    @Test
    fun `command summary truncates long commands and reports the real length`() {
        val command = "toybox find '/storage/emulated/0/AAAA' " + "-name x ".repeat(40)
        val summary = summarizeCommand(command, max = 32)
        assertTrue("摘要不能超过上限：$summary", summary.length < command.length)
        assertTrue("要标出原始长度，便于判断是不是「命令太长」：$summary", summary.contains("chars)"))
        assertTrue("原文很长时摘要本身也不能超出合理范围", summary.length <= 32 + "…(9999 chars)".length)
    }
}
