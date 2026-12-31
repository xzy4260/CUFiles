package com.cufiles.data

import kotlinx.coroutines.CancellationException

import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 远端 / 本地进程的**最小抽象**：ShellTransport 的三条通道都只需要这几件事。
 *
 * 为什么要有这层：`java.lang.Process`（Root 的本地 su）、Shizuku 的
 * `moe.shizuku.server.IRemoteProcess`、Dhizuku 的 `DhizukuRemoteProcess`
 * 三者的「等退出 / 取退出码」**语义并不一致** —— 尤其是 Dhizuku 那个包装类，
 * `waitFor()` 返回 `true` 根本不能保证进程退出了（见 [RemoteExit]）。
 * 把差异收敛到三个适配器里，等待逻辑只写一份、只测一份。
 */
internal interface RemoteProcessHandle {

    /** 通道名（`"Shizuku"` / `"Dhizuku"` / `"Root"`），只用于错误信息。 */
    val channel: String

    /**
     * 等最多 [timeoutMs] 毫秒。
     *
     * 返回 `true` 表示**声称**进程已退出 —— 但调用方绝不能直接相信它，
     * 必须再用 [exitCode] 确认（Dhizuku 的包装类在 binder 已死时也返回 `true`）。
     * 返回 `false` 表示等待超时。
     */
    fun awaitExitClaim(timeoutMs: Long): Boolean

    /**
     * 取退出码。**进程尚未退出时必须抛异常**（这是「已退出」的唯一可信判据）。
     *
     * 各实现的抛法不同：
     * - `java.lang.Process` / Shizuku AIDL：`IllegalThreadStateException("process hasn't exited")`；
     * - Dhizuku 包装类在 binder 已死时：`IllegalStateException("remote process has died")`；
     * - Dhizuku 包装类在远端异常时：`RuntimeException(RemoteException)`。
     */
    fun exitCode(): Int

    /** 进程是否还在跑（仅用于超时后的原因说明）。 */
    fun isAlive(): Boolean

    /** 强杀进程。 */
    fun kill()
}

/** Shizuku 的 `IRemoteProcess`（官方 AIDL 契约）适配。 */
internal class ShizukuRemoteHandle(
    private val process: moe.shizuku.server.IRemoteProcess,
) : RemoteProcessHandle {

    override val channel: String get() = "Shizuku"

    // AIDL 签名是 `waitForTimeout(long, String)`：第二个参数是**单位名**字符串，
    // 由服务端自己 `TimeUnit.valueOf(...)` 解析（不是 TimeUnit 对象）。
    override fun awaitExitClaim(timeoutMs: Long): Boolean =
        process.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS.toString())

    override fun exitCode(): Int = process.exitValue()

    override fun isAlive(): Boolean = process.alive()

    override fun kill() = process.destroy()
}

/**
 * Dhizuku 的 `DhizukuRemoteProcess` 适配。
 *
 * 注意它其实**是** `java.lang.Process` 的子类（`javap` 确认：
 * `public class com.rosan.dhizuku.api.DhizukuRemoteProcess extends java.lang.Process`），
 * 所以 `waitFor(long, TimeUnit)` 是存在的 —— 但那个方法有两个致命的"假 true"：
 *
 * ```java
 * public boolean waitFor(long timeout, TimeUnit unit) {
 *     IRemoteProcess remote = remoteOrNull();
 *     if (remote == null) return true;                       // ← 进程根本没跑，却报"已退出"
 *     try {
 *         return remote.waitForTimeout(timeout, unit.toString());
 *     } catch (RemoteException e) {
 *         return true;                                       // ← binder 断了，也报"已退出"
 *     }
 * }
 * ```
 *
 * 反编译自 Dhizuku-API 2.8.0（`DhizukuRemoteProcess.class` 字节码），
 * 因此本适配器只把它的返回值当"建议"，真伪一律由 [exitCode] 判定。
 */
internal class DhizukuRemoteHandle(
    private val process: com.rosan.dhizuku.api.DhizukuRemoteProcess,
) : RemoteProcessHandle {

    override val channel: String get() = "Dhizuku"

    override fun awaitExitClaim(timeoutMs: Long): Boolean =
        process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)

    override fun exitCode(): Int = process.exitValue()

    override fun isAlive(): Boolean = process.isAlive()

    override fun kill() = process.destroy()
}

