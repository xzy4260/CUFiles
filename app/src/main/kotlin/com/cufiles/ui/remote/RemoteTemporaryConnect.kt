package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.FtpEncryption
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnectResult
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.RemoteProbe
import com.cufiles.data.remote.RemoteProbeRunner
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.data.remote.CredentialRef
import com.cufiles.data.remote.RemoteTempConnect
import com.cufiles.data.remote.S3Addressing
import com.cufiles.data.remote.SecureCredentialStore
import com.cufiles.data.remote.SftpAuth
import com.cufiles.data.remote.remoteRootLocation
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * 面包屑临时连接（用户 1.7.x 第 ⑪ 条）的**状态机 + 三段界面**。
 *
 * ## 用户原话（逐句对应到下面的实现）
 *
 * > 「支持文件面包屑变为输入框时直接输入协议名://user@连接地址或协议名://连接地址
 * > （不带用户名）临时连接」
 *
 * ⇒ [RemoteTempConnect.parse]（`data/remote/RemoteTempConnect.kt`，纯函数、可单测）。
 *
 * > 「点击勾勾后弹出悬窗显示尝试与服务器通信」
 *
 * ⇒ [Phase.PROBING]：悬窗里跑 [RemoteProbeRunner]，**逐步点亮**（复用配置界面的
 * 「测试」悬窗组件 [RemoteProbeDialog]）。这就是"显示尝试与服务器通信"。
 *
 * > 「连通后显示与网络存储编辑配置界面风格一致的界面，区别是只有用户名，密码输入框显示
 * > （若部分网络存储还要求别的就加上）」
 *
 * ⇒ [Phase.CREDENTIALS]：[TemporaryConnectDialog] 用的是**同一套字段原件**
 * （`RemoteFormRow` / `RemoteFormSecretRow` / `RemoteFormPickerRow` / `RemoteFormCard`），
 * 所以风格天然一致；字段按 `RemoteTempConnect.extraFields(protocol)` 补。
 *
 * > 「如果是协议名://user@连接地址则用户名自动填充 user，协议名://连接地址就不填充」
 *
 * ⇒ [RemoteTempConnect.buildConfig] 里 `user = if (hasExplicitUser) parsed.user else ""`；
 * 界面第一帧就是这个值，用户看到"有 / 没有"预填。
 *
 * > 「给出测试，取消，连接按钮」
 *
 * ⇒ 底部三按钮（[TemporaryConnectDialog] 的 actionBar），与配置界面的三按钮同形。
 *
 * > 「取消就返回到面包屑的输入框界面」
 *
 * ⇒ **取消不切 `PathBarStateMachine`**：`beginTemporaryConnect` 从不改路径栏状态，
 * 所以关掉悬窗后编辑态仍在（用户要的"回到面包屑的输入框界面"是**天然结果**）。
 *
 * > 「连接就连过去，并也同步显示在侧拉栏的后台连接分组，并标注临时连接」
 *
 * ⇒ [onConnect]：`RemoteConnectionManager.connect(tempConfig)`（不写
 * `RemoteStoreStore`）+ 导航到实际根目录；侧栏「后台连接」分组直接读
 * `RemoteConnectionManager.active`，因此会自动出现；`config.isTemporary == true`
 * 让侧栏标「临时连接」（`sidebar-engineer` 已按这个字段实现徽标）。
 *
 * ## 为什么"探测"与"连接"是两个不同的动作
 *
 * 探测（[Phase.PROBING]）用**空凭证**先试一次，目的只是回答"这台机器活着吗"。
 * 它几乎必然在"登录"那一步失败 —— 但有 TCP 响应就够了（[RemoteProbe.Report.reachedServer]）。
 * 真正的连接（[onConnect]）才用用户填好的凭证。
 *
 * 这样做的代价是"连了两次"（一次探测 + 一次真连）。收益是：用户不必先猜协议、
 * 也不必先填密码就能知道"地址对不对"。用户原话要的就是这个先后顺序
 * （先"显示尝试与服务器通信"，再"显示配置界面"）。
 */
