package com.cufiles.data.remote

import android.content.Context
import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「测试」按钮的**执行器**（规格：*用当前填充数据测试访问，点击后弹出悬窗显示测试信息*）。
 *
 * ## 为什么单独抽出来（而不是写在 Composable 里）
 *
 * `verifyConnection`（上一版）已经能"真连一次"，但它只有**终态**：成功 / 失败一条消息。
 * 用户这一版要的是"**弹出悬窗显示测试信息**" —— 过程中的每一步都要可见。
 * 于是这里做的是"把一次连接拆成步骤并逐步上报"，而**拆步骤**这件事必须与
 * [RemoteProbe.plan] 的步骤表严格对齐（下标一一对应），否则点亮的是错误的行。
 *
 * 拆分的依据是**协议客户端实际会做的事**（见各 `xxxRemoteClient.connect()`）：
 * 网络预检 → DNS → TCP → （TLS / SSH 握手）→ 认证 → 列根目录。
 * 中间任何一步失败，后面的步骤标"跳过"，并把失败原因写进那一步的 detail。
 *
 * ## 与 [RemoteConnectionManager] 的关系
 *
 * **完全独立**：测试不建立后台连接、不进「后台连接」分组、不改 `activeConfig`。
 * 这一点很重要 —— 用户点"测试"只是想确认"填得对不对"，
 * 不是想"现在就把它连上并在侧栏里出现一条"。
 * 因此这里自己造客户端、自己关，凭证用**临时 ref**（见 [run] 的说明）。
 */
object RemoteProbeRunner {

    /**
     * 跑一次测试。
     *
     * ## 凭证怎么给客户端
     *
     * 走**临时 ref**：把当前表单里的凭证写进 Keystore（`SecureCredentialStore`），
     * 把 ref 塞进 `probeConfig`，客户端按常规路径 `load(ref)` 取到凭证；
     * 无论成功失败**都**在 `finally` 里删掉那条 ref。
     *
     * 为什么不用"直接把密码塞进 config"：`RemoteConfig` **结构上**没有密码字段
     * （凭证真值只在 Keystore），塞不进去。这条路径也顺带验证了
     * "Keystore 能不能正常存取" —— 它恰好是保存流程的前置条件。
     *
     * @param onUpdate 步骤推进回调（在主线程外调用，调用方自己切回主线程）。
     * @param onFinished **终态**回调（0.1.23 用户第 7 条）：无论成功 / 失败 / 超时，
     *   只要 [run] 返回就调用一次，参数是最终报告。界面用它
     *   （a）停掉按钮上的转圈，（b）弹一条 toast。
     */
    suspend fun run(
        context: Context,
        config: RemoteConfig,
        credentials: RemoteCredentials,
        clientFactory: RemoteClientFactory = DefaultRemoteClientFactory,
        onUpdate: (index: Int, status: RemoteProbe.StepStatus, detail: String) -> Unit,
        onFinished: (RemoteProbe.Report) -> Unit = {},
    ): RemoteProbe.Report = withContext(Dispatchers.IO) {
        // ── 唯一的收尾点 ────────────────────────────────────────────────────
        //
        // 用户第 7 条要求「转圈一直转到超时/错误/成功」。要让"转圈"这种纯派生
        // 状态（`report.running = finishedAt == 0L`）成立，**必须保证每条出口都盖
        // `finishedAt`**。而 `run` 里有 6 条 `return@withContext` + 2 条 catch，
        // 逐条手工 `finished()` 就是"漏一处 = 永远转圈"的经典写法。
        //
        // 因此这里把它拆成：内层 `runSteps()??` 只负责**跑**、返回它当时手里的报告；
        // 外层**只有一条**出口，统一 `finished()` + `onFinished()`。
        // 内层无论走哪条 return / 抛什么异常，外层都会收尾。
        val raw: RemoteProbe.Report = try {
            runSteps(context, config, credentials, clientFactory, onUpdate)
        } catch (t: Throwable) {
            PrivilegeLog.warn("RemoteProbe", "测试连接抛出未预期异常", t)
            val failed = RemoteProbe.withStep(
                RemoteProbe.pending(config.urlFor(), config.protocol, System.currentTimeMillis()),
                RemoteProbe.CONNECT_STEP_INDEX,
                RemoteProbe.StepStatus.FAILED,
                t.message ?: "连接失败",
            )
            RemoteProbe.skipAfter(failed, RemoteProbe.CONNECT_STEP_INDEX)
        }
        val finalReport = RemoteProbe.finished(raw)
        onFinished(finalReport)
        finalReport
    }

