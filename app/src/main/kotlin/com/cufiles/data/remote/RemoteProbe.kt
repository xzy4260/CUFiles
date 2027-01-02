package com.cufiles.data.remote

/**
 * 「测试」按钮背后那份**可观察的连接过程**（1.7.x 用户规格第一条）。
 *
 * ## 用户原话（`网络存储配置.txt` 第 1 行）
 *
 * > **所有添加界面统一都带测试（用当前填充数据测试访问，点击后弹出悬窗显示测试信息，
 * > 测试完成后悬窗显示结果不自动关闭）**
 *
 * 拆成三条硬要求，它们决定了本文件为什么长成这样：
 *
 * 1. **"用当前填充数据测试"** —— 测试必须走**表单里那一份** `config` + `credentials`
 *    （包括还没保存的密码），而不是从存档里读一条旧配置。因此 [Report.target]
 *    是"这次测的到底是哪条地址"，界面上要能核对。
 * 2. **"弹出悬窗显示测试信息"** —— 悬窗里要能看到**过程**，不是只有一个转圈：
 *    用户要知道卡在哪一步（域名解析？TCP？登录？列目录？）。
 * 3. **"测试完成后悬窗显示结果不自动关闭"** —— 所以 [Report] 是**终态对象**，
 *    由界面持有；本对象**不**提供"关闭"逻辑，也不会自己消失。
 *
 * ## 为什么步骤是"预先规划"的（[plan]）
 *
 * 悬窗在测试**开始那一帧**就要把所有步骤画出来（灰色待办），然后逐条点亮 ——
 * 否则用户看到的是"一行字，然后突然出现五行字"，面板高度跳两次。
 * 步骤表按协议不同（SMB 没有"列目录"以外的公共步骤，S3 没有"登录"），
 * 所以它必须由协议推导，而不是写死一份。
 *
 * 这个推导是**纯函数**，因此"每个协议的步骤表"能在 JVM 单测里逐条钉住。
 */
object RemoteProbe {

    /** 一步的状态。 */
    enum class StepStatus {
        /** 还没开始（悬窗里画成灰色）。 */
        PENDING,

        /** 正在跑（悬窗里画成转动 + 高亮）。 */
        RUNNING,

        /** 成功。 */
        OK,

        /** 失败（后续步骤标 [SKIPPED]）。 */
        FAILED,

        /** 因为前面失败了而跳过。 */
        SKIPPED,
    }

    /**
     * 一步。
     *
     * @property label 面向用户的中文短句（"检查网络" / "解析域名" / "登录"）。
     * @property detail 成功时的附加信息（服务器版本、根目录、证书指纹…）；
     *   失败时是**原因**。
     */
    data class Step(
        val label: String,
        val status: StepStatus = StepStatus.PENDING,
        val detail: String = "",
    )

    /**
     * 一次测试的最终报告（终态，**不自动关闭**）。
     *
     * @property target 这次测的地址（`ftp://user@host:21/path`，**不含密码**）。
     * @property steps 步骤表（与 [plan] 一一对应，顺序即执行顺序）。
     * @property root 成功时服务器给的根目录。
     * @property fingerprint 观察到的指纹（FTPS 证书 / SFTP 主机密钥 SHA-256）。
     */
    data class Report(
        val target: String,
        val steps: List<Step>,
        val root: String? = null,
        val fingerprint: String? = null,
        /** 测试开始 / 结束时间（悬窗显示"耗时 1.2 秒"）。 */
        val startedAt: Long = 0L,
        val finishedAt: Long = 0L,
    ) {
        /** 是否通过（没有 FAILED 且至少跑过一步 OK）。 */
        val success: Boolean
            get() = steps.none { it.status == StepStatus.FAILED } && steps.any { it.status == StepStatus.OK }

        /** 第一条失败的原因（悬窗红色那行用）。 */
        val failure: String?
            get() = steps.firstOrNull { it.status == StepStatus.FAILED }?.detail?.takeIf { it.isNotBlank() }

        /** 耗时（毫秒）；还没结束返回 0。 */
        val elapsedMs: Long
            get() = if (finishedAt > startedAt && startedAt > 0) finishedAt - startedAt else 0L

        /** 是否还在跑（有任何 RUNNING / 还有 PENDING 且尚未 finishedAt）。 */
        val running: Boolean
            get() = finishedAt == 0L

        /**
         * **服务器是否有响应**（TCP 建连成功，哪怕随后认证失败）。
         *
         * 面包屑的临时连接要靠它做判断：用户还没填用户名密码时去探测，
         * 几乎必然在"登录"那一步失败 —— 但那**不是"连不上"**，
         * 恰恰说明"这台机器是活的，现在只差凭证"。用户原话是
         * *「连通后显示…界面，区别是只有用户名，密码输入框显示」*：
         * 精细的凭证界面正是在"服务器有响应"之后才该出现的东西。
         *
         * 判据取步骤表里的"建立连接"（[plan] 的第 3 步，下标 [CONNECT_STEP_INDEX]）。
         */
        val reachedServer: Boolean
            get() = steps.getOrNull(CONNECT_STEP_INDEX)?.status == StepStatus.OK
    }