@Stable
class TemporaryConnectController internal constructor(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val onConnected: (RemoteConfig, com.cufiles.core.FileLocation) -> Unit,
    private val onMessage: (String) -> Unit,
) {

    /** 当前阶段；`null` = 没有临时连接流程在进行。 */
    var phase by mutableStateOf<Phase?>(null)
        private set

    /** 解析出的请求（探测与凭证界面都用它）。 */
    var request by mutableStateOf<RemoteTempConnect.Request?>(null)
        private set

    /** 探测报告（进度 + 结果，**不自动关闭**由界面层保证）。 */
    var probe by mutableStateOf<RemoteProbe.Report?>(null)
        private set

    /** 精简配置表单（[Phase.CREDENTIALS] 才有）。 */
    var form by mutableStateOf<RemoteFormHandle?>(null)
        private set

    /**
     * 入口：面包屑里粘了一条协议 URL 并点了勾勾。
     *
     * ## 严格"只认领、不改状态"
     *
     * [RemoteTempConnect.parse] 是纯函数：解析失败 ⇒ 直接返回 `false`，
     * **一个字段都没动**（不弹窗、不清输入框、不碰 `PathBarStateMachine`）。
     * 调用方据此继续走原有的路径提交逻辑。
     *
     * @return `true` = 已接管（悬窗已经开始探测）。
     */
    fun begin(raw: String, context: android.content.Context): Boolean {
        // 一条 DEBUG 日志：这是"UI 入口到底有没有调到它"的唯一现场证据。
        // （排查期实测过：点击坐标随输入法状态漂移会导致点击落空，
        // 而**逻辑本身从未被调用**——没有这条日志时无法区分这两者。）
        PrivilegeLog.debug("TempConnect", "begin raw=[$raw]")
        val parsed = RemoteTempConnect.parse(raw) ?: run {
            PrivilegeLog.debug("TempConnect", "未认领（不是协议 URL），交回普通路径逻辑")
            return false
        }
        PrivilegeLog.debug("TempConnect", "认领 host=${parsed.host} user=${parsed.user}")
        request = parsed
        probe = null
        form = null
        phase = Phase.PROBING
        startProbe(context, parsed, withCredentials = null)
        return true
    }

    /** 探测完成后，用户点「填写凭证」。 */
    fun continueToCredentials() {
        val req = request ?: return
        if (probe?.reachedServer != true) return
        val config = RemoteTempConnect.buildConfig(req, id = RemoteStoreStore.newId())
        form = RemoteFormHandle(
            initial = config,
            isNew = true,
            // 内联密码（`ftp://u:p@host`）直接预填 —— 用户已经给了，不必再敲一遍。
            initialCredentials = RemoteCredentials(password = req.password),
            lastVisitedPath = null,
            // **不落盘**：连接时由 [connect] 自己处理凭证。
            onPersist = { c, _ -> c },
        )
        phase = Phase.CREDENTIALS
    }

    /** 关掉整条流程（取消）。**不动面包屑状态** ⇒ 天然回到输入框。 */
    fun cancel() {
        phase = null
        request = null
        probe = null
        form = null
    }

    /**
     * 用表单当前的凭证真正连接（"连接"按钮）。
     *
     * 连接成功后：**先**把配置挂进后台连接（`RemoteConnectionManager.connect` 已经做了），
     * **再**通知调用方导航。临时配置**不写** `RemoteStoreStore`，因此侧栏「网络」分组里
     * 不会多出一条，只有「后台连接」分组里会有一条并标注「临时连接」。
     */
    fun connect(context: android.content.Context) {
        val handle = form ?: return
        val config = handle.config
        val credentials = handle.credentials
        phase = Phase.CONNECTING
        scope.launch {
            // 凭证走**临时 ref**：`RemoteConnectionManager` 只认 `config.credentialRef`
            // （它按 ref 从 Keystore 取凭证）。这条 ref 在连接断开后会被回收 ——
            // 见下面的 `watchCredentialRef`：它盯着 `active` 列表，连接一消失就删 ref，
            // 因此临时连接不会在 Keystore 里留下孤儿记录。
            val tempRef = CredentialRef.newRef()
            val saved = SecureCredentialStore.save(tempRef, credentials)
            val connectConfig = config.copy(credentialRef = if (saved) tempRef else null)
            if (!saved) {
                onMessage("系统 Keystore 不可用，无法保存本次连接的凭证")
            }
            val result = RemoteConnectionManager.connect(connectConfig)
            when (result) {
                is RemoteConnectResult.Ok -> {
                    watchCredentialRef(connectConfig.id, if (saved) tempRef else null)
                    val target = remoteRootLocation(connectConfig, result.root)
                    cancel()
                    onConnected(connectConfig, target)
                }
                is RemoteConnectResult.Failed -> {
                    if (saved) SecureCredentialStore.remove(tempRef)
                    phase = Phase.CREDENTIALS
                    handle.edit {
                        startProbe(config.urlFor(), System.currentTimeMillis())
                        updateProbeStep(
                            RemoteProbe.CONNECT_STEP_INDEX,
                            RemoteProbe.StepStatus.FAILED,
                            result.message,
                        )
                        skipProbeAfter(RemoteProbe.CONNECT_STEP_INDEX)
                        finishProbe()
                    }
                    onMessage("连接失败：${result.message}")
                }
            }
        }
    }

    /** 表单里的「测试」：用当前填写值跑一次完整探测（结果留在 [RemoteFormState.probeReport]）。 */
    fun testForm(context: android.content.Context) {
        val handle = form ?: return
        val snapshot = handle.config
        val credentials = handle.credentials
        scope.launch {
            RemoteProbeRunner.run(
                context = context,
                config = snapshot,
                credentials = credentials,
                onUpdate = { index, status, detail ->
                    handle.state.updateProbeStep(index, status, detail)
                    handle.bump()
                },
            )
        }
    }

    /**
     * 盯着这条临时连接：**连接一从后台列表消失就删掉它的凭证 ref**。
     *
     * 为什么需要它：临时连接不写 `RemoteStoreStore`，所以没有任何"删除存储"的
     * 生命周期回调可以挂。而侧栏的「取消连接」只调 `RemoteConnectionManager.disconnect`，
     * 不会碰 Keystore —— 留着的 ref 就是一条**孤儿密文**（用户看不见、也删不掉）。
     *
     * 实现上是"等它消失"而不是"等它出现"：进入本函数时连接已经在 `active` 里了
     * （`connect` 刚成功），因此 `first { id !in ids }` 就是"被取消连接"那一刻。
     * 超时故意设得很长（12 小时）：临时连接可能被用户挂着用一整天。
     */
    private fun watchCredentialRef(configId: String, ref: String?) {
        if (ref == null) return
        scope.launch {
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(CREDENTIAL_REF_LIFETIME_MS) {
                    RemoteConnectionManager.active.first { list -> list.none { it.config.id == configId } }
                }
            }
            SecureCredentialStore.remove(ref)
        }
    }

    /**
     * 跑一次探测。
     *
     * @param withCredentials `null` = 用**空凭证**探测（"机器活着吗"）；
     *   非空 = 用用户填好的凭证（表单里的"测试"）。
     */
    private fun startProbe(
        context: android.content.Context,
        req: RemoteTempConnect.Request,
        withCredentials: RemoteCredentials?,
    ) {
        val probeConfig = RemoteTempConnect.buildConfig(req, id = RemoteStoreStore.newId())
        probe = RemoteProbe.pending(probeConfig.urlFor(), probeConfig.protocol, System.currentTimeMillis())
        scope.launch {
            val report = RemoteProbeRunner.run(
                context = context,
                config = probeConfig,
                credentials = withCredentials ?: RemoteCredentials(),
                onUpdate = { index, status, detail ->
                    probe = probe?.let { RemoteProbe.withStep(it, index, status, detail) }
                },
            )
            probe = report
        }
    }

    /** 一个临时连接流程的阶段。 */
    enum class Phase {
        /** 正在"尝试与服务器通信"（悬窗显示逐步进度）。 */
        PROBING,

        /** 服务器有响应 ⇒ 显示精简配置界面（用户名 / 密码 / 该协议额外需要的字段）。 */
        CREDENTIALS,

        /** 用户点了"连接"，正在真连。 */
        CONNECTING,
    }

    companion object {
        /**
         * 创建一个控制器。
         *
         * @param onConnected 连接成功：参数是临时配置与目标位置（调用方决定导航到哪个栏位）。
         */
        @Composable
        fun remember(
            onConnected: (RemoteConfig, com.cufiles.core.FileLocation) -> Unit,
            onMessage: (String) -> Unit,
        ): TemporaryConnectController {
            val scope = rememberCoroutineScope()
            return remember(scope, onConnected, onMessage) {
                TemporaryConnectController(scope, onConnected, onMessage)
            }
        }
    }
}

