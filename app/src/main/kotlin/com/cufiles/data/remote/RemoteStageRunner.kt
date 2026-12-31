package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一次阶段的结局。
 *
 * 只有两种 —— 「做完了（成功或失败，由 [Done.value] 自己表达）」与「超时了」。
 * **没有「被取消」这一档**：用户取消（连点另一条存储 / 离开页面）不是一次结局，
 * 它是**调用方协程自己被取消**，因此以 `CancellationException` 原样向上冒泡，
 * 不在这里被翻译成任何业务结果（否则"取消"会变成一条错误提示）。
 */
internal sealed interface StageOutcome<out T> {
    data class Done<T>(val value: T) : StageOutcome<T>
    data object TimedOut : StageOutcome<Nothing>
}

/**
 * 给"网络存储链路上的一段"套上**真的能停住转圈**的超时。
 *
 * ## 为什么不能用 `withTimeout { client.connect() }`（这一条是本轮最关键的技术结论）
 *
 * 六个协议客户端都在**阻塞式 socket** 上工作（commons-net / JSch / smbj /
 * `HttpURLConnection`）。`withTimeout` 的实现是"给子协程打一个取消标记，
 * 等它自己走到下一个挂起点"—— 而 `socket.read()` **不是挂起点**。
 *
 * 于是 `withTimeout` 的真实行为是：
 *
 * ```
 * t=0     发起 connect()
 * t=10s   预算到，job 被标记 cancel
 * t=?     阻塞读仍在 IO 线程里跑（还没返回）
 * t=45s   socket 自己报错/超时返回 → 协程这才走到挂起点 → withTimeout 抛出
 * ```
 *
 * 也就是说：**`withTimeout` 只保证"最终会失败"，不保证"到点就失败"**。
 * 而用户看到的是转圈 —— 他要的是到点就停。
 *
 * ## 这个实现做的是「把阻塞任务放到**不受超时管辖**的 scope 里，只对 `await()` 计时」
 *
 * ```
 * DETACHED_SCOPE.async { client.connect() }      ← 阻塞任务在这里跑，谁也别管它
 * withTimeoutOrNull(budget) { deferred.await() }  ← 只对"等"计时（await 是可取消挂起点）
 * ```
 *
 * `await()` 是**可取消的挂起点**，所以 [withTimeoutOrNull] 到点能立刻返回 `null`，
 * 界面上的转圈在这一刻结束。真相是：
 *
 * - **响应性**由这里保证（到点必返回）；
 * - **底层资源的回收**由 [abandon] 保证 —— 调用方必须在这里
 *   `client.close()` / `disconnect()`，把 socket 关掉，被抛弃的线程随后自己退出。
 *
 * 这两件事**必须成对**：只做前者会泄漏线程与 socket（每个超时漏一个），
 * 只做后者则要等阻塞调用自己返回（转圈不停）。
 *
 * ## ⚠️ 收尾本身可能是阻塞的（第二轮实测发现的坑）
 *
 * `client.close()` **不是**"只是关个 fd"：FTP 的 `close()` 先 `logout()`
 * （发 `QUIT` 并**读应答** —— 又是一次 socket 读），SMB 的要等后台线程，
 * SSH 的要发 `SSH_MSG_DISCONNECT`。也就是说：**在超时那一刻同步调 close，
 * 很可能在同一个半死 socket 上再挂一次**，而且这次是在**调用方协程**里 ——
 * 于是"超时"刚救回来的转圈，被收尾又拖回去。
 *
 * 所以 [abandon] **不在调用方等**：它被丢到同一个 [DetachedStages] scope 里执行，
 * 调用方立刻返回。代价是"关掉的那一刻"不确定，因此：
 * - 六个客户端都把 `config.connectTimeoutMs` 设成了 socket 读超时
 *   （`FtpRemoteClient.kt:100` / `WebDavRemoteClient.kt:514` / …），
 *   被抛弃的读**一定**会在那之后自己返回；
 * - 于是被抛弃的线程与 socket 的生命周期是 **≤ connectTimeout**，不是无限。
 *
 * ## 为什么是 `SupervisorJob` 的进程级 scope（而不是 `coroutineScope { }`）
 *
 * `coroutineScope { }` 会**等所有子任务结束**才返回。被超时抛弃的那个阻塞任务
 * 仍然在里面跑 ⇒ `coroutineScope` 仍然要等它 ⇒ 整个设计失效（和 `withTimeout`
 * 一样慢）。因此阻塞任务必须跑在**一个不会把它的生命周期带回调用方**的 scope 里。
 *
 * 代价与边界（如实记录）：
 * - 超时后那个线程会**继续占用**直到 socket 自己出错。它的上界由各协议客户端
 *   自己的读超时保证（六个客户端都把 `config.connectTimeoutMs` 设成了 socket
 *   读超时，见 `FtpRemoteClient.kt:100` / `WebDavRemoteClient.kt:514` 等）；
 * - 因此**先调 [abandon] 关 socket** 不只是一条优化：它让那个线程**立刻**退出。
 *
 * @param stage 阶段（只用于日志与失败文案）。
 * @param id 配置 id（日志里区分多条存储）。
 * @param detail 日志附加信息（地址 / 路径）。
 * @param budgetMs 预算（取值理由见 [RemoteTimeouts]）。
 * @param abandon 超时的**唯一**收尾动作：关掉 socket / 断开连接。
 *   必须幂等、必须不抛（这里已经 `runCatching`，但实现方仍应自己保证）。
 * @param block 真正的工作（通常是某个客户端的 `connect` / `list`）。
 * @return [StageOutcome.Done]（含失败结果）或 [StageOutcome.TimedOut]。
 * @throws CancellationException 调用方被取消时原样抛出（取消不是失败）。
 */
