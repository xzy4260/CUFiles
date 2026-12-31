package com.cufiles.data.remote

import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

/**
 * **原子的取消钩子**（0.1.24 t18，按用户给的契约）。
 *
 * ## 它解决的具体时序问题
 *
 * 一次远端读要分三步：**创建通道 → 注册取消动作 → 开始读**。
 * 而"用户取消"可能在**任何一刻**到达，包括"刚创建通道、还没注册取消动作"那一瞬：
 *
 * ```
 * t0  用户点取消 ⇒ cancel()（此时还没有 action）
 * t1  读操作创建通道 ⇒ bind(disconnect) 注册
 * t2  读操作开始阻塞读 ⇒ **没人会来关它** ⇒ 挂到 socket 自己超时
 * ```
 *
 * ⇒ 用户已经取消，操作还在跑 —— 正是"取消无效"的一种。
 *
 * ## 契约（用户给的示范，逐条落地）
 *
 * | 条 | 行为 |
 * |---|---|
 * | **原子注册** | `bind` 与 `cancel` 对同一个 `AtomicReference` 做 CAS，不会两边都"成功" |
 * | **已取消则立即中止** | 若 `cancel()` 已跑过，`bind` **当场执行**该动作并返回"空 Closeable" |
 * | **返回 `Closeable`** | 可 `use {}`；**函数返回值容易被忘记调用，`Closeable` 至少还有 `use` 这一步** |
 * | **`checkActive()`** | `pullOnce` 的循环**每轮**调它 —— 见下 |
 * | **幂等** | `cancel()` 连调多次只执行一次 |
 *
 * ## 为什么要有 `checkActive()`
 *
 * 取消动作（`channel.disconnect()`）能让**阻塞读**停下来，但**不能**让
 * "已经在内存里、还没写出去的那一段"停止。
 * ⇒ 在**拷贝循环**里每轮 `checkActive()`，才能在"下一个块"开始前就退出，
 * 而不是等下一个 `read()` 报 `Pipe closed` —— 那会把"用户取消"错报成远端故障。
 */
internal interface AbortHook {

    /** 已取消则抛 [OperationAborted]（拷贝循环每轮调）。 */
    fun checkActive()

    /**
     * 注册取消动作。
     *
     * @param abort 取消时执行（通常是 `channel.disconnect()`）。要求幂等、不抛。
     * @return 用于注销的 [Closeable]；**已取消时返回一个什么都不做的**（动作已执行过）。
     */
    fun bind(abort: () -> Unit): Closeable

    /** 是否已取消。 */
    val isCancelled: Boolean
}

/**
 * "用户取消"的**专用异常**。
 *
 * ## 为什么必须与 `IOException` 分开
 *
 * 用户取消时会 `channel.disconnect()` ⇒ 正在读的那一端会抛
 * `IOException: Pipe closed`。若不加区分，**取消会被当成远端故障** ——
 * 正是用户第 5 条约束禁的那种（"正常收尾…不弹连接故障"）。
 *
 * ⇒ `AbortHook.checkActive()` 抛**这个**；分类器看到它就归 `Cancelled`，
 * **不看底层是不是 `Pipe closed`**。
 *
 * 它是 `CancellationException` 的子类 —— 这样**协程取消语义自动对齐**
 * （结构化并发不把它当普通失败，`runCatching` 也不会吞掉它）。
 */
internal class OperationAborted(message: String = "操作已取消") :
    kotlinx.coroutines.CancellationException(message)

/** [AbortHook] 的唯一实现。 */
internal class AtomicAbortHook : AbortHook {

    private val action = AtomicReference<(() -> Unit)?>(null)

    @Volatile
    override var isCancelled: Boolean = false
        private set

    override fun checkActive() {
        if (isCancelled) throw OperationAborted()
    }

    override fun bind(abort: () -> Unit): Closeable {
        if (isCancelled) {
            // 取消先到：立即执行，避免"创建了通道但没人关"。
            runCatching { abort() }
            return Closeable { /* 已执行过 */ }
        }
        action.set(abort)
        // 二次检查：`cancel()` 可能恰好在 set 之后、返回之前跑过 ——
        // 那时它已取走并执行了我们的动作，这里只需按"已取消"返回空 Closeable。
        if (isCancelled) {
            val pending = action.getAndSet(null)
            runCatching { pending?.invoke() }
            return Closeable { }
        }
        return Closeable { action.compareAndSet(abort, null) }
    }

    /** 触发取消：执行已注册的动作（若有），并**从此记住已取消**。幂等。 */
    fun cancel() {
        isCancelled = true
        val pending = action.getAndSet(null)
        runCatching { pending?.invoke() }
    }
}