/**
 * 「尝试与服务器通信」的悬窗（[TemporaryConnectController.Phase.PROBING]）。
 *
 * 复用 [RemoteProbeDialog] 的步骤表与结果区，只把"关闭"改成
 * **[取消] / [继续]** 两个动作 —— 因为这一步的结果决定"要不要进凭证界面"。
 *
 * 用户原话只有"显示尝试与服务器通信"与后面的"三按钮"，没规定这一步的按钮；
 * 这里取最小集：服务器无响应时只有「取消」（回去改地址），有响应时多一个
 * 「填写凭证」（= 继续）。这样不会出现"连不上还让人填密码"的荒谬流程。
 */
@Composable
fun TemporaryProbeDialog(
    report: RemoteProbe.Report?,
    onCancel: () -> Unit,
    onContinue: (() -> Unit)?,
) {
    if (report == null) return
    // 复用同一个进度面板（步骤表 / 结论 / 耗时都在里面）。
    RemoteProbeDialog(
        report = report,
        onDismiss = onCancel,
        onContinue = onContinue,
        continueLabel = "填写凭证",
        titleOverride = if (report.running) "正在与服务器通信" else if (report.reachedServer) "服务器有响应" else "无法连接",
    )
}

/**
 * 精简配置界面（用户：*「连通后显示与网络存储编辑配置界面风格一致的界面，
 * 区别是只有用户名，密码输入框显示（若部分网络存储还要求别的就加上）」*）。
 *
 * ## "风格一致"是怎么做到的（不是靠调色）
 *
 * 用的是**同一套行壳**（`RemoteFormRow.kt`）：`RemoteFormCard`（同一张卡片）、
 * `RemoteFormRow`（同一个 `BasicComponent` 行）、`RemoteFormSecretRow`（同一个带眼睛的密码框）、
 * `RemoteFormPickerRow`（同一个 miuix 下拉）、`RemoteFormSwitchRow`（同一枚胶囊开关）、
 * `RemoteFormSection`（同一个分组标题）。
 * 因此它不是"模仿"配置界面，而是**配置界面的一个子集**。
 *
 * ## 字段从哪来
 *
 * 用户名 / 密码是必备；其余由 [RemoteTempConnect.extraFields] 决定（可测的判据）：
 * SMB 加"域"、SFTP 加"登录方式 + 密钥"、FTPS 加"加密模式"、S3 加"Access Key / Bucket"。
 *
 * ## 三个按钮
 *
 * 「测试」= 用当前填写值跑一次完整探测（结果同样**不自动关闭**，仍用 [RemoteProbeDialog]）；
 * 「取消」= 关掉悬窗、**回到面包屑输入框**（不改路径栏状态）；
 * 「连接」= 真连并导航到服务器根目录。
 */
