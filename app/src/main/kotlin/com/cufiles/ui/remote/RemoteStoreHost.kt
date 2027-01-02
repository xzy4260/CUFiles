package com.cufiles.ui.remote

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnectResult
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.data.remote.RemoteSessions
import com.cufiles.data.remote.RemoteStage
import com.cufiles.data.remote.RemoteStageLog
import com.cufiles.data.remote.remoteRootLocation
import kotlinx.coroutines.launch

/**
 * 打开链路（`openStore` 的状态机）的日志 tag。
 *
 * 与 `RemoteStage` 分开：那个记的是**协议层每一段**（建连 / 首次列目录 / 进子目录），
 * 这个记的是**界面层的一次点击**（点了谁、成功还是失败、是否被新点击顶掉）。
 * 排查"点了没反应"时两条一起看：`-s RemoteOpen,RemoteStage`。
 */
private const val TAG_OPEN = "RemoteOpen"

/**
 * 网络存储的**界面入口**（侧栏 / 设置页共用）。
 *
 * ## 为什么需要这一层（而不是让调用方各自拼三个对话框）
 *
 * 「点加号 → 选协议 → 填凭证 → 保存」和「长按 → 编辑 / 删除」是两条**多步**流程，
 * 每一步都要维护"当前打开哪个对话框、编辑的是哪条配置"。如果侧栏与设置页
 * 各写一遍，就会出现：
 * - 两处的"保存后要不要刷新"逻辑不一致；
 * - 一处忘记关掉协议选择器，两个 Dialog 叠在一起；
 * - 编辑时预填的配置对象被两处各自持有，改了一处另一处看不到。
 *
 * 因此把状态收敛到 [rememberRemoteStoreController]，两个入口共享同一个实例即可。
 *
 * ## 用法（侧栏）
 *
 * ```kotlin
 * val remote = rememberRemoteStoreController(
 *     onOpenLocation = { location -> navigateActivePaneTo(location) },
 *     onMessage = { snackbar.show(it) },
 * )
 * // 加号：
 * CuIconAction(symbol = CuSymbols.addCircle, ...) { remote.startAdd() }
 * // 已保存项点击：
 * remote.openStore(config)
 * // 已保存项长按：
 * remote.showActions(config)
 * // 对话框（**必须**在组合里挂上，只挂一次）：
 * RemoteStoreHost(remote)
 * ```
 *
 * @property onOpenLocation 连接成功后要把某个栏位导航到远程根目录时调用。
 *   由调用方决定"哪个栏位"（通常是当前激活栏）。
 * @property onMessage 需要以 Snackbar 呈现的提示。
 * @property onDisconnected 取消连接后调用 —— 调用方应把该栏位切回设备存储
 *   （用户原话：*「取消后对应栏位切到设备存储」*）。参数是被取消的配置。
 */