/** 本地 `su` 进程适配（Root 通道）。 */
internal class LocalProcessHandle(
    private val process: Process,
) : RemoteProcessHandle {

    override val channel: String get() = "Root"

    override fun awaitExitClaim(timeoutMs: Long): Boolean =
        process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)

    override fun exitCode(): Int = process.exitValue()

    override fun isAlive(): Boolean = process.isAlive

    override fun kill() {
        process.destroyForcibly()
    }
}

/**
 * 「等到进程退出并拿到退出码」的**唯一**实现。
 *
 * ## 用户看到的那个 bug 是怎么来的
 *
 * 用户反馈：`Dhizuku 通道不可用：Dhizuku远端进程等待失败: process hasn't exited`。
 *
 * `process hasn't exited` 是 `java.lang.Process.exitValue()` 的
 * `IllegalThreadStateException` 的原始消息 —— 只可能来自「进程没退出就取退出码」。
 * 旧代码正是这么写的：
 *
 * ```kotlin
 * val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
 * if (!finished) { process.destroy(); throw ShellException("Dhizuku 命令超时…") }
 * reader.join(1_000)
 * return ShellResult(process.exitValue(), output)      // ← 这里
 * ```
 *
 * 而 Dhizuku 的 `waitFor` **在 binder 已死 / RemoteException 时也返回 true**
 * （见 [DhizukuRemoteHandle]），于是 `finished == true` 时进程照样没退出，
 * 下一行 `exitValue()` 立刻抛。另一种同样成立的路径是：Dhizuku 服务端实现
 * 不吞 `IllegalThreadStateException`，让它经 binder 透传给客户端，于是
 * `waitFor(...)` 自己就抛 `RuntimeException("process hasn't exited")`。
 *
 * **诚实的边界**：上面两条是「`DhizukuRemoteProcess` 的字节码 +
 * 客户端 `exitValue()` 的消息来源」推导出的、与报错文本完全吻合的两条路径；
 * 但哪一条是真机上实际发生的，**本机无法确认** —— 真实 Dhizuku 通道要求
 * Device Owner，而 `dpm set-device-owner` 会清空设备数据，本轮未执行
 * （见 docs/PRIVILEGED-GRANTS.md §7）。因此修法**对两条路径同时成立**：
 * 无论 `waitFor` 是撒谎还是抛异常，都不会再产生那句报错。
 *
 * ## 现在的三条硬规则
 *
 * 1. `waitFor` 的返回值只是**建议**；`exitValue()` 能成功才是唯一判据。
 * 2. 「还没退出」的异常（`IllegalThreadStateException`、消息含 `hasn't exited`）
 *    一律当作"继续等"，绝不冒泡成通道故障。
 * 3. 等到超时就 `destroy()` + **抛超时异常**，**绝不再调 `exitValue()`** ——
 *    那正是当初那句 `process hasn't exited` 的来源。
 */
internal object RemoteExit {

    /**
     * `waitFor` 声称已退出、`exitValue` 却不认时，两次确认之间的间隔。
     *
     * 必须有这个 sleep：Dhizuku 包装类在 binder 已死时 `waitFor` **立刻**返回
     * `true`，没有间隔的话就是一个跑满 deadline 的 100% CPU 忙等。
     */
    private const val CONFIRM_POLL_MS: Long = 20

    /**
     * 单次阻塞等待的**时间片**（1.7.2 新增）。
     *
     * ## 为什么不能把整个 timeout 一次性交给 `awaitExitClaim`
     *
     * 1.7.2 把树统计的硬超时从 6s 提到 **180s**（时间预算取消，见
     * `TreeCommands.DEFAULT_TIMEOUT_SECONDS`）。如果照旧把 180s 整块交给
     * `process.waitFor(180s)`，那么**用户在统计期间滚走、行的协程被取消**时，
     * 这条命令依然会在后台跑满三分钟 —— 每次滚动都留下一个 `find` 进程。
     *
     * 切成 100ms 的时间片后，每一片回来都做两件事：
     * 1. 复核进程是否已退出（原有逻辑，不变）；
     * 2. **检查调用方协程是否已被取消**（[cancelled]），是就 `kill()` 掉进程再抛
     *    `CancellationException`。
     *
     * 100ms 是"取消响应"与"切片开销"的折中：一次 `waitFor(100ms)` 是一次系统调用，
     * 180s 的命令最多 1800 次 —— 与 `find` 本身的几十万次 `stat` 相比可忽略。
     */
    private const val WAIT_SLICE_MS: Long = 100