@Composable
fun TemporaryConnectDialog(
    controller: TemporaryConnectController,
    onDismiss: () -> Unit,
) {
    val phase = controller.phase ?: return
    val context = LocalContext.current

    // ── 阶段 ①：探测（"尝试与服务器通信"）────────────────────────────────
    //
    // 这一步**没有**表单（用户还没填凭证），所以它先于下面的 `form ?: return`。
    // 探测结果决定"要不要继续"：服务器有 TCP 响应 ⇒ 给「填写凭证」；
    // 完全没响应 ⇒ 只给「取消」（让用户回去改地址，而不是填一堆注定用不上的密码）。
    if (phase == TemporaryConnectController.Phase.PROBING) {
        val report = controller.probe
        TemporaryProbeDialog(
            report = report,
            onCancel = onDismiss,
            onContinue = if (report?.running == false && report.reachedServer) {
                { controller.continueToCredentials() }
            } else {
                null
            },
        )
        return
    }

    val handle = controller.form ?: return
    val request = controller.request
    val colors = MiuixTheme.colorScheme
    val state = handle.state
    val config = handle.config

    // 内置密钥选择器（与配置界面同一份，规格要求"不用系统原生"）。
    var keyPickerVisible by remember { mutableStateOf(false) }
    val onKeyPicked = rememberKeyImportAction(handle) { keyPickerVisible = false }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surface)
                .heightIn(max = 520.dp)
                .navigationBarsPadding(),
        ) {
            RemotePickerHost {
            Column(modifier = Modifier.fillMaxSize()) {
                // ── 标题条 ────────────────────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "临时连接 · ${config.protocol.displayName}",
                            style = MiuixTheme.textStyles.title4,
                            color = colors.onSurface,
                        )
                        Text(
                            text = request?.raw.orEmpty(),
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                    CuIcon(
                        symbol = CuSymbols.cloud,
                        contentDescription = null,
                        size = 20.dp,
                        tint = colors.primary,
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .overScrollVertical(),
                    contentPadding = PaddingValues(bottom = 6.dp),
                    overscrollEffect = null,
                ) {
                    // 与配置界面**同一套行壳**（`RemoteFormRow.kt`）：
                    // 卡片 = `RemoteFormCard`、行 = `BasicComponent`、选择器 = miuix 下拉、
                    // 开关 = miuix `SwitchPreference`。临时连接不是"另一个表单样式"，
                    // 而是配置界面的一个子集 —— 这一点在 0.1.22 重做后仍然成立
                    // （上一版是靠"共享自绘原件"实现的，原件换掉之后这里必须一起换）。
                    item(key = "temp-auth-title") { RemoteFormSection("认证") }
                    item(key = "temp-auth") {
                        RemoteFormCard {
                            RemoteFormRow(
                                title = "用户名",
                                value = config.user,
                                hint = if (request?.hasExplicitUser == true) "" else "未填写",
                                onValueChange = { value -> handle.edit { setUser(value) } },
                            )
                            RemoteFormDivider()
                            RemoteFormSecretRow(
                                title = "密码",
                                value = handle.credentials.password,
                                isVisible = state.isSecretVisible(RemoteFormState.SECRET_PASSWORD),
                                onToggleVisible = { handle.edit { toggleSecretVisible(RemoteFormState.SECRET_PASSWORD) } },
                                onValueChange = { value -> handle.edit { setPassword(value) } },
                                hint = "可空",
                            )
                        }
                    }
                    temporaryExtraRows(handle) { keyPickerVisible = true }
                    item(key = "note") {
                        Column(modifier = Modifier.padding(top = 4.dp)) {
                            RemoteFormNote(
                                "连接只在本机内存里生效：关掉应用就没了，不会出现在侧栏的「网络」分组里。",
                            )
                        }
                    }
                }

                // ── 三按钮：测试 / 取消 / 连接 ───────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            // 悬窗第一帧先建好"全部待办"，再由 runner 逐步点亮。
                            handle.edit {
                                startProbe(handle.state.config.urlFor(), System.currentTimeMillis())
                            }
                            controller.testForm(context)
                        },
                        colors = ButtonDefaults.buttonColors(
                            color = colors.surfaceContainerHigh,
                            contentColor = colors.primary,
                        ),
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        Text(text = "测试", style = MiuixTheme.textStyles.button)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            color = colors.surfaceContainerHigh,
                            contentColor = colors.onSurface,
                        ),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(text = "取消", style = MiuixTheme.textStyles.button)
                    }
                    Button(
                        onClick = {
                            controller.connect(context)
                        },
                        enabled = handle.canSave && controller.phase == TemporaryConnectController.Phase.CREDENTIALS,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        insideMargin = PaddingValues(horizontal = 20.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = if (controller.phase == TemporaryConnectController.Phase.CONNECTING) "连接中…" else "连接",
                            style = MiuixTheme.textStyles.button,
                            color = if (handle.canSave) colors.onPrimary else colors.disabledOnSecondaryVariant,
                        )
                    }
                }
            }
            }
        }
    }

    // 表单自己的测试悬窗（与配置界面同一个组件，同样**不自动关闭**）。
    RemoteProbeDialog(
        report = state.probeReport,
        onDismiss = { handle.edit { dismissProbeReport() } },
    )
    KeyFilePickerDialog(
        visible = keyPickerVisible,
        onPicked = onKeyPicked,
        onDismiss = { keyPickerVisible = false },
    )
}