@Stable
class RemoteStoreController internal constructor(
    /**
     * 控制器自己的协程作用域（来自 `rememberCoroutineScope()`）。
     *
     * 放在构造函数里而不是让每个方法都收一个 `CoroutineScope` 参数：
     * 调用方（侧栏 / 设置页）就不必为"点一条网络存储"这种一行回调
     * 额外持有 scope。作用域随组合销毁而取消，不会泄漏。
     */
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val onOpenLocation: (com.cufiles.core.FileLocation) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onDisconnected: (RemoteConfig) -> Unit,
    /**
     * 打开成功后由**宿主**完成的收尾（侧栏场景 = 关栏；见
     * [rememberRemoteStoreController] 的 `onOpened`）。
     */
    private val onOpened: () -> Unit = {},
) {

    /** 协议选择器是否打开。 */
    var pickerVisible by mutableStateOf(false)
        private set

    /**
     * **形变起点**：最近一次被点的协议选项（或加号按钮）在 window 里的矩形。
     *
     * 1.6.0（用户第 ② 条）要求"过渡动画从选的协议那个选项形变为悬窗界面"。
     * 起点必须是**那个选项自己**的矩形，所以侧栏把加号的矩形交给协议浮层
     * （`anchorBounds`），浮层每行再上报自己的矩形，选中时把它带回来存进这里，
     * 凭证浮窗再拿它当展开起点 / 收回终点。
     *
     * `Rect.Zero` = "没有可用的起点"（例如长按已保存项 → 编辑，那条链上没有
     * 被点的协议行）。此时浮窗退化成**原地淡入**，绝不会跑到屏幕外。
     */
    var credentialAnchor by mutableStateOf(androidx.compose.ui.geometry.Rect.Zero)
        private set

    /** 当前正在编辑 / 新建的配置；`null` 表示凭证对话框关闭。 */
    var editing by mutableStateOf<RemoteConfig?>(null)
        private set

    /** 当前长按选中的已保存项（动作面板）；`null` 表示面板关闭。 */
    var actionTarget by mutableStateOf<RemoteConfig?>(null)
        private set

    /** 这条配置是否是**新建**（决定凭证对话框显不显示「删除」）。 */
    var editingIsNew by mutableStateOf(true)
        private set

    /**
     * 「测试」结果的 toast 出口（0.1.23 用户第 7 条）。
     *
     * 由 [rememberRemoteStoreController] 接到宿主页面的 Snackbar。
     * 单独开一个字段而不是复用 [onMessage]：那条是"保存 / 删除 / 连接"的成功提示，
     * 语义上属于控制器自己；测试结果来自表单内部（用户可能连点好几次），
     * 让它走同一条通道会让"保存成功"和"测试失败"的提示互相顶掉队列位置。
     */
    var toastSink: (String) -> Unit = {}

    // ─────────────────────────────────────────────────────────────────────
    //  0.1.24 用户第 ①~④ 条：连接过程的**可观察状态机**
    // ─────────────────────────────────────────────────────────────────────
    //
    // ## 改前的样子（以及用户为什么说"一直转圈"）
    //
    // ```kotlin
    // fun openStore(config: RemoteConfig) {
    //     scope.launch {
    //         when (RemoteConnectionManager.connect(config)) { … }   // ← 没有超时
    //     }
    // }
    // ```
    //
    // 三处一起坏掉：
    // 1. **没有任何 loading 态** —— 点了之后界面上没有一行字、没有一个转动，
    //    用户根本不知道"点到了没有"（他描述成"一直转圈"的，其实是侧栏不动 +
    //    栏位还停在原地，那个环是别处残留的）；
    // 2. **不能取消** —— 连点两条存储 = 两个协程并行跑，先点的后回来就会把界面
    //    拽到**另一条**存储上（用户第 ④ 条："旧请求不能覆盖新选择"）；
    // 3. **没有超时** —— 参见 `RemoteConnectionManager.connect` /
    //    `RemoteFileRepository.list` / `RemoteTimeouts`。
    //
    // ## 现在的状态机（[OpenState]）
    //
    // ```
    //            openStore(config)
    //   Idle ───────────────────────► Connecting(config) ──成功（拿到根目录）──► 关栏 + 导航
    //     ▲                                  │
    //     │                                  ├── 失败 ──► Failed(config, 原因)   侧栏**保留**
    //     │                                  └── 超时 ──► Failed(config, 原因)   侧栏**保留**
    //     └──────── dismissOpen() ───────────┘（用户点遮罩 / 返回键 / 点另一条）
    // ```
    //
    // 三条纪律（每条都对应一句用户原话）：
    // - **只在成功后关栏**：`onOpenLocation` 与 `onOpened`（关栏）在同一次回调里，
    //   失败分支**一根手指都不碰**侧栏；
    // - **旧请求不能覆盖新选择**：每次 [openStore] 都 `cancel()` 上一支 job 并
    //   递增 [openEpoch]；回包时比对代次，过期的一律丢弃（见 [isCurrent]）；
    // - **失败要能重试**：[Failed] 保留配置对象，侧栏据此显示原因 + 「重试」，
    //   [retryOpen] 就是再走一遍同一个入口。

    /**
     * 打开流程的**阶段**（不含失败 —— 失败用 [failureOf]）。
     *
     * 侧栏要显示两行不同的字与两套图标，因此它需要的是**"哪一段"**，
     * 而不是一个"忙不忙"的布尔。做成 enum 而不是两个布尔：两个布尔能拼出
     * `connecting && listing` 这种不存在的组合。
     */
    enum class OpenPhase {
        /** 建连中（握手 / 认证 / 切根目录）。侧栏文案基调：「正在连接…」。 */
        CONNECTING,

        /** 建连成功、正在读首次目录。侧栏文案基调：「正在读取目录…」。 */
        LISTING,
    }

    /**
     * 一次"点存储 → 进目录"的状态（用户第 ①~④ 条）。
     *
     * 刻意做成**单一 sealed 类型**而不是四个布尔字段：四个布尔能拼出
     * `loading=true, error!=null, opened=true` 这种不存在的组合，
     * 而界面上任何一处忘了排除它就是一个"转圈和错误同时显示"的 bug。
     */
    sealed interface OpenState {

        /** 没有任何进行中的打开动作（侧栏的每一行都是普通态）。 */
        data object Idle : OpenState

        /**
         * 正在连接 / 正在取目标目录。
         *
         * @property config 用户点的那一条（侧栏据此在这一行上画"正在连接"）。
         * @property reuse 是否**已经在后台连接里**（点「后台连接」分组 / 点一条
         *   已连接的存储）。`true` 时不显示"正在连接"而显示"正在打开" ——
         *   因为这时**不会**重新登录（用户第 ③ 条），说"连接"会让人以为在重连。
         * @property startedAt 开始时刻（毫秒）；界面可选显示"已等待 X 秒"。
         */
        data class Connecting(
            val config: RemoteConfig,
            val reuse: Boolean,
            val startedAt: Long,
        ) : OpenState

        /**
         * **建连已成功、正在读首次目录**（0.1.24 t7 新增）。
         *
         * ## 为什么必须把这一段单独暴露出来
         *
         * 改前的 `Connecting` 一个态盖住了两段：「建连（握手 / 认证 / 切根目录）」
         * 与「首次列目录」。两者对用户的含义完全不同：
         *
         * | 段 | 慢的时候用户在想什么 |
         * |---|---|
         * | 建连 | "是不是地址/密码填错了？" |
         * | 列目录 | "连上了，但服务器目录很大 / 很慢" |
         *
         * 合成一个"正在连接…"时，**第二段的时间全被算在"连接"头上** ——
         * 用户会去改一个其实正确的地址。用户原话是
         * *「反馈要持续到成功、失败或取消」*，而"持续"不等于"一个态到黑"，
         * 它要能**说清现在卡在哪一步**。
         *
         * @property config 用户点的那一条。
         * @property startedAt 进入本段的时刻（**不是**整个流程的起点 —— 界面若显示
         *   "已等待 X 秒"，建连与列目录应当各算各的）。
         */
        data class Listing(
            val config: RemoteConfig,
            val startedAt: Long,
        ) : OpenState

        /**
         * 这一步失败了（连接失败 / 超时 / 目标目录取不到）。
         *
         * @property reason 面向用户的一句话（来自 `RemoteError.userMessage` /
         *   `RemoteError.Timeout`），已经含"哪一段 + 怎么办"。
         * @property canRetry 是否可以重试（几乎总是 true；保留字段是为了
         *   将来"凭证缺失"这类需要先改配置的情形能显示「去编辑」而不是「重试」）。
         */
        data class Failed(
            val config: RemoteConfig,
            val reason: String,
            val canRetry: Boolean = true,
        ) : OpenState
    }

    /** 当前的打开状态（侧栏与 [RemoteStoreHost] 都观察它）。 */
    var openState by mutableStateOf<OpenState>(OpenState.Idle)
        private set

    /**
     * 请求代次。
     *
     * 唯一作用是**识别过期回包**：`scope.launch` 被取消后，如果它已经跑进了
     * 不可中断的阻塞段（协议客户端的 socket 读），它的 `when` 分支仍可能
     * 在取消生效**之前**执行到一个回调上。代次比对把这条路彻底堵死 ——
     * 用户第 ④ 条要的正是"旧请求不能覆盖新选择"。
     */
    private var openEpoch: Int = 0

    /** 当前那支打开协程（用于取消：连点第二条时先撤掉第一条）。 */
    private var openJob: kotlinx.coroutines.Job? = null

    /**
     * 这条配置此刻是否正在被打开（侧栏的行内 loading 用它）。
     *
     * 用 id 比较而不是对象相等：`RemoteStoreStore` 每次读档都会造新对象，
     * `RemoteConfig` 的 `equals` 虽然按内容比，但侧栏持有的那份可能来自另一次
     * 快照（例如刚编辑过备注），用 id 才不会漏掉。
     */
    fun isOpening(id: String): Boolean = phaseOf(id) != null

    /**
     * 这条配置此刻处在打开流程的**哪一段**；不在流程里 ⇒ `null`。
     *
     * 侧栏据此显示**两行不同的字**（「正在连接…」/「正在读取目录…」）与两套图标。
     * 本类**不提供文案字符串** —— 那是视觉决策（`visual-engineer` 的范围）。
     *
     * ## 为什么 `isOpening` 的语义要扩大到含 [OpenState.Listing]
     *
     * 它原来的语义是"这一行在忙"。若 `Listing` 时它变 `false`，侧栏那一行的
     * 转圈会**中途消失** —— 那正是用户报的"转了一下就不转了"。
     * 换成两段之后，**"在忙"这件事必须横跨两段**，否则修了"分不清哪段"
     * 却引入了"第二段没有反馈"。
     */
    fun phaseOf(id: String): OpenPhase? = when (val state = openState) {
        is OpenState.Connecting -> if (state.config.id == id) OpenPhase.CONNECTING else null
        is OpenState.Listing -> if (state.config.id == id) OpenPhase.LISTING else null
        else -> null
    }

    /** 这条配置是否正在**读首次目录**（`phaseOf(id) == LISTING` 的便捷读法）。 */
    fun isListing(id: String): Boolean = phaseOf(id) == OpenPhase.LISTING

    /**
     * 当前**有活会话**的配置 id 集合（= 侧栏「后台连接」分组里的那些）。
     *
     * ## 与"已保存的配置"是两个不同的集合（用户硬要求）
     *
     * | 集合 | 含义 | 断开后 |
     * |---|---|---|
     * | `RemoteStoreStore.stores` | 用户**保存的配置** | **保留**（可重新连接） |
     * | 本方法（= `RemoteConnectionManager.active`） | **已建立的会话** | 移除 |
     *
     * 用户原话：*「断开后从"后台连接"移除 A，但保留"网络存储"里的保存配置」*。
     * 导航层用本方法回答"这一栏还在不在某条远端" —— 拿 `stores` 去问会得到
     * "还在"（配置还在），于是栏位不会被拉回本地，而它的连接已经没了。
     */
    fun openConfigIds(): Set<String> =
        RemoteConnectionManager.active.value.map { it.config.id }.toSet()

    /** 该配置的失败原因（侧栏的行内错误用它）；没有失败 / 失败的不是它则为 `null`。 */
    fun failureOf(id: String): String? {
        val state = openState
        return (state as? OpenState.Failed)?.takeIf { it.config.id == id }?.reason
    }

    /**
     * 放弃当前三步（用户点了遮罩 / 返回键 / 侧栏被外部关掉）。
     *
     * **不是失败**，所以不打错误、不弹 Snackbar，只把状态收回 [OpenState.Idle]。
     * 连接本身**不收尾**：它可能已经建好了（进了后台连接分组），
     * 那是用户可切回的会话，不该因为"关了一下侧栏"就断掉（用户第 ③ 条后半句
     * "从远端切到本地不主动断开"是同一口径）。
     */
    fun dismissOpen() {
        if (openState == OpenState.Idle) return
        openJob?.cancel()
        openJob = null
        openEpoch++
        openState = OpenState.Idle
        PrivilegeLog.debug(TAG_OPEN, "用户放弃了这次打开（状态回到空闲，后台连接不动）")
    }

    /** 点加号：打开协议选择器。 */
    fun startAdd() {
        actionTarget = null
        pickerVisible = true
    }

    /** 协议选择器里选中一个协议（没有起点矩形 ⇒ 浮窗原地淡入）。 */
    fun pickProtocol(protocol: RemoteProtocol) = pickProtocol(protocol, androidx.compose.ui.geometry.Rect.Zero)

    /**
     * 协议选择器里选中一个协议：开空白凭证界面。
     *
     * ## 0.1.21（用户第 ③ 条）：这里**不再关**协议选择器
     *
     * 用户原话（两步分开说的，必须一起读）：
     *
     * > 「点击协议后那个协议的**区域（不是整个悬窗）原地复制一份**然后放大位移形变到中间形成新的悬窗」
     * > 「**点击取消后关闭悬窗，此时显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）**」
     * > 「**点击保存按钮则同时关闭配置悬窗与 6 个选择网络存储协议的悬窗**」
     *
     * 第二句把实现方案**钉死了**：取消之后协议浮层还得在 ⇒ 它在配置界面打开期间
     * **从来没被关过**。所以 1.6.0 那句 `pickerVisible = false` 是本条需求的第一个 bug
     * （它一关，取消之后用户就回到主界面了 —— 正是用户报的现象）。
     *
     * 现在的分工：
     *
     * | 时机 | 配置悬窗 | 协议浮层 |
     * |---|---|---|
     * | 点一行协议 | 从**那一行**形变展开 | **保持打开**（那一行"原地复制一份"飞出去） |
     * | 点取消 / 叉 / 返回 / 点遮罩 | 形变收回那一行 | **保持打开** ⇒ 用户看到的还是 6 项 |
     * | 点保存 | 收回 | **一起关**（[onSaved] 里做） |
     * | 删除（编辑已保存项） | 收回 | 本来就没开 |
     *
     * @param optionBounds 被点的**那一行协议**在 window 里的矩形 —— 形变起点。
     *   **不是**浮层矩形（用户第 ③ 条那句括号里的"不是整个悬窗"就是在说这件事）。
     */
    fun pickProtocol(protocol: RemoteProtocol, optionBounds: androidx.compose.ui.geometry.Rect) {
        editingIsNew = true
        credentialAnchor = optionBounds
        editing = RemoteConfig.draft(protocol, id = RemoteStoreStore.newId())
        // 注意：`pickerVisible` 在这里**保持原样**（见上面的表）。
    }

    /** 长按已保存项 / 右滑「编辑」的备用入口：打开动作面板。 */
    fun showActions(config: RemoteConfig) {
        actionTarget = config
    }

    /** 动作面板 → 编辑。 */
    fun edit(config: RemoteConfig) {
        actionTarget = null
        editingIsNew = false
        // 这条链上没有"被点的协议选项"，所以起点清空 ⇒ 浮窗原地淡入。
        credentialAnchor = androidx.compose.ui.geometry.Rect.Zero
        editing = config
    }

    /** 动作面板 → 删除。 */
    var loadingDrive by mutableStateOf(false)
        private set
    var removing by mutableStateOf<RemoteConfig?>(null)
        private set

    internal fun finishOneDrive(login: com.cufiles.data.remote.OneDriveLogin, code: String) {
        if (loadingDrive) return
        loadingDrive = true
        scope.launch {
            try {
                val account = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { login.exchange(code) }
                val saved = account.save()
                RemoteConnectionManager.disconnect(saved.id)
                onMessage("已连接 OneDrive · ${saved.displayName}")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: com.cufiles.data.remote.RemoteError) { onMessage(e.userMessage) }
            catch (_: Exception) { onMessage("无法读取 OneDrive 网盘信息，请检查网络后重试") }
            finally { loadingDrive = false }
        }
    }

    fun delete(config: RemoteConfig) {
        actionTarget = null
        removing = config
    }

    fun finishDelete(confirm: Boolean) {
        val config = removing ?: return
        removing = null
        if (!confirm) return
        if (openState.configOrNull()?.id == config.id) dismissOpen()
        RemoteStoreStore.remove(config.id)
        RemoteSessions.forget(config.id)
        onDisconnected(config)
        scope.launch { RemoteConnectionManager.disconnect(config.id) }
        onMessage("已移除「${config.displayName}」")
    }

    /**
     * 关闭凭证对话框（形变收回**那一行**之后由外壳回调）。
     *
     * **不碰 `pickerVisible`** —— 用户第 ③ 条要求"取消后仍显示那 6 个协议"，
     * 而协议浮层从头到尾就没关过（见 [pickProtocol] 的表）。这里如果再关一次，
     * 取消就变成了"回到主界面"，正好复现用户报的 bug。
     */
    fun dismissEditing() {
        editing = null
    }

    /**
     * 凭证对话框保存后（[RemoteStoreStore] 已写入）。
     *
     * 用户原话：*「点击保存按钮则**同时关闭配置悬窗与 6 个选择网络存储协议的悬窗**」*。
     *
     * 所以这里除了清 `editing`（配置悬窗收回），还要关掉协议浮层 —— **两件事在同一个
     * 调用里做完**，而不是"等形变动画播完再关后者"：那两个动画本来就不同步
     * （配置悬窗要收回那一行，协议浮层是淡出），硬要串行反而会看到"浮层先没了、
     * 悬窗还在飞"。
     */
    fun onSaved(config: RemoteConfig) {
        val previous = editing
        if (!editingIsNew && previous != null && config.protocol != RemoteProtocol.ONEDRIVE) {
            if (openState.configOrNull()?.id == config.id) dismissOpen()
            RemoteSessions.forget(config.id)
            scope.launch { RemoteConnectionManager.disconnect(config.id) }
        }
        editing = null
        pickerVisible = false
        onMessage(if (editingIsNew) "已添加「${config.displayName}」" else "已保存「${config.displayName}」")
    }

    /** 关闭动作面板。 */
    fun dismissActions() {
        actionTarget = null
    }

    /** 关闭协议选择器。 */
    fun dismissPicker() {
        pickerVisible = false
    }

    /**
     * 点一条已保存的网络存储 / 点一条后台连接：**打开它**（0.1.24 用户第 ①~④ 条）。
     *
     * ## 一个入口服务两种点击（用户第 ③ 条：两者**都复用会话**）
     *
     * | 用户点了 | `reuse` | 行为 |
     * |---|---|---|
     * | 「网络」分组里一条**已经连着**的 | `true` | 直接复用，不重新登录 |
     * | 「网络」分组里一条**没连**的 | `false` | 建立连接（有超时） |
     * | 「后台连接」分组里任意一条 | `true` | 复用（它在分组里就说明已连接） |
     *
     * 区分只为**文案**（"正在连接" vs "正在打开"），不做两套代码路径 ——
     * 两套路径迟早会出现"一边有超时、另一边没有"这种最典型的漂移。
     *
     * ## 顺序为什么是"先 connect 再导航"（不能反过来）
     *
     * 反过来的话栏位会先跳到一个"尚未连接"的远程路径，界面闪一下错误
     * （「网络存储尚未连接」），然后才恢复。用户看到的是"点了一下报错又好了"。
     *
     * ## ⚠️ 0.1.26：「复用会话」**不等于**「回到此前目录」
     *
     * 实测（模拟器 + 本机自建 FTP，见 `docs/T12-REMOTE-READ.md` §1 第 ⑦ 步）：
     *
     * ```
     * 栏位在 /subdir → 切到本地栏 → 点「后台连接」里的同一条
     *   ⇒ [RemoteStage] [建连] 复用已有连接（不重复登录）root=/  耗时=0ms   ← 会话确实复用了 ✅
     *   ⇒ [RemoteOpen] 打开成功：4 项，导航到 RemotePath(path=/)          ← 落在这个配置的**根** ⚠️
     * ```
     *
     * **⇒ 会话复用是成立的**（不重复登录、耗时 0ms、`isAlive()` 探活通过）；
     * **但栏位落在该配置的根**，不是断开前的 `/subdir`。
     *
     * ## 为什么本类做不到"回到此前目录"
     *
     * 本类只知道"哪个栏位"（`onOpenLocation` 由宿主决定）与"哪条配置"，
     * **不持有任何栏位的导航历史** —— 那是 `DualPaneNavigator` 的职责。
     * 要"回到此前目录"必须新增一个**"每栏上次目录"的记录点**，而它要先回答
     * 一个本类无法决定的问题：**断开之后，那个"上次目录"还算不算数？**
     *
     * ⇒ 用户本轮**没有**要求这一条（他要求的是"恢复会话"），因此**留待下轮**。
     *
     * **⚠️ 这条注释存在的理由（以及一个必须说准的事实）**：
     *
     * 本轮（t12）的分段定位表里曾把它写成"KDoc 承诺『回到此前目录』→ 未做到"。
     * **而 `grep` 全仓的结果是：本类的 KDoc 从未写过那句话。**
     * 它当时只出现在**任务书与链路表**里 —— 是"期望"，不是"代码的承诺"。
     *
     * **⇒ 这个区别很重要**：
     * - "注释与实现不符" ⇒ 两边都写过，去改注释或改实现；
     * - **"只有文档里写过"** ⇒ **代码从未承诺**，要做的是**把期望本身写清边界**
     *   （也就是这一节），而不是去"修"一段不存在的承诺。
     *
     * 报"注释与实现不符"之前，**先 `grep` 那句注释是不是真的在代码里** ——
     * 否则会去修一个不存在的东西（本轮差点这样）。
     *
     * ## 用户第 ① 条：**成功且拿到目标目录之后才关栏**
     *
     * 本轮把"关侧栏"从"点击时"移到了"成功时"，并且**空目录也算成功**：
     * 判据是 `RemoteConnectResult.Ok`（服务器回了一个有效根目录），
     * 不是"列表非空"。空目录在 `Ok` 里是 `entries = []`，与"卡住"毫无关系 ——
     * 拿"列表非空"当成功判据会让空目录被当成失败并弹一条错误，那是本轮**不能**
     * 犯的错（用户明确写了"空目录也算成功"）。
     *
     * @param config 被点的那条配置。
     */
    fun openStore(config: RemoteConfig) {
        actionTarget = null
        // ── 0.1.24 t7：**同一条正在打开 ⇒ 直接返回，不重复发起** ─────────────
        //
        // 用户连点同一行（手抖 / 以为没点上）时，改前会 cancel 上一支再起一支 ——
        // 效果上没错，但代价是**多一次握手**，而服务器那边会看到两次登录
        // （FTP 的 `dele`/`QUIT` 堆积、SMB 的两个 session）。对只允许单连接的家用 NAS
        // 这会直接失败（"too many connections"）。
        //
        // 判据是 `phaseOf(id) != null`（Connecting **或** Listing 都算进行中）：
        // 若已经进到 Listing 却允许重进，用户会在"正在读目录"时再发一次 list。
        if (phaseOf(config.id) != null) {
            PrivilegeLog.debug(TAG_OPEN, "「${config.displayName}」正在打开中，忽略重复点击")
            return
        }
        // 点另一条 ⇒ 撤掉上一条的请求（用户第 ④ 条：旧请求不能覆盖新选择）。
        openJob?.cancel()
        val epoch = ++openEpoch
        val reused = RemoteConnectionManager.isConnected(config.id)
        openState = OpenState.Connecting(config, reuse = reused, startedAt = System.currentTimeMillis())
        PrivilegeLog.debug(
            TAG_OPEN,
            "点击存储「${config.displayName}」协议=${config.protocol.key} reuse=$reused epoch=$epoch",
        )
        openJob = scope.launch {
            // 激活项在这里设（不是点击前）：设置页 / 侧栏两处入口都走这条路，
            // 保证"路由到哪条存储"与"用户点了哪条"永远一致。
            RemoteStoreStore.setActive(config.id)
            val connectStartedAt = System.nanoTime()
            // ── 第 ①②③ 条：建连 / 复用 ──────────────────────────────────
            //
            // `connect` 自己带超时（见 `RemoteConnectionManager.connect` +
            // `RemoteStageRunner`）：它到点必返回，因此这里不需要再套一层。
            // 唯一的例外是**调用方被取消** —— 那条路径以 CancellationException
            // 抛出，这里原样放行，**不能**翻译成"失败"（取消不是失败，
            // 用户第 ④ 条连点另一条时走的就是这条路）。
            val connectResult = try {
                RemoteConnectionManager.connect(config)
            } catch (e: kotlinx.coroutines.CancellationException) {
                RemoteStageLog.cancelled(RemoteStage.CONNECT, config.id, connectStartedAt)
                throw e
            }
            if (!isCurrent(epoch, config.id)) return@launch
            when (connectResult) {
                is RemoteConnectResult.Ok -> {
                    val target = remoteRootLocation(config, connectResult.root)
                    // ── 0.1.24 t7：**先切段，再列目录** ────────────────────────
                    //
                    // 顺序不能反：
                    // - 先切 ⇒ 用户在"建连完成 → 列表出来"这整段看到「正在读取目录…」；
                    // - 后切（列完才切成 Listing）⇒ 那一帧直接变 Idle（或 Failed），
                    //   **Listing 永远不可见** ⇒ 等于没实现这一段。
                    //
                    // ⚠️ 也**不做人为延迟**让它"更可见" —— 用户硬要求不要为了动画拖时间。
                    // 正确做法是"不抹掉这个态"：它该多长就多长，短到合成在同一帧里
                    // 也没关系（那是真实耗时，不是被我们藏了）。
                    if (isCurrent(epoch, config.id)) {
                        openState = OpenState.Listing(config, System.currentTimeMillis())
                    }
                    // ── 第 ①⑤ 条：**取得可展示的目标目录** ──────────────────
                    //
                    // 建连成功只说明握手 / 认证过了；用户点存储的期望是"看到列表"。
                    // 因此这里**先 list 一次**再关栏 —— 这一跳就是分段定位表里的
                    // 「首次列目录」，它的超时在 `RemoteFileRepository.list` 里。
                    //
                    // 为什么把这次 list 显式放在这里（浏览器进去之后自己也会发一次）：
                    // 1. 只有 list 成功（含空目录）才能证明"这条链路真的可用"，
                    //    用户第 ① 条要求"取得可展示的目标目录后"才关栏；
                    // 2. 失败时我们可以**把侧栏留着**并给出原因，而不是让用户
                    //    看到侧栏关掉、栏位里一条"读取目录失败"（那正是改前的观感）。
                    //
                    // 代价：成功时会多一次 list —— 但浏览器的 `load()` 有保留区
                    // （`BrowserContentRetention`），而这次 list 的结果正是它要的答案；
                    // 一次几十毫秒的往返换取"失败时侧栏不飞走"，这个交换是划算的。
                    val listing = listTarget(config, target)
                    if (!isCurrent(epoch, config.id)) return@launch
                    if (listing.isFailure) {
                        failOpen(config, listing.exceptionOrNull().orEmptyText(), epoch)
                        return@launch
                    }
                    PrivilegeLog.debug(
                        TAG_OPEN,
                        "打开成功「${config.displayName}」：${listing.getOrNull()?.size ?: 0} 项，导航到 $target",
                    )
                    openState = OpenState.Idle
                    // 用户第 ① 条：**到这一步**才导航 + 关栏（两者同一帧）。
                    onOpenLocation(target)
                    onOpened()
                }
                is RemoteConnectResult.Failed -> failOpen(config, connectResult.message, epoch)
            }
        }
    }

    /**
     * 重试（用户第 ② 条"给可理解的原因**或重试入口**"）。
     *
     * 就是再走一遍 [openStore]：失败态里存着那条配置对象，不需要调用方
     * 再去找一遍（侧栏的行内「重试」按钮只有这一段状态，拿不到列表项）。
     */
    fun retryOpen() {
        val failed = openState as? OpenState.Failed ?: return
        openStore(failed.config)
    }

    /** 回包是否是**当前**这一次点击的（用户第 ④ 条：旧请求不能覆盖新选择）。 */
    private fun isCurrent(epoch: Int, id: String): Boolean {
        if (epoch != openEpoch) {
            PrivilegeLog.debug(TAG_OPEN, "丢弃过期回包 id=$id epoch=$epoch（当前 $openEpoch）")
            return false
        }
        return true
    }

    /** 记一次打开失败（保留侧栏 + 给出可理解的原因；用户第 ② 条）。 */
    private fun failOpen(config: RemoteConfig, reason: String, epoch: Int) {
        if (epoch != openEpoch) return
        openState = OpenState.Failed(config, reason)
        PrivilegeLog.warn(TAG_OPEN, "打开失败「${config.displayName}」：$reason")
        // Snackbar 仍发一条（用户可能已经关掉侧栏去看别的地方），但**它不是
        // 唯一的反馈**：侧栏那一行会显示同样的原因（见 `SidebarNetworkGroup`）。
        onMessage("连接失败：$reason")
    }

    /**
     * 取一次目标目录（**只为验证"这条链路可用"**，结果交给浏览器去复用）。
     *
     * 走的是与浏览器**完全相同**的那条仓库（`RemoteRouterRepository` 的子集：
     * 这里直接造 `RemoteFileRepository`，因为它已经带了超时与分段日志）。
     * 这样"侧栏说能进"与"浏览器真的能列"评价的是同一件事。
     *
     * **不返回 `null`**：拿不到列表也是一种结局（失败），必须能被 `Failed` 表达 ——
     * "没有结论"与"失败"混成一个 `null` 会让调用点写两层判空，而最终总有一层忘了。
     */
    private suspend fun listTarget(
        config: RemoteConfig,
        target: com.cufiles.core.FileLocation,
    ): Result<List<com.cufiles.data.FileEntry>> {
        val repo = com.cufiles.data.remote.RemoteFileRepository(config = config)
        return when (val result = repo.list(target)) {
            is com.cufiles.data.FileResult.Ok -> Result.success(result.value)
            is com.cufiles.data.FileResult.Failed -> Result.failure(result.error)
        }
    }

    /** 异常 / 错误 → 一句能放进侧栏那一行的原因（不碰凭证）。 */
    private fun Throwable?.orEmptyText(): String = when (this) {
        null -> "目标目录读不到（服务器没有返回列表）"
        is com.cufiles.data.remote.RemoteError -> userMessage
        is com.cufiles.data.FileOperationError -> userMessage()
        else -> message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName
    }

    /**
     * 取消一条后台连接。
     *
     * 用户原话：*「可以取消连接，取消后对应栏位切到设备存储」*。
     * 这里只负责关连接 + 清激活项；**导航回设备存储由 [onDisconnected] 的
     * 实现方做**（本类不知道界面结构）。
     */
    fun disconnect(config: RemoteConfig) {
        // ── 0.1.24 t7：按 configId **精确**断开花落（四步，顺序刻意）──────────
        //
        // 用户硬要求：断开后「从"后台连接"移除 A，但**保留"网络存储"里的保存配置**」，
        // 且「A 尚未完成的请求不得把已经回本的栏拉回远端」。
        //
        // ① **先结束加载态**：若断的正是当前打开流程的那条，不能停在
        //    Connecting/Listing（用户点了断开却还在转圈，是最刺眼的一种）。
        if (openState.configOrNull()?.id == config.id) {
            openState = OpenState.Idle
        }
        // ② **代次递增**：所有在途回包（含首次列目录与后续 list）此后
        //    `isCurrent(epoch, id)` 一律 false ⇒ 丢弃并打日志 ⇒ **不导航、不关栏、
        //    不改 openState**。这是"迟到回调不能把栏拉回远端"的**唯一**机制
        //    （取消 job 不够：协程可能已经跑进不可中断的阻塞段）。
        openEpoch++
        openJob?.cancel()
        openJob = null
        // ③ **遗忘会话根**：新会话的根要重新取（chroot 配置改了、服务器换了，
        //    实际根都会变）。忘了这一步，重连后还用旧会话的根做边界判断。
        RemoteSessions.forget(config.id)
        scope.launch {
            RemoteConnectionManager.disconnect(config.id)
            // 如果取消的正是当前激活的那条，清掉激活项（否则路由仓库会拿着
            // 一个没有连接的配置去列目录，每次都触发自动重连）。
            if (RemoteStoreStore.activeConfig.value?.id == config.id) {
                RemoteStoreStore.setActive(null)
            }
            // ④ **只移除会话，不删配置**：`RemoteStoreStore` 完全不碰 ——
            //    用户要能重新连接这条「网络存储」。
            onMessage("已断开「${config.displayName}」")
            onDisconnected(config)
        }
    }

    /** [OpenState] 里的配置（没有 / Idle ⇒ `null`）。 */
    private fun OpenState?.configOrNull(): RemoteConfig? = when (this) {
        is OpenState.Connecting -> config
        is OpenState.Listing -> config
        is OpenState.Failed -> config
        else -> null
    }
}

