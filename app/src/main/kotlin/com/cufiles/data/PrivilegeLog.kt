package com.cufiles.data

/**
 * 特权通道的诊断日志。
 *
 * ## 为什么需要它（用户反馈「小概率报错」）
 *
 * 用户对 Shizuku 的原话是「小概率会报错」。这类反馈在**没有日志**时几乎无法处理：
 * 错误是偶发的，用户能提供的信息只有一句界面文案，而通道里至少有六条不同的失败
 * 路径（binder 未连上、binder 中途断开、`newProcess` 抛 `SecurityException`、
 * 远端进程秒退、超时、读流异常）都会收敛成同一句「Shizuku 拒绝执行命令」。
 *
 * 因此每条**通道级**失败都打一条 `Log.w`，带上：通道名、命令摘要、耗时、异常类型。
 * 下一轮拿到用户反馈时，`adb logcat -s CUFilesPrivilege:W` 就能直接定位是哪一条。
 *
 * ## 为什么不直接用 `android.util.Log`
 *
 * 1. **JVM 单测**里 `android.util.Log` 是桩：调用会返回 0、什么也不打印，
 *    也没法断言。这里的 [sink] 可注入，测试就能钉死「失败必须留痕」这条契约。
 * 2. `Log.w` 在超长消息时会截断，需要自己先截断（见 [MAX_MESSAGE_LENGTH]）。
 *
 * 生产环境 [sink] 默认转发给 `android.util.Log`，TAG 固定为 [TAG]。
 */
internal object PrivilegeLog {

    /** logcat 过滤用的单一 tag：`adb logcat -s CUFilesPrivilege:V`。 */
    const val TAG: String = "CUFilesPrivilege"

    /**
     * 单条日志的最大长度。
     *
     * `android.util.Log` 单条上限约 4000 字符（超出会被 logcat 截断并打断行），
     * 留足余量取 512 —— 我们记的是「哪条路径 + 异常类型 + 命令摘要」，不是整条输出。
     */
    const val MAX_MESSAGE_LENGTH: Int = 512

    /** 日志落地目标；单测替换它来捕获。参数是 `(级别, 完整消息)`。 */
    @Volatile
    var sink: (Level, String) -> Unit = ::logToAndroid
        private set

    /** 日志级别。用有限枚举而不是字符串，避免各处拼写不一致。 */
    enum class Level { DEBUG, WARN }

    /** 替换日志落地目标（单测用）。传入 `null` 恢复默认。 */
    internal fun setSinkForTest(replacement: ((Level, String) -> Unit)?) {
        sink = replacement ?: ::logToAndroid
    }

    /** 打一条 WARN。 */
    fun warn(tag: String, message: String) {
        emit(Level.WARN, tag, message, null)
    }

    /** 打一条 WARN，并附带异常的类型与消息（**不**打印堆栈：logcat 里堆栈会盖住相邻日志）。 */
    fun warn(tag: String, message: String, error: Throwable?) {
        emit(Level.WARN, tag, message, error)
    }

    /** 打一条 DEBUG（正常路径的观测点：例如「通道从保存的 binder 重连成功」）。 */
    fun debug(tag: String, message: String) {
        emit(Level.DEBUG, tag, message, null)
    }

    private fun emit(level: Level, tag: String, message: String, error: Throwable?) {
        val suffix = if (error == null) {
            ""
        } else {
            " | ${error::class.java.simpleName}: ${error.message ?: "-"}"
        }
        val line = "[$tag] " + message + suffix
        val clipped = if (line.length <= MAX_MESSAGE_LENGTH) line else line.take(MAX_MESSAGE_LENGTH - 1) + "…"
        try {
            sink(level, clipped)
        } catch (_: Throwable) {
            // 日志本身绝不能成为新的故障源（例如 sink 被单测换成了会抛的实现）。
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

/**
 * 把一条 shell 命令压缩成**可安全进日志**的摘要。
 *
 * 命令里可能含用户文件名（含中文、空格、换行甚至是别人的隐私路径）。
 * 日志只需要「哪一类命令 + 是否很长」，不需要完整内容，因此：
 * - 单行化（换行 → `\\n`）；
 * - 超过 [MAX] 字符就截断并标注原始长度。
 *
 * **不**做参数脱敏之外的语义处理 —— 这条命令本来就是本应用自己拼出来的，
 * 目的是定位问题（例如「`find` 老超时」还是「`test -d` 就失败」）。
 */
internal fun summarizeCommand(command: String, max: Int = 96): String {
    val single = command.replace("\r", "").replace("\n", "\\n")
    return if (single.length <= max) single else single.take(max) + "…(${single.length} chars)"
}