/** 协议额外需要的字段（判据在 `RemoteTempConnect.extraFields`，不是这里硬编码的）。 */
/**
 * 临时连接的"协议额外字段"（判据在 `RemoteTempConnect.extraFields`，不是这里硬编码的）。
 *
 * 用**行壳**渲染（`LazyListScope` 扩展），与配置界面同一套卡片 / 行 / 分割线；
 * 字段集合本身与配置界面**不同**（这里只给"能连上"的最小集：SMB 的域、
 * SFTP 的登录方式 + 密钥、FTPS 的加密模式、S3 的三件套）。
 */
private fun androidx.compose.foundation.lazy.LazyListScope.temporaryExtraRows(
    handle: RemoteFormHandle,
    onRequestKeyPicker: () -> Unit,
) {
    val config = handle.config
    val state = handle.state
    when (config.protocol) {
        RemoteProtocol.SMB -> {
            item(key = "temp-extra-title") { RemoteFormSection("共享") }
            item(key = "temp-extra") {
                RemoteFormCard {
                    RemoteFormRow(
                        title = "域",
                        value = config.smb?.domain.orEmpty(),
                        hint = "可空",
                        onValueChange = { value -> handle.edit { setSmbDomain(value) } },
                    )
                }
            }
        }

        RemoteProtocol.SFTP -> {
            val keyMode = config.sftp?.auth == SftpAuth.PUBLIC_KEY
            item(key = "temp-extra-title") { RemoteFormSection("登录方式") }
            item(key = "temp-extra") {
                RemoteFormCard {
                    RemoteFormPickerRow(
                        title = "登录方式",
                        items = listOf("密码", "密钥"),
                        selectedIndex = if (keyMode) 1 else 0,
                        onSelectedIndexChange = { index ->
                            handle.edit {
                                setSftpAuth(if (index == 1) SftpAuth.PUBLIC_KEY else SftpAuth.PASSWORD)
                            }
                        },
                    )
                    if (keyMode) {
                        RemoteFormDivider()
                        RemoteFormSecretRow(
                            title = "密钥",
                            value = handle.credentials.privateKey,
                            isVisible = state.isSecretVisible(RemoteFormState.SECRET_KEY_TEXT),
                            onToggleVisible = {
                                handle.edit { toggleSecretVisible(RemoteFormState.SECRET_KEY_TEXT) }
                            },
                            onValueChange = { value -> handle.edit { setPrivateKey(value) } },
                            hint = "未导入",
                        )
                        RemoteFormDivider()
                        RemoteFormActionRow(
                            title = "导入密钥",
                            summary = "用内置选择器挑一个私钥文件",
                            symbol = CuSymbols.folder,
                            onClick = onRequestKeyPicker,
                        )
                        if (handle.credentials.privateKey.isNotBlank()) {
                            RemoteFormDivider()
                            RemoteFormSecretRow(
                                title = "私钥口令",
                                value = handle.credentials.passphrase,
                                isVisible = state.isSecretVisible(RemoteFormState.SECRET_PASSPHRASE),
                                onToggleVisible = {
                                    handle.edit { toggleSecretVisible(RemoteFormState.SECRET_PASSPHRASE) }
                                },
                                onValueChange = { value -> handle.edit { setPassphrase(value) } },
                                hint = "加密私钥才需要",
                            )
                        }
                    }
                }
            }
        }

        RemoteProtocol.FTPS -> {
            item(key = "temp-extra-title") { RemoteFormSection("加密") }
            item(key = "temp-extra") {
                RemoteFormCard {
                    RemoteFormPickerRow(
                        title = "加密模式",
                        items = listOf("显示", "隐式"),
                        selectedIndex = if (config.ftp?.encryption == FtpEncryption.IMPLICIT_TLS) 1 else 0,
                        onSelectedIndexChange = { index ->
                            handle.edit {
                                changeFtpEncryption(
                                    if (index == 1) FtpEncryption.IMPLICIT_TLS else FtpEncryption.EXPLICIT_TLS,
                                )
                            }
                        },
                    )
                }
            }
        }

        RemoteProtocol.S3 -> {
            item(key = "temp-extra-title") { RemoteFormSection("对象存储") }
            item(key = "temp-extra") {
                RemoteFormCard {
                    RemoteFormRow(
                        title = "Access Key",
                        value = config.accessKey,
                        hint = "必填",
                        onValueChange = { value -> handle.edit { setAccessKey(value) } },
                    )
                    RemoteFormDivider()
                    RemoteFormSecretRow(
                        title = "Secret Key",
                        value = handle.credentials.secretKey,
                        isVisible = state.isSecretVisible(RemoteFormState.SECRET_ACCESS_KEY),
                        onToggleVisible = {
                            handle.edit { toggleSecretVisible(RemoteFormState.SECRET_ACCESS_KEY) }
                        },
                        onValueChange = { value -> handle.edit { setSecretKey(value) } },
                        hint = "必填",
                    )
                    RemoteFormDivider()
                    RemoteFormRow(
                        title = "Bucket",
                        value = config.s3?.bucket.orEmpty(),
                        hint = "必填",
                        onValueChange = { value -> handle.edit { setS3Bucket(value) } },
                    )
                }
            }
        }

        // FTP / WebDAV：只要用户名 + 密码（上面那张「认证」卡已经给了）。
        RemoteProtocol.FTP, RemoteProtocol.WEBDAV -> Unit
    }
}

private const val CREDENTIAL_REF_LIFETIME_MS: Long = 12L * 60L * 60L * 1000L