internal suspend fun <T> runStage(
    stage: RemoteStage,
    id: String,
    detail: String,
    budgetMs: Long,
    abandon: () -> Unit,
    block: suspend () -> T,
): StageOutcome<T> {
    val startedAt = RemoteStageLog.begin(stage, id, detail, budgetMs)
    val deferred: Deferred<Result<T>> = DetachedStages.scope.async {
        // 包成 Result：block 内部的异常要能穿过 async 的边界回到调用方，
        // 而不是变成"未观察的异常"（那会在 logcat 里刷一条没人处理的崩溃）。
        runCatching { block() }
    }
    val awaited: Result<T>? = try {
        withTimeoutOrNull(budgetMs) { deferred.await() }
    } catch (e: CancellationException) {
        // 用户取消：不是失败。收尾（关 socket）仍然要做，否则线程留到天荒地老。
        // 但收尾**不能在这里等**（见类注释里"收尾本身可能是阻塞的"那一节）。
        deferred.cancel()
        abandonLater(abandon)
        RemoteStageLog.cancelled(stage, id, startedAt)
        throw e
    }
    if (awaited == null) {
        deferred.cancel()
        abandonLater(abandon)
        RemoteStageLog.fail(stage, id, "超过 ${budgetMs}ms 预算（已放弃等待并关闭连接）", startedAt, timedOut = true)
        return StageOutcome.TimedOut
    }
    return StageOutcome.Done(
        awaited.getOrElse { error ->
            // block 抛了（客户端契约上不该抛，但真抛了也别吞）：记下来再抛给调用方。
            RemoteStageLog.fail(stage, id, error.userMessageOrName(), startedAt, timedOut = false)
            throw error
        },
    )
}

/**
 * 把一次**收尾动作**丢到独立 scope 里执行，**不等它**（见 [runStage] 的类注释）。
 *
 * 用于所有"清理一个可能半死的连接"的地方：`client.close()` / `disconnect()`。
 * 语义是"尽力而为地关，但我这一帧必须返回"。
 *
 * `SupervisorJob` 保证这里抛异常不会连带取消别的清理任务。
 */
internal fun abandonLater(block: () -> Unit) {
    DetachedStages.scope.launch {
        try {
            block()
        } catch (t: Throwable) {
            // 关不掉也不该崩：这条路径的唯一职责是"尽量把资源还回去"。
            PrivilegeLog.warn(RemoteStageLog.TAG, "收尾失败（已忽略）", t)
        }
    }
}

/** 异常 → 一句能进日志的话（不碰凭证：这里只取 message / 类名）。 */
private fun Throwable.userMessageOrName(): String =
    when (this) {
        is RemoteError -> userMessage
        else -> message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName
    }

/**
 * 给上面那次「抛弃」用的进程级 scope。
 *
 * **它只装"可能被抛弃的阻塞任务"**，不装业务协程 —— 所以这里不需要结构化并发，
 * 需要的是**反结构化**（op 的生命周期不跟着调用方走）。名字写成 `scope` 而不是
 * 藏起来，是为了让读到这里的人立刻知道：`DetachedStages` 里的任务**没有**取消保证，
 * 只能靠 [runStage] 的 `abandon` 关 socket。
 */
private object DetachedStages {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        PrivilegeLog.debug(RemoteStageLog.TAG, "阶段运行器就绪（阻塞任务跑在独立 scope，超时由 await 计时）")
    }
}