/**
 * 创建并记住一个 [RemoteStoreController]。
 *
 * `remember` 的 key 是三个回调：调用方通常传 lambda，如果每次都新建实例，
 * 对话框状态会在每次重组时被重置（表现是"刚打开就自己关了"）。
 * 用 `remember` + 稳定的回调引用即可避免 —— 调用方应保证回调不随重组变化
 * （例如传方法引用或 `remember` 过的 lambda）。
 */
@Composable
fun rememberRemoteStoreController(
    onOpenLocation: (com.cufiles.core.FileLocation) -> Unit,
    onMessage: (String) -> Unit,
    onDisconnected: (RemoteConfig) -> Unit,
    /**
     * 打开成功（**已经取得可展示的目标目录之后**）的收尾动作。
     *
     * 用户第 ① 条：*「侧栏先保持打开并显示"正在连接"；成功且取得可展示的目标目录后
     * 才自动关栏」* —— 关栏这件事**只有宿主知道怎么做**（`setSidebarOpen` 在
     * `BrowserScreen` 里，状态由导航层持有），所以从这里回调出去。
     *
     * 默认 `{}`：设置页之类**没有侧栏**的入口不传即可（不传的后果只是"不关栏"，
     * 本来就是没有的东西）。已登记在 `DefaultCallbackGuardTest` 的
     * `EmptyCallbackAllowlist` 里并写明理由 —— 见那里的条目。
     */
    onOpened: () -> Unit = {},
): RemoteStoreController {
    // 用 `remember` 而不是 `rememberSaveable`：对话框的打开状态不需要跨进程恢复
    // （用户重进 App 时不应该看到一个半开的凭证界面）。
    val scope = rememberCoroutineScope()
    return remember(scope, onOpenLocation, onMessage, onDisconnected, onOpened) {
        RemoteStoreController(
            scope = scope,
            onOpenLocation = onOpenLocation,
            onMessage = onMessage,
            onDisconnected = onDisconnected,
            onOpened = onOpened,
        ).apply {
            // 测试结果的 toast 与"保存/删除/连接"的提示共用宿主那条 Snackbar：
            // 两者都是"这条网络存储的一次操作结果"，用户不需要区分来源。
            // （见 [toastSink] 里"为什么不直接复用 onMessage"的说明 —— 这里最终
            // 还是接到了同一个出口，因为宿主只提供了一个 Snackbar。）
            toastSink = onMessage
        }
    }
}