    /**
     * 等到 [handle] 真的退出并返回退出码。
     *
     * @param cancelled 每次时间片回来时问一次"调用方还要不要这个结果"；
     *   `true` ⇒ 杀进程并抛 [kotlinx.coroutines.CancellationException]。
     *   缺省 `{ false }`（不关心取消：单测与探活路径用它）。
     * @throws ShellException 等待超时（已请求终止进程）、通道中断、或进程已消失
     *   导致退出码不可得。**任何情况下都不会把 `process hasn't exited` 原样抛给上层。**
     */
    fun awaitExit(
        handle: RemoteProcessHandle,
        timeoutMs: Long,
        cancelled: () -> Boolean = { false },
    ): Int {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            // 先看一次：可能在我们进这个函数之前就已经退出了（无需 waitFor 往返）。
            when (val probe = probeExit(handle)) {
                is ExitProbe.Exited -> return probe.code
                is ExitProbe.Gone -> throw goneException(handle, probe.reason)
                ExitProbe.NotYet -> Unit
            }

            // 取消优先于继续等：调用方已经不要这个结果了（行滚走了 / 换了目录）。
            if (cancelled()) {
                runCatching { handle.kill() }
                throw CancellationException("${handle.channel} 命令因调用方取消而终止")
            }

            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) break

            // awaitExitClaim 的契约是「阻塞到超时或退出」。真的阻塞了的话，
            // 回来时 remainingMs 已经 ≤ 0，下一轮循环就 break，不会走到下面的 sleep。
            // 但 Dhizuku 在 binder 已死时会**立刻**返回 true，那种情况下不 sleep
            // 就是一个跑满 deadline 的 100% CPU 忙等。
            //
            // 1.7.2：整块等待切成 [WAIT_SLICE_MS] 的时间片，理由见该常量。
            handle.awaitClaimOrFalse(minOf(remainingMs, WAIT_SLICE_MS))

            when (val probe = probeExit(handle)) {
                is ExitProbe.Exited -> return probe.code
                is ExitProbe.Gone -> throw goneException(handle, probe.reason)
                ExitProbe.NotYet -> Unit
            }

            val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (left <= 0) break
            sleepQuietly(minOf(CONFIRM_POLL_MS, left))
        }

        // 超时：先记录存活状态，再杀，再抛。**这条路径绝不调用 exitCode()。**
        val alive = runCatching { handle.isAlive() }.getOrDefault(false)
        runCatching { handle.kill() }
        throw ShellException(
            "${handle.channel} 命令超时（${timeoutMs}ms）：" +
                if (alive) "远端进程仍在运行，已请求终止" else "远端进程未退出，已请求终止",
        )
    }

    private fun goneException(handle: RemoteProcessHandle, reason: String): ShellException =
        ShellException("${handle.channel} 远端进程已消失，无法取得退出码：$reason")

    /**
     * 调一次 [RemoteProcessHandle.awaitExitClaim]，并把所有「还没退出」的异常吞成 `false`。
     *
     * 返回值**只作参考**：调用方紧接着一定会用 `exitCode()` 复核，所以这里
     * 无论是真的超时、还是实现用异常表达"还没退出"，处理方式完全一样。
     */
    private fun RemoteProcessHandle.awaitClaimOrFalse(timeoutMs: Long): Boolean = try {
        awaitExitClaim(timeoutMs)
    } catch (_: IllegalThreadStateException) {
        // 有的实现直接用 ITSE 表达"还没退出"。
        false
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw ShellException("$channel 命令等待被中断")
    } catch (e: Exception) {
        if (isNotExited(e)) {
            false
        } else {
            throw ShellException("$channel 远端进程等待失败：${e.message ?: e::class.java.simpleName}")
        }
    }

    private fun probeExit(handle: RemoteProcessHandle): ExitProbe = try {
        ExitProbe.Exited(handle.exitCode())
    } catch (_: IllegalThreadStateException) {
        ExitProbe.NotYet
    } catch (e: IllegalStateException) {
        // Dhizuku 包装类在 binder 已死时抛的就是这个（"remote process has died"）。
        ExitProbe.Gone(e.message ?: "远端进程已消失")
    } catch (e: Exception) {
        if (isNotExited(e)) ExitProbe.NotYet else ExitProbe.Gone(e.message ?: e::class.java.simpleName)
    }

    /**
     * 判断一个异常是不是「进程还没退出」而不是「通道坏了」。
     *
     * 消息口径：`java.lang.Process.exitValue()` 抛
     * `IllegalThreadStateException("process hasn't exited")`；不同实现措辞略有差异。
     */
    private fun isNotExited(e: Throwable): Boolean {
        val message = e.message?.lowercase() ?: return false
        return message.contains("hasn't exited") ||
            message.contains("has not exited") ||
            message.contains("has not yet exited") ||
            message.contains("no exit status")
    }

    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** 一次退出探测的结果。 */
    private sealed interface ExitProbe {
        /** 已退出，拿到退出码。 */
        data class Exited(val code: Int) : ExitProbe

        /** 还没退出（正常的等待中状态）。 */
        data object NotYet : ExitProbe

        /** 进程已消失（binder 断开 / 被系统回收），退出码不可得。 */
        data class Gone(val reason: String) : ExitProbe
    }
}

