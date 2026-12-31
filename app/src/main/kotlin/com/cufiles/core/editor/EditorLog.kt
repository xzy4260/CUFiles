package com.cufiles.core.editor

/**
 * 编辑器内核日志（0.1.27 t36）。
 *
 * ## 为什么要有它
 *
 * 验收阻断 N5：「保存」按钮可用，点了**不写盘、零日志、零提示**。
 * 整条保存链没有一处观测点 ⇒ 验收人无法判断卡在哪一层。
 *
 * ## 过滤方式
 *
 * ```
 * adb logcat -s CUFilesEditor:V
 * adb logcat -s CUFilesEditor:V | grep cufiles/editor/save
 * ```
 *
 * ## 纪律
 *
 * - 只记**路径/阶段/结果/原因**，**不记正文**（正文是用户隐私）。
 * - 日志本身绝不能成为新的故障源：sink 抛异常一律吞掉。
 * - 单测可通过 [setSinkForTest] 捕获，断言「保存链每个出口都有日志」。
 */
internal object EditorLog {

    const val TAG: String = "CUFilesEditor"

    /** 日志落地目标；单测替换它来捕获。参数是 `(级别, 完整消息)`。 */
    @Volatile
    var sink: (Level, String) -> Unit = ::logToAndroid
        private set

    enum class Level { DEBUG, WARN }

    fun setSinkForTest(replacement: ((Level, String) -> Unit)?) {
        sink = replacement ?: ::logToAndroid
    }

    fun debug(message: String) = emit(Level.DEBUG, message, null)

    fun warn(message: String, error: Throwable? = null) = emit(Level.WARN, message, error)

    private fun emit(level: Level, message: String, error: Throwable?) {
        val suffix = if (error == null) "" else " | ${error::class.java.simpleName}: ${error.message ?: "-"}"
        val line = "[$TAG] $message$suffix"
        try {
            sink(level, line)
        } catch (_: Throwable) {
            // 日志绝不成为新的故障源
        }
    }

    private fun logToAndroid(level: Level, message: String) {
        try {
            when (level) {
                Level.WARN -> android.util.Log.w(TAG, message)
                Level.DEBUG -> android.util.Log.d(TAG, message)
            }
        } catch (_: Throwable) {
            // JVM 单测环境没有可用的 Log，静默即可。
        }
    }
}