/**
 * 把网络存储的三块界面一次性挂到组合上（侧栏 / 设置页只需写这一行）。
 *
 * ## 为什么集中在这里
 *
 * 三块界面共享 [RemoteStoreController] 的状态机（"开一个就关另一个"）。
 * 分散挂的话，一旦某个入口漏挂一个，就会出现"点了加号什么都没发生"
 * （因为 `editing` 被设了但没人渲染它）。
 *
 * ## 1.6.0（用户第 ② 条）：为什么签名变成 `BoxScope.` 扩展
 *
 * 凭证界面从**独立 `Dialog`** 改成了**组合内的形变浮窗**（[CuMorphPopup]）：
 * 它要按 window 坐标绝对摆放，并从一个矩形（被点的协议选项）长出来。
 * `GlassPopup` / `GlassTransformPopup` / 我们的 `CuMorphPopup` **都是
 * `BoxScope` 扩展**（miuix 的浮层全部如此：它们要在整屏宿主里定位，
 * 详见 `ui/glass/GlassMenu.kt` 的"面板要登记到 root 层"）。
 *
 * 因此宿主必须是 `BoxScope`。`BrowserScreen` 挂载点的外层正是
 * `Box(modifier.fillMaxSize())`（`BrowserScreen.kt` 第 614 行），
 * 编译器会替我们保证这一点 —— 若将来有人把它挪到非 BoxScope 里，
 * **编译期就会报错**，而不是运行时"浮窗长在奇怪的位置"。
 *
 * 长按动作面板使用独立的 Miuix 宿主，退出后释放。
 */