/**
 * 「跑一条远端命令」的完整流程：开流 → 起读线程 → 等退出 → 收尾。
 *
 * 把这段抽出来是为了**可测**：读线程阻塞、`waitFor` 撒谎、超时这三类问题
 * 都能用假进程在 JVM 单测里精确复现，不需要真机（Dhizuku 尤其需要 Device Owner，
 * 本机根本无法端到端验证 —— 见 docs/PRIVILEGED-GRANTS.md §7）。
 */
internal object RemoteCommand {

    /**
     * 进程退出后，读流线程最多再等这么久。
     *
     * **它阻塞不影响退出码**：旧代码是 `reader.join(1_000)` 之后才去取退出码，
     * 于是"读流慢"与"进程没退出"两件事被混在同一句异常里。现在的顺序是
     * 「先确认退出码，再尽力收尾」，读不完就关流放掉它。
     */
    const val DEFAULT_DRAIN_TIMEOUT_MS: Long = 1_000

    fun run(
        handle: RemoteProcessHandle,
        timeoutMs: Long,
        drainTimeoutMs: Long = DEFAULT_DRAIN_TIMEOUT_MS,
        /**
         * 调用方是否已取消（1.7.2）。
         *
         * 树统计的硬超时从 6s 提到 180s（时间预算取消），于是"用户滚走 → 行被回收
         * → 协程取消"这条路径**必须**能真的杀掉那条命令，否则每次滚动都会在后台
         * 留一个跑满三分钟的 `find`。缺省 `{ false }`（探活 / 单测用）。
         */
        cancelled: () -> Boolean = { false },
        openStream: () -> InputStream,
    ): ShellResult {
        // 读与写必须并发：只读 stdout 而不读 stderr 会把远端进程卡死在 write() 上，
        // 表现为"列目录一直转圈"（各通道的实现已把 stderr 合并进 stdout，
        // 这里仍然要并发读，避免输出超过管道缓冲区时死锁）。
        val stream: InputStream = try {
            openStream()
        } catch (e: Exception) {
            throw ShellException(
                "${handle.channel} 无法读取命令输出：${e.message ?: e::class.java.simpleName}",
            )
        }

        val output = StringBuilder()
        val reader = Thread {
            try {
                // 用 InputStreamReader 而不是逐块 String(bytes)：多字节 UTF-8 字符
                // 可能被块边界切开，逐块解码会产生乱码（文件名里中文很常见）。
                InputStreamReader(stream, Charsets.UTF_8).use { input ->
                    val buffer = CharArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) synchronized(output) { output.append(buffer, 0, read) }
                    }
                }
            } catch (_: Exception) {
                // 进程被 destroy / 流被关闭时读会抛，属正常收尾。
            }
        }.apply { isDaemon = true; start() }

        val exitCode = try {
            RemoteExit.awaitExit(handle, timeoutMs, cancelled)
        } catch (e: Throwable) {
            // 超时或通道故障：关掉流，让阻塞在 read() 的线程能退出，再原样抛出。
            closeQuietly(stream)
            throw e
        }

        // 进程确实退出了。给它一点时间把剩余输出读完；读不完就关流，绝不让
        // "读流没结束"影响退出码（旧代码正是在这里之后又调 exitValue 才炸的）。
        if (!joinQuietly(reader, drainTimeoutMs)) {
            closeQuietly(stream)
            joinQuietly(reader, drainTimeoutMs)
        }

        return ShellResult(exitCode, synchronized(output) { output.toString() })
    }

    private fun joinQuietly(thread: Thread, timeoutMs: Long): Boolean = try {
        thread.join(timeoutMs)
        !thread.isAlive
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private fun closeQuietly(stream: InputStream) {
        try {
            stream.close()
        } catch (_: Exception) {
            // 已经关了就算了。
        }
    }
}