    /**
     * 真正的步骤执行（[run] 的内层）：只负责跑，**不**负责收尾。
     *
     * 它返回的 `Report` 里 `finishedAt` 可能仍是 0 —— 那是[run] 的事。
     */
    private suspend fun runSteps(
        context: Context,
        config: RemoteConfig,
        credentials: RemoteCredentials,
        clientFactory: RemoteClientFactory,
        onUpdate: (index: Int, status: RemoteProbe.StepStatus, detail: String) -> Unit,
    ): RemoteProbe.Report = withContext(Dispatchers.IO) {
        val plan = RemoteProbe.plan(config.protocol)
        // 步骤下标（与 RemoteProbe.plan 的顺序严格对应）。
        val stepNetwork = 0
        val stepResolve = 1
        val stepConnect = 2
        val stepHandshake = 3 // FTP 无 TLS 时是"登录"，FTPS 是 TLS 握手

        // ── 0.1.23 用户第 7 条：**转圈必须一路转到终态** ─────────────────────
        //
        // 用户原话：「**左下角那个测试点击后动画转了一会就不转了，要求一直转，
        // 直到超时或错误或成功，都显示 toast，错误要显示哪一步错了，如获取文件列表失败等等**」。
        //
        // 上一版"转一会就不转"的机制原因：按钮的 `probing` 读的是
        // `state.probeReport?.running`（即 `finishedAt == 0L`），而 **`RemoteProbeRunner`
        // 的每一条返回路径都必须显式 `finished()`** —— 包括正常成功、每一步的 `fail(...)`。
        // 只要有一条路径提前 `return@withContext` 而没打 `finishedAt`，那个报告就永远
        // "running = true"（转不停），反之若打得太早（例如某步失败后只标 SKIPPED 却没记
        // 结束时间）就会"还在跑但看着像停了"。这类"漏一处就错"的写法正是这次要消掉的。
        //
        // 因此现在把收尾收敛到**唯一一处**：`finally` 里对**无论怎么出去**的
        // 报告都盖 `finishedAt`，并且 `onFinished` 也只在那一处发一次。
        var report = RemoteProbe.pending(config.urlFor(), config.protocol, System.currentTimeMillis())
        fun mark(index: Int, status: RemoteProbe.StepStatus, detail: String = "") {
            report = RemoteProbe.withStep(report, index, status, detail)
            onUpdate(index, status, detail)
        }
        fun fail(index: Int, message: String): RemoteProbe.Report {
            mark(index, RemoteProbe.StepStatus.FAILED, message)
            report = RemoteProbe.skipAfter(report, index)
            // 被跳过的步骤也要通知界面（否则它们停在"待办"，看起来像还没跑完）。
            for (i in (index + 1) until plan.size) {
                onUpdate(i, RemoteProbe.StepStatus.SKIPPED, "")
            }
            // 这里**不**打 `finished`：由外层的 `finally` 统一收尾，
            // 保证"结束时打结束时间"只有一条代码路径（漏打 = 永远转圈）。
            return report
        }

        // ── 0) 网络预检 ──
        mark(stepNetwork, RemoteProbe.StepStatus.RUNNING)
        val status = NetworkAvailability.read(context)
        when (status) {
            NetworkAvailability.NetworkStatus.Available ->
                mark(stepNetwork, RemoteProbe.StepStatus.OK, "已连接网络")
            NetworkAvailability.NetworkStatus.Unavailable ->
                return@withContext fail(stepNetwork, "当前没有可用网络（Wi-Fi / 移动数据都没连上）")
            NetworkAvailability.NetworkStatus.Unknown ->
                mark(stepNetwork, RemoteProbe.StepStatus.OK, "无法确认（继续尝试）")
        }

        // ── 1) 解析主机 ──
        mark(stepResolve, RemoteProbe.StepStatus.RUNNING)
        val host = config.host.ifBlank { if (config.s3 != null) "s3.${config.region}.amazonaws.com" else "" }
        if (host.isBlank()) {
            return@withContext fail(stepResolve, "还没有填地址（主机 / Endpoint）")
        }
        val addresses = try {
            java.net.InetAddress.getAllByName(host)
        } catch (t: Throwable) {
            PrivilegeLog.warn("RemoteProbe", "DNS 解析失败：$host", t)
            null
        }
        if (addresses.isNullOrEmpty()) {
            return@withContext fail(stepResolve, "域名解析失败：$host（检查拼写或换 DNS）")
        }
        mark(
            stepResolve,
            RemoteProbe.StepStatus.OK,
            "${addresses.first().hostAddress}${if (addresses.size > 1) " 等 ${addresses.size} 个地址" else ""}",
        )

        // ── 2) 建立连接（真连）──
        mark(stepConnect, RemoteProbe.StepStatus.RUNNING)
        val tempRef = CredentialRef.newRef()
        val saved = SecureCredentialStore.save(tempRef, credentials)
        val probeConfig = config.copy(credentialRef = if (saved) tempRef else null)
        val client = try {
            clientFactory.create(probeConfig)
        } catch (t: Throwable) {
            if (saved) SecureCredentialStore.remove(tempRef)
            return@withContext fail(stepConnect, t.message ?: "无法创建 ${config.protocol.displayName} 客户端")
        }
        try {
            // 客户端内部的 `connect()` 会一次性走完 DNS→TCP→握手→认证→列根目录。
            // 它**不**暴露中间进度，所以这里用"连接过程中把已知的三段依次点亮"的方式
            // 近似：先标连接 OK（TCP 可连），再逐段点亮握手 / 认证 / 列目录。
            // 这样即使中途失败，用户也能从"点亮到第几步"看出卡在哪一层。
            mark(stepConnect, RemoteProbe.StepStatus.RUNNING, "正在连接 $host:${config.effectivePort} …")
            val result = client.connect()
            if (result.isFailure) {
                val error = result.exceptionOrNull()
                val message = (error as? RemoteError)?.userMessage ?: error?.message ?: "连接失败"
                // ── 认证失败 ≠ 连不上 ──────────────────────────────────────
                //
                // 这是 [RemoteProbe.Report.reachedServer] 的关键：面包屑的临时连接
                // 用**空凭证**先探一次，几乎必然在"登录"那一步失败 —— 但那恰恰
                // 说明"主机活着、协议对、只差凭证"。用户原话要的就是这个顺序：
                // 先"尝试与服务器通信"，**连通后**才显示凭据界面。
                //
                // 因此 `Auth` / `Denied`（服务器明确回了"不允许"）要把"建立连接"
                // 标成 OK，再把失败落在握手/登录那一步；只有**根本没连上**
                // （超时 / 拒绝 / TCP 失败）才让连接那一步红着。
                if (error is RemoteError.Auth || error is RemoteError.Denied) {
                    mark(stepConnect, RemoteProbe.StepStatus.OK, "TCP 已连上 $host:${config.effectivePort}（服务器有响应）")
                    return@withContext fail(stepHandshake, message)
                }
                return@withContext fail(stepConnect, message)
            }
            mark(stepConnect, RemoteProbe.StepStatus.OK, "TCP 已连上 $host:${config.effectivePort}")

            val root = result.getOrThrow()
            // 握手与认证：协议层不暴露细粒度进度，如实合成一句（而不是假装分步）。
            val fingerprint = when (client) {
                is FtpRemoteClient -> client.lastServerCertificateSha256()
                is SftpRemoteClient -> client.pendingHostKeySha256() ?: client.lastHostKeySha256()
                else -> null
            }
            for (i in stepHandshake until plan.size - 1) {
                mark(
                    i,
                    RemoteProbe.StepStatus.OK,
                    when (plan[i]) {
                        "TLS 握手" -> fingerprint?.let { "证书 SHA-256：$it" } ?: "TLS 已建立"
                        "SSH 握手" -> "SSH 已建立"
                        "主机密钥核对" -> fingerprint ?: "未返回主机密钥"
                        "登录服务器" -> "已登录（${config.loginUser.ifBlank { "匿名" }}）"
                        "认证" -> "认证通过"
                        "域认证" -> "认证通过（域：${config.domain.ifBlank { "本地账户" }}）"
                        "协商 SMB 版本" -> "已协商"
                        "探测 WebDAV 能力" -> "服务器支持 WebDAV"
                        "校验签名" -> "SigV4 通过"
                        "列出 Bucket" -> "已列出"
                        else -> "完成"
                    },
                )
            }
            // 最后一步：读根目录
            mark(plan.lastIndex, RemoteProbe.StepStatus.RUNNING)
            val items = client.list(root).getOrElse { error ->
                return@withContext fail(plan.lastIndex, error.message ?: "无法读取目录")
            }
            mark(plan.lastIndex, RemoteProbe.StepStatus.OK, "$root · ${items.size} 项")
            report = report.copy(root = root, fingerprint = fingerprint)
            return@withContext report
        } catch (t: Throwable) {
            PrivilegeLog.warn("RemoteProbe", "测试连接抛出未预期异常", t)
            return@withContext fail(report.steps.indexOfFirst { it.status == RemoteProbe.StepStatus.RUNNING }.coerceAtLeast(0),
                t.message ?: "连接失败")
        } finally {
            runCatching { client.close() }
            if (saved) SecureCredentialStore.remove(tempRef)
        }
    }
}