@Composable
fun BoxScope.RemoteStoreHost(controller: RemoteStoreController) {
    OneDriveHost(controller)
    controller.removing?.let { config ->
        RemotePickerHost {
            StoragePrompt("移除网络存储", "将从侧栏移除「${networkRowTitle(config)}」并清除本机凭证。远端文件会保留。",
                "移除", onDismiss = { controller.finishDelete(false) }, onConfirm = { controller.finishDelete(true) })
        }
    }

    // ── ① 协议选择浮层（形变起点 = 加号）────────────────────────────────
    //
    // 1.5.0 起它在侧栏里（从加号长出来），由 `SidebarScreen` 自己挂；
    // 这里只保留**没有侧栏宿主**的调用点（目前没有，但 `RemoteStoreController`
    // 是公共 API，留着这一条让"只想要控制器"的调用方也能用）。
    if (controller.pickerVisible) {
        RemoteProtocolPickerPopup(
            show = true,
            anchorBounds = controller.credentialAnchor,
            onDismiss = controller::dismissPicker,
            onPick = { protocol, rect -> controller.pickProtocol(protocol, rect) },
        )
    }

    // ── ② 凭证界面：**形变浮窗**（从被点的协议选项长出来 / 收回那里）────────
    controller.editing?.takeUnless { it.protocol == RemoteProtocol.ONEDRIVE }?.let { editing ->
        RemotePickerHost {
            CuRemoteCredentialPopup(
                anchorBounds = controller.credentialAnchor,
                initial = editing,
                isNew = controller.editingIsNew,
                onDismiss = controller::dismissEditing,
                onSaved = controller::onSaved,
                onToast = { message -> controller.toastSink(message) },
            )
        }
    }

    // ── ③ 长按动作面板（0.1.77：glass 底部面板 + 退场保留内容）──────────────
    //
    // `CuGlassBottomSheet` 需要在 `show=false` 期间继续组合才能播完退场弹簧；
    // 而调用方在 `dismissActions()` 时会把 `actionTarget` 清掉 ⇒ 这里像属性弹窗一样
    // 把「显隐」与「保留的目标」分开：关闭后等 `onDismissed` 再清 `heldActionTarget`。
    var heldActionTarget by remember { mutableStateOf<RemoteConfig?>(null) }
    val actionTargetNow = controller.actionTarget
    SideEffect {
        if (actionTargetNow != null) heldActionTarget = actionTargetNow
    }
    val actionsVisible = actionTargetNow != null
    val sheetTarget = actionTargetNow ?: heldActionTarget
    if (sheetTarget != null) {
        RemotePickerHost {
            RemoteStoreActionsSheet(
                visible = actionsVisible,
                config = sheetTarget,
                onDismiss = controller::dismissActions,
                onDismissed = {
                    if (controller.actionTarget == null) heldActionTarget = null
                },
                onEdit = { controller.edit(sheetTarget) },
                onDelete = { controller.delete(sheetTarget) },
                onConnect = {
                    controller.dismissActions()
                    controller.openStore(sheetTarget)
                },
            )
        }
    }

}