    /**
     * 该协议的步骤表（**顺序即执行顺序**）。
     *
     * 公共三步（网络 / 解析 / 握手）对所有协议成立，之后按协议分化：
     *
     * | 协议 | 差异化步骤 |
     * |---|---|
     * | FTP / FTPS | 登录 → 列根目录 |
     * | SFTP | 密钥交换（含主机密钥核对） → 登录 → 列根目录 |
     * | SMB | 协商版本 → 认证 → 连接共享 |
     * | WebDAV | 探测 DAV 能力（`OPTIONS`） → 认证 → 列根目录 |
     * | S3 | 校验签名（SigV4） → 列 Bucket → 列前缀 |
     */
    fun plan(protocol: RemoteProtocol): List<String> {
        val common = listOf("检查网络", "解析主机", "建立连接")
        val tail = when (protocol) {
            RemoteProtocol.FTP -> listOf("登录服务器", "读取根目录")
            RemoteProtocol.FTPS -> listOf("TLS 握手", "登录服务器", "读取根目录")
            RemoteProtocol.SFTP -> listOf("SSH 握手", "主机密钥核对", "登录服务器", "读取根目录")
            RemoteProtocol.SMB -> listOf("协商 SMB 版本", "域认证", "连接共享")
            RemoteProtocol.WEBDAV -> listOf("探测 WebDAV 能力", "认证", "读取根目录")
            RemoteProtocol.S3 -> listOf("校验签名", "列出 Bucket", "读取前缀")
            RemoteProtocol.ONEDRIVE -> listOf("验证 Microsoft 帐户", "读取网盘")
        }
        return common + tail
    }

    /**
     * 步骤表里"建立连接"（TCP）的下标。
     *
     * `plan()` 的前三步是固定的「检查网络 / 解析主机 / 建立连接」，
     * 因此这个下标对六个协议都成立。抽成常量是让 [Report.reachedServer] 与
     * `RemoteProbeRunner` 里的标记点**共用同一个数字**，避免两处各写一个 2。
     */
    const val CONNECT_STEP_INDEX: Int = 2

    /** 新建一个"全部待办"的报告（悬窗第一帧）。 */
    fun pending(target: String, protocol: RemoteProtocol, startedAt: Long): Report = Report(
        target = target,
        steps = plan(protocol).map { Step(it) },
        startedAt = startedAt,
    )

    /**
     * 把第 [index] 步置为 [status]（越界时原样返回）。
     *
     * 用手写 copy 而不是 `MutableList`：报告是 **state**（Compose 快照），
     * 原地改列表不会触发重组 —— 而"逐条点亮"正是靠每次重组驱动的。
     */
    fun withStep(report: Report, index: Int, status: StepStatus, detail: String = ""): Report {
        if (index !in report.steps.indices) return report
        val next = report.steps.toMutableList()
        next[index] = next[index].copy(status = status, detail = detail)
        return report.copy(steps = next)
    }

    /** 把第 [index] 步之后的所有步骤标为 [StepStatus.SKIPPED]（前面失败时用）。 */
    fun skipAfter(report: Report, index: Int): Report {
        var next = report
        for (i in (index + 1) until next.steps.size) {
            if (next.steps[i].status == StepStatus.PENDING || next.steps[i].status == StepStatus.RUNNING) {
                next = withStep(next, i, StepStatus.SKIPPED)
            }
        }
        return next
    }

    /**
     * **失败发生在哪一步**的面向用户短句（0.1.23 用户第 7 条）。
     *
     * 用户原话：
     *
     * > **错误要显示哪一步错了，如获取文件列表失败等等**
     *
     * 所以 toast 里不能只有"测试失败"，必须是「**<步骤名>失败：<原因>**」。
     * 步骤名直接取 [Report.steps] 里第一条 FAILED 的 `label`（与悬窗里那一行逐字一致），
     * 因此悬窗与 toast 说的是同一件事，不会出现"悬窗说认证失败、toast 说连接失败"。
     *
     * 返回 `null` 表示没有失败（成功）。
     */
    fun failureStepLabel(report: Report): String? =
        report.steps.firstOrNull { it.status == StepStatus.FAILED }?.label

    /**
     * 一次测试的**终态一句话**（toast 用）。成功 / 失败各有各的句子。
     *
     * | 结果 | 文本 |
     * |---|---|
     * | 成功 | `测试成功：根目录 /root`（有根目录时）；否则 `测试成功` |
     * | 失败 | `获取文件列表失败：SSH 连接失败：…`（**步骤名 + 原因**） |
     * | 超时 | 由 [RemoteProbeRunner] 把 timeout 翻译成某一步的 FAILED，所以也走上一行 |
     */
    fun summaryLine(report: Report): String {
        val failedStep = failureStepLabel(report)
        return if (failedStep != null) {
            val reason = report.failure?.takeIf { it.isNotBlank() } ?: "原因未知"
            "${failedStep}失败：$reason"
        } else {
            val root = report.root?.takeIf { it.isNotBlank() }
            if (root != null) "测试成功：根目录 $root" else "测试成功"
        }
    }

    /** 收尾：打上结束时间。 */
    fun finished(report: Report, root: String? = null, fingerprint: String? = null, at: Long = System.currentTimeMillis()): Report =
        report.copy(root = root ?: report.root, fingerprint = fingerprint ?: report.fingerprint, finishedAt = at)
}
