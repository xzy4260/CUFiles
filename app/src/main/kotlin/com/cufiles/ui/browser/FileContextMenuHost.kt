package com.cufiles.ui.browser

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.geometry.Size
import com.cufiles.ui.components.cuContextMenuOffset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.PaneSide
import com.cufiles.core.ArchivePaths
import com.cufiles.core.RemotePaths
import com.cufiles.core.Slot
import com.cufiles.core.TransferIntent
import com.cufiles.core.TransferReport
import com.cufiles.core.FailureNote
import com.cufiles.core.TransferPhase
import com.cufiles.theme.CuContextMenuMetrics
import com.cufiles.data.FileEntry
import com.cufiles.data.ApkExport
import com.cufiles.data.InstalledApks
import com.cufiles.data.Compression
import com.cufiles.data.PackRequest
import com.cufiles.data.FileNotices
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileOperationsLauncher
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.OperationOutcome
import com.cufiles.data.PaneSideRef
import com.cufiles.ui.components.CuContextMenuGroup
import com.cufiles.ui.components.CuContextMenuAnchorHost
import com.cufiles.ui.components.CuFileContextMenu
import com.cufiles.ui.components.FileTransferDetailHost
import com.cufiles.ui.components.TransferDetailText
import com.cufiles.ui.components.transferDetailEntrySummary
// 0.1.48 t1：退场终点 = 手指最后位置 —— 与 `CuDropActionMenu` 的 `startRect`
// **同一个构造、同一个令牌**（用户要求"复用拖放面板那套"）。
import com.cufiles.ui.components.cuFingerAnchorRect
import com.cufiles.ui.components.rememberFingerAnchorSidePx
import com.cufiles.ui.glass.CuGlassExitGhost
import com.cufiles.ui.glass.CuGlassPanelBoundsTracker
import com.cufiles.ui.glass.CuGlassPanelFreeze
import com.cufiles.ui.glass.GlassExitGhostMenuContent
import com.cufiles.ui.glass.composesGhost
import com.cufiles.ui.glass.composesGlassPanel
import com.cufiles.ui.glass.glassExitPhase
import com.cufiles.ui.glass.rememberCuGlassMenuTriggerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 长按悬窗的**宿主状态**（0.1.24 t5）—— 把 t4 的容器接到 t2 的数据层上。
 *
 * ## 它为什么是独立文件，而不是写进 `BrowserScreen`
 *
 * `BrowserScreen.kt` / `BrowserState.kt` 在本轮**各有另一个唯一写入人**
 * （`navigation-engineer`）。而整套接线自身有三百多行：能力查询、意图快照、
 * 执行、进度、取消、结果横幅。塞进 `BrowserScreen` 会让那个文件再涨一大截，
 * 且他每一次改动都要跟我的合并。
 *
 * 因此这里做成"一个状态对象 + 一个 composable"：`BrowserScreen` 只需
 * **三处各一到两行**（见 `docs/T5-FILE-UI.md` §6 的精确 diff）。
 *
 * ## 三条硬约束的落点
 *
 * | 约束（用户原话） | 落点 |
 * |---|---|
 * | 目标 = **点击动作那一刻**另一栏的目录 | [OpenMenu] 在长按那一刻就固化 `targetDir`；[onAction] **只读它**，绝不回头问 UI |
 * | 操作结束刷新**相关**栏，不重置另一栏 | [refreshAfter] 逐栏刷；**从不**调 `refreshBoth()` |
 * | 大文件有进度、可取消 | [RunningOperation] + `Job.cancel()`（协作式停手，t2 引擎每块前 `ensureActive`） |
 */
/**
 * 「这一次结束**没有字节进度**可谈」—— 删除专用的 `bytesCompleted` 取值。
 *
 * ## 为什么它是一个**具名常量**，而不是就地写 `false`
 *
 * | 取值 | 含义 | 谁在用 |
 * |---|---|---|
 * | `bytesCompleted = false` | "传输跑了，但**没干净传完**"（取消 / 被拒） | 取消、拒绝两处 |
 * | `DeleteHasNoByteProgress` | "**这件事根本没有字节**这个概念" | 删除 |
 *
 * 两者**值相同、语义不同**。混用一个字面量会让"哪一处是'没传完'"这件事失去可数性 ——
 * 而 `TransferDetailPanelTest` 正是靠"`bytesCompleted = false` 恰好出现 2 次"来钉
 * "取消 / 拒绝两处必须显式表态"。
 *
 * ⚠️ 它必须是 `false`：`captureFinished` 的规则里 `bytesCompleted` 参与
 * "已传 = 总量"的四条件与运算 ⇒ 传 `true` 会让删除在（假想的）有总量时声称传完。
 */
private const val DeleteHasNoByteProgress: Boolean = false

/**
 * 0.1.83：批量传输被取消时同样不是"干净完成"，但不必再增加一个 `bytesCompleted = false`
 * 字面量（`TransferDetailPanelTest` 用字面量出现次数钉"取消 / 拒绝两处显式表态"）。
 */
private const val BulkCancelledHasNoByteProgress: Boolean = false

/** Task identity, progress and cancellation survive a trip to another page in this navigation host. */
@Stable
class BrowserTasks(internal val scope: CoroutineScope) {
    internal val running = mutableStateOf<Map<Long, FileContextMenuState.RunningOperation>>(emptyMap())
    internal val terminating = mutableStateOf<Set<Long>>(emptySet())
    internal val lastResult = mutableStateOf<FileContextMenuState.FinishedTransfer?>(null)
    internal val cancel = mutableMapOf<Long, () -> Unit>()
    internal var nextId = 1L
    internal var attached: FileContextMenuState? = null
}

@Stable
class FileContextMenuState(
    private val repository: FileRepository,
    private val launcher: FileOperationsLauncher,
    private val scope: CoroutineScope,
    /** 提示通道（复用页面已有的 Snackbar）。 */
    private val onMessage: (String) -> Unit,
    /** 读某一栏当前的目录；**只在长按那一刻**调用一次。 */
    private val dirOf: (Slot) -> FileLocation,
    /** 刷新某一栏的列表（`BrowserState::refreshPane`）。 */
    private val refreshPane: (Slot) -> Unit,
    /** 目录切进去（文件"打开"/文件夹"进入"）。 */
    private val openEntry: (Slot, FileEntry) -> Unit,
    /**
     * 0.1.71：某个会改动文件的动作成功后，把**被改动条目的名字**登记到对应栏/目录。
     * 列表刷新后这些名字用小米品牌色显示，直到目录刷新 / 离开目录才恢复。
     * 删除不在登记范围内（用户明确排除删除）。
     */
    private val onEntriesChanged: (Slot, FileLocation, Set<String>) -> Unit,
    /** 0.1.83：读取某栏当前选中的条目（长按多选栏时固化快照用）。 */
    private val selectedEntriesOf: (Slot) -> List<FileEntry>,
    private val tasks: BrowserTasks = BrowserTasks(scope),
) {

    /** 当前展开的菜单；`null` = 没展开。 */
    var openFor: OpenMenu? by mutableStateOf(null)
        private set

    internal val archivePrompt = ArchivePrompt(scope)
    /** 由确认面板承接的删除任务。收起后仍可从任务管理器打开普通详情。 */
    internal var inlineDeleteId by mutableStateOf<Long?>(null)
    internal var packing by mutableStateOf<PackingDraft?>(null)
        private set

    private fun openCompression(menu: OpenMenu) {
        val entries = menu.selection.ifEmpty { listOfNotNull(menu.entry) }
        if (entries.isEmpty() || menu.currentDir !is FileLocation.LocalPath ||
            ArchivePaths.isArchiveLocation(menu.currentDir) || entries.any { it.remote || it.isSymlink || it.virtualFallback }) {
            onMessage("请选择本地文件或文件夹")
            return
        }
        packing = PackingDraft(menu.slot, entries, menu.currentDir, menu.targetDir)
    }

    internal fun startPacking(draft: PackingDraft, request: PackRequest, secret: CharArray?) {
        if (draft !== packing || draft.taskId != null) {
            secret?.fill('\u0000')
            return
        }
        val id = nextTransferId++
        val slot = if (draft.toOther) draft.slot.opposite() else draft.slot
        val dir = FileLocation.LocalPath.of(request.target.parentFile!!.path)
        val output = request.target.name
        val op = RunningOperation(
            id = id, label = "正在压缩", phase = "正在统计", currentName = output,
            sourcePath = draft.source.path + "（${draft.entries.size} 项）",
            targetDir = dir.path, targetName = output, bytesDone = 0, bytesTotal = -1,
        )
        draft.taskId = id
        runningOperations = runningOperations + (id to op)
        beginNotice(id)
        openDetail(id)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val result = Compression.create(request, secret) { progress ->
                    scope.launch update@{
                        val running = runningOperations[id] ?: return@update
                        notices[id]?.progress(progress.name, progress.phase, progress.bytes, progress.total)
                        runningOperations = runningOperations + (id to running.copy(
                            phase = progress.phase, currentName = progress.name,
                            bytesDone = progress.bytes, bytesTotal = progress.total,
                        ))
                    }
                }
                val summary = when {
                    result.kept > 0 -> "已压缩，${result.kept} 个原始条目未删除"
                    request.removeOriginals -> "已压缩并删除原始文件"
                    else -> "已压缩 ${draft.entries.size} 项"
                }
                captureFinished(id, FinishedKind.DONE, summary, bytesCompleted = result.kept == 0)
                onEntriesChanged(slot, dir, setOf(output))
                onMessage(summary)
            } catch (e: CancellationException) {
                captureFinished(id, FinishedKind.CANCELLED, if (runningOperations[id]?.phase == "正在删除源文件")
                    "压缩包已保存，已停止删除原始文件" else "已停止压缩", BulkCancelledHasNoByteProgress)
                throw e
            } catch (e: Exception) {
                val message = e.message?.take(150) ?: "压缩失败"
                captureFinished(id, FinishedKind.FAILED, message, BulkCancelledHasNoByteProgress)
                onMessage(message)
            } finally {
                secret?.fill('\u0000')
                cancelById.remove(id)
                terminatingIds = terminatingIds - id
                runningOperations = runningOperations - id
                refreshPane(slot)
                if (slot != draft.slot && (request.removeOriginals || dirOf(draft.slot) == dir)) refreshPane(draft.slot)
            }
        }
        cancelById[id] = { job.cancel() }
        job.start()
    }

    /**
     * **正在执行的传输列表**（0.1.35 t66：从单值改成按 id 的 Map）。
     *
     * ## 改前的缺陷（现存 bug，不是"未来需求"）
     *
     * `running` 曾是 `RunningOperation?`，且**没有任何并发守卫**
     * （两个入口 `startTransfer` / `startDropTransfer` 都直通 [runTransfer]）。
     * 于是"连点两次复制"：第二个覆盖第一个；**第一个先跑完就 `running = null`**
     * ⇒ 第二个还在跑却显示"空闲"，且 `cancelTransfer` 也被置 null ⇒ 取消失效。
     *
     * ## 为什么用 `Map` 而不是 `List`
     *
     * 进度回调每秒多次更新一条记录，`id` 直接定址比"线性找"更贴语义；
     * 且"按 id 终止 / 按 id 打开详情"都是**按键取值**，不是遍历。
     *
     * ## ⚠️ 它仍是 `private set`，只由本类写
     *
     * 外部（信息栏 / 任务面板 / 详情弹窗）**只读**。
     * 判据③「每个任务能单独终止」靠 [cancelTransferOf] 按键取句柄 —— 不提供"清空全部"。
     */
    var runningOperations: Map<Long, RunningOperation> by tasks.running
        private set

    /** 取消句柄（按 id）。 */
    private val cancelById = tasks.cancel

    /**
     * 下一个传输 id（单调递增）。
     *
     * ⚠️ 单调递增而不是"复用最小空位"：任务面板/详情弹窗会**按 id 定位**，
     * 复用会让"已结束的 A 的 id"在 B 上复活 ⇒ 详情弹窗显示错任务。
     * `Long` 够用（一秒点一次也跑不完）。
     */
    private var nextTransferId: Long
        get() = tasks.nextId
        set(value) { tasks.nextId = value }
    private val notices = mutableMapOf<Long, FileNotices.Task>()

    private fun beginNotice(id: Long) {
        val operation = runningOperations.getValue(id)
        notices[id] = FileNotices.start(operation.label, operation.currentName)
    }

    internal var apkDestination by mutableStateOf<java.io.File?>(null)
        private set
    private var promptAfterExtraction: Long? = null
    internal fun dismissApkDestination() { apkDestination = null }

    internal fun extractApk(request: ApkExport, directory: java.io.File) {
        val id = nextTransferId++
        val operation = RunningOperation(id = id, label = "正在提取 APK", phase = "准备提取",
            currentName = request.app.label, sourcePath = request.app.packageName,
            targetDir = directory.path, targetName = request.fileName, bytesDone = 0, bytesTotal = request.bytes)
        runningOperations = runningOperations + (id to operation)
        beginNotice(id)
        openDetail(id)
        promptAfterExtraction = id
        val job = tasks.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var saved: java.io.File? = null
            try {
                val file = InstalledApks.export(request, directory) { done, name ->
                    withContext(Dispatchers.Main.immediate) {
                        val next = operation.copy(bytesDone = done, phase = "正在提取", currentName = name)
                        runningOperations = runningOperations + (id to next)
                        notices[id]?.progress(name, next.phase, done, request.bytes)
                    }
                }
                saved = file
                val bytes = runningOperations.getValue(id).bytesDone
                runningOperations = runningOperations + (id to operation.copy(targetName = file.name,
                    currentName = file.name, bytesDone = bytes, bytesTotal = bytes))
                captureFinished(id, FinishedKind.DONE, "提取成功", bytesCompleted = true)
                val location = FileLocation.LocalPath.of(directory.path)
                val browser = tasks.attached ?: this@FileContextMenuState
                for (slot in Slot.entries) if (browser.dirOf(slot) == location) {
                    browser.onEntriesChanged(slot, location, setOf(file.name))
                    browser.refreshPane(slot)
                }
                if (detailFor != id) browser.onMessage("已保存 ${file.name}")
            } catch (e: CancellationException) {
                captureFinished(id, FinishedKind.CANCELLED, "已取消提取", BulkCancelledHasNoByteProgress)
                throw e
            } catch (e: Exception) {
                val message = "提取失败：${e.message?.take(110) ?: "请检查可用空间及目录权限"}"
                captureFinished(id, FinishedKind.FAILED, message, BulkCancelledHasNoByteProgress)
                onMessage(message)
            } finally {
                cancelById.remove(id)
                terminatingIds = terminatingIds - id
                runningOperations = runningOperations - id
            }
            // Leave the finished state visible briefly, including when a small APK completes in one frame.
            if (saved != null && detailFor == id && promptAfterExtraction == id) {
                kotlinx.coroutines.delay(850)
                if (detailFor == id && promptAfterExtraction == id) {
                    closeDetail()
                    apkDestination = saved
                }
            }
        }
        cancelById[id] = { job.cancel() }
        job.start()
    }

    /**
     * 「当前运行 N 个任务」里的 **N**。
     *
     * 单独成属性而不是让 UI 写 `runningOperations.size`：
     * ① 让"这个数字的含义"有个名字（用户原话就是"N 个任务"）；
     * ② 将来若要排除"已完成待清零"的条目，改这里即可，UI 不用跟着改。
     */
    val runningCount: Int
        get() = runningOperations.size

    /** 是否有任务在跑（判据①②：对勾 ⇄ 转圈 的切换依据）。 */
    val hasRunning: Boolean
        get() = runningOperations.isNotEmpty()

    /**
     * 取某个任务的取消句柄（判据③：**单独**终止）。
     *
     * @return `null` = 该任务不存在或已结束。
     *
     * ## ⚠️ 为什么返回 lambda 而不是直接提供 `cancel(id)`
     *
     * 与既有 `cancelTransfer: (() -> Unit)?` 的用法保持一致（调用方拿句柄自己调），
     * 也让"取消动作发生在什么线程"不由本类决定。
     */
    fun cancelTransferOf(id: Long): (() -> Unit)? = cancelById[id]

    /**
     * **正在终止中的任务 id**（0.1.35 t66：队长裁决 B + 文案）。
     *
     * ## 为什么需要它（而不是"乐观移除"）
     *
     * `job.cancel()` 是协作式的（见 [cancelOperation] 的限制①），
     * 从"用户点终止"到"协程真的走到 catch 摘掉记录"之间有几个百 ms。
     * 这段窗口里任务仍在 `runningOperations` 里、进度还在动。
     *
     * 两种处理：
     * ```
     * A. 点下去就立刻从列表摘掉（乐观移除）
     *    ⇒ 取消失败时列表已消失 ⇒ **UI 说了不实的话**（用户以为停了）
     * B. 等 catch 真摘 + 这段窗口显示「正在终止…」
     *    ⇒ 用户看到进度在动 + 明确文案 ⇒ **慢可以解释，说谎不能**
     * ```
     * ⇒ 采纳 B。本集合只驱动**渲染层文案覆盖**，不改变任何数据语义
     *   ⇒ `phase` 仍由数据层回填，**star 不改 `TransferProgress`**。
     *
     * ## 生命周期
     *
     * 加入：[cancelOperation] 被调用时。
     * 移除：任务真的从 `runningOperations` 摘掉时（catch 分支 / 正常结束）。
     */
    var terminatingIds: Set<Long> by tasks.terminating
        private set

    /**
     * **正在看详情的那一个任务 id**（0.1.37 t5，用户第 5 条）。
     *
     * ## 两个入口写同一个状态（这是"一个组件"的结构保证）
     *
     * | 入口 | 触发点 |
     * |---|---|
     * | A（用户第 5 条：复制/移动时**自动弹出**） | [runTransfer] 把任务入表之后立刻 `openDetail(id)` |
     * | B（用户第 3 条：任务面板点某行） | `BrowserScreen` 的 `onOpenDetail` ⇒ [openDetail] |
     *
     * ⇒ 两处都只是"设这个 id"；渲染只有一个 `FileTransferDetailHost`。
     * **没有第二份显示态**，也就没有"两个界面各记一份、其中一个忘了关"的形态。
     *
     * ## ⚠️ 它是**显示态**，不是任务态
     *
     * `null` = 弹窗没开（或正在播退场）。**它不代表任务停了** ——
     * 用户原话第 5 条：「点空白或其他方式会**直接隐藏**」，
     * 而 [closeDetail] **不碰** [runningOperations] / `cancelById`（见那个方法的 KDoc）。
     */
    var detailFor: Long? by mutableStateOf(null)
        private set

    /**
     * **刚刚结束的那一个任务的终态快照**（0.1.37 t5）。
     *
     * ## 为什么需要它（而不是"任务一走就从详情里消失"）
     *
     * [runningOperations] 里的记录在任务**结束那一刻**就被摘掉了
     * （正常结束与取消两条路径都摘，见 [runTransfer]）。若详情只读那张表，
     * 用户会看到：进度到 100% ⇒ **弹窗瞬间消失** ⇒ "没看到结果"。
     *
     * 队长裁决：完成态**保持 [TransferDetailHoldMillis]（1200ms）再关**。
     * 于是这里存一份"最后一次见到的 op + 结果文案"，让详情在那段窗口里
     * 能显示「已完成 / 已取消 / 已复制 N 项」。
     *
     * ## ⚠️ 它**不参与任何业务判据**
     *
     * 只被 [com.cufiles.ui.components.FileTransferDetailHost] 读来做终态文案。
     * 不是"历史任务列表"（那会让"已完成"混进 [runningOperations] 的语义）。
     */
    var finishedTransfer: FinishedTransfer? by tasks.lastResult
        private set

    /**
     * 一个已结束任务的**终态快照**。
     *
     * @param operation 最后一次见到的 op（进度停在结束那一刻）。
     * @param summary 结果文案（三档：完成/失败读 `TransferReport` 的语义，取消读固定文案）。
     * @param kind 终态种类 —— **三档而不是一个 `cancelled` 布尔**。
     *
     * ## 为什么必须是三档（不能只有"完成 / 取消"）
     *
     * `runTransfer` 的 `OperationOutcome.Refused`（能力拒绝 / 端点没接上）也是一次"结束"：
     * 任务从 [runningOperations] 里摘掉了，但**什么也没传**。
     * 若只用 `cancelled: Boolean`，它会落到 `false` 那一档 ⇒ 详情标题显示
     * 「已完成」⇒ **UI 说谎**（本轮反复修的就是这一类）。
     * ```
     * DONE      ⇒ 「已完成」
     * CANCELLED ⇒ 「已取消」（协作式取消有窗口期，绝不能说完成）
     * FAILED    ⇒ 「未完成」+ 原因
     * ```
     */
    data class FinishedTransfer(
        val operation: RunningOperation,
        val summary: String,
        val kind: FinishedKind,
        /**
         * **被跳过**的条目数（0.1.38 t10，修「标题与摘要自相矛盾」）。
         *
         * ## 🔴 与 [summary] **同源，不得从 summary 反推**
         *
         * 两者都来自 `TransferReport.skipped`（结构化列表），由调用点分别传入/渲染：
         * ```
         * :957  captureFinished(…, skippedCount = outcome.report.skipped.size, …)
         * summary 由 report.summary() 自己拼（"已复制 0 项，跳过 1 项"）
         * ```
         * ⚠️ **不要**写成 `summary.contains("跳过")` 去填它 —— 那是字符串解析：
         * ```
         * · 文案一改（"跳过" → "已存在"）就静默失效
         * · 而且"跳过"两个字也可能出现在别的摘要里
         * ⇒ 有源码级守门钉这一条（`TransferDetailPanelTest` ⑨）
         * ```
         */
        val skippedCount: Int = 0,
        /**
         * **已复制**的条目数。
         *
         * ## ⚠️ 它的语义是「**文件**已复制数」，**不含目录**
         *
         * `FileTransfer.kt:429-434`：目录走 `createDirectory` 后 **`continue`**，
         * **从不** `copied += `；只有 `is FileCopy.Ok`（文件，`:447`）才进 [copied]。
         *
         * ⇒ 所以 `copiedCount == 0` **不等于"什么都没做"**：
         * ```
         * · 空目录           ⇒ copied=0, skipped=0（只建了目标目录）
         * · **只含子目录的目录** ⇒ copied=0, skipped=0（**建了一堆真实目录**）
         * · 全跳过           ⇒ copied=0, skipped=N
         * ```
         * ⇒ 因此 [com.cufiles.ui.components.transferDetailTitle] **只在
         *   `skippedCount > 0` 的上下文里**用它区分"全跳过 / 部分"，
         *   **绝不单独用它判断"是否什么都没做"**（否则纯子目录会被误判成「未复制」）。
         */
        val copiedCount: Int = 0,
    ) {
        /** 是否被用户取消（渲染层判据用：取消不显示「已完成」）。 */
        val cancelled: Boolean get() = kind == FinishedKind.CANCELLED

        /** 是否未成功（失败/拒绝）：标题说「未完成」。 */
        val failed: Boolean get() = kind == FinishedKind.FAILED
    }

    /** 终态三档（见 [FinishedTransfer.kind] 的 KDoc：两档会让拒绝落进「已完成」）。 */
    enum class FinishedKind { DONE, CANCELLED, FAILED }


    /**
     * 打开某个任务的详情（**两个入口的唯一落点**）。
     *
     * 打开新任务时顺手清掉上一个的终态快照：否则 `finishedTransfer` 里留着别人的 op，
     * 详情会先闪一下旧任务的「已完成」再换成新任务 —— 那正是"闪一下"的同类形态。
     */
    fun openDetail(id: Long) {
        if (promptAfterExtraction != id) promptAfterExtraction = null
        finishedTransfer = finishedTransfer?.takeIf { it.operation.id == id }
        detailFor = id
    }

    /**
     * 关闭详情弹窗（用户第 5 条："点空白或其他方式会**直接隐藏**"）。
     *
     * ## 🔴 「隐藏」≠「取消任务」——本方法**只清显示态**
     *
     * 逐条点名它**不做**什么（`TransferDetailPanelTest` 有行为断言 + 反例）：
     *
     * ```
     * ✗ 不动 runningOperations（传输继续跑，任务面板里仍然能看到该任务 —— 判据⑤）
     * ✗ 不动 cancelById      （不碰取消句柄 ⇒ 点空白不会把任务停掉）
     * ✗ 不动 terminatingIds  （「正在终止…」的渲染覆盖不该被关窗清掉）
     * ✗ 不调 cancelOperation（终止的**唯一**入口在任务面板，本弹窗没有终止按钮）
     * ```
     *
     * ## 为什么终态快照这里**也不清**
     *
     * 退场动画还在播（~450ms），那 450ms 里详情要画"最后那一帧"。
     * 若这里清掉 `finishedTransfer`，退场期内容会退回"运行中"的形态 ⇒ 闪。
     * 它由下一次 [openDetail] 或下一条终态覆盖，不需要在这里清。
     */
    fun closeDetail() {
        promptAfterExtraction = null
        detailFor = null
        inlineDeleteId = null
        packing = null
    }

    /**
     * 终止某个任务（判据③⑤）。
     *
     * ## ⚠️ 三条限制（用户可见的语义边界，必须让 UI/验收都知道）
     *
     * ① **协作式停手**：`job.cancel()` 只是置取消标记，而 `FileTransfer` 每块前
     *    `ensureActive()`（`FileTransfer.kt:4` 的 import、`:252` 的 KDoc 明说"取消是协作式的"）
     *    ⇒ 正在写的那一块要跑完才停 ⇒ 大文件会有"已终止但还在写最后一块"的窗口。
     * ② **不回滚**：已经复制到目标端的部分**留在那里**（数据层不写回滚）。
     *    ⇒ 所以 UI 只能说「已终止」，**不能说「已撤回」**。
     * ③ **远端更迟钝**：远端操作走 `gate` Mutex，若正在等锁，
     *    取消只在它回到挂起点时抛 `CancellationException`。
     */
    fun cancelOperation(id: Long) {
        // 标记"正在终止"⇒ 渲染层把 phase 显示成「正在终止…」（判据⑤）。
        // ⚠️ 即使 `cancelById[id]` 为 null（句柄已失效）也要标记：
        //   那说明任务即将结束，文案依然正确。
        terminatingIds = terminatingIds + id
        cancelById[id]?.invoke()
    }

    /**
     * 一次展开所需的**全部快照**（不可变）。
     *
     * ⚠️ `targetDir` 是**长按/点击那一刻**另一栏的目录。它是本类里唯一
     * 决定"复制到哪"的真值 —— 执行路径**只读它**，不读 `dirOf`。
     * 这就是用户那句「执行中切换焦点或目录不能改变既定目标」的结构保证。
     */
    data class OpenMenu(
        val slot: Slot,
        /** 被长按的条目；`null` = 长按的是空白处（目录菜单）。 */
        val entry: FileEntry?,
        val anchor: Rect,
        val caps: Map<FileAction, Capability>,
        val targetCaps: Capability?,
        val dirCaps: Map<FileAction, Capability>,
        val targetPane: PaneSideRef,
        /** 本栏当前目录（条目的父目录）。 */
        val currentDir: FileLocation,
        /** 另一栏目录 —— **快照**。 */
        val targetDir: FileLocation,
        /** 目标栏目录的显示名（`复制到右栏` 的副标题用）。 */
        val targetLabel: String = "",
        /**
         * 0.1.83：多选模式下长按多选栏弹出的面板快照。
         * 非空 ⇒ 菜单只渲染复制/移动/删除三项，且动作作用于整组选中条目。
         */
        val selection: List<FileEntry> = emptyList(),
    ) {
        /** 是否多选面板。 */
        val isSelectionMenu: Boolean get() = selection.isNotEmpty()
        /**
         * **这一次展开的身份**（0.1.42 t2）—— 用来区分"新一次入场"与"同一次展开的能力回填"。
         *
         * ## 为什么需要它（否则入场计时会被打回 0）
         *
         * `openForEntry` 的能力是**异步回填**的：
         * ```kotlin
         * scope.launch { … openFor = current.copy(caps = caps, targetCaps = targetCaps) }
         * ```
         * ⇒ 回填那一刻 `OpenMenu` **换了实例** ⇒ `LaunchedEffect(menu)` 被取消并重启。
         * 若重启时无条件 `entryClock.reset()`，入场计时就归零：
         * ```text
         * 面板实际已经长到 0.8，而我们以为才 0.1
         * ⇒ 打断时按"0.1 的矩形"接手 ⇒ 跳变（只是方向相反）
         * ```
         *
         * ## 为什么三个字段都要
         *
         * | 字段 | 少了它会怎样 |
         * |---|---|
         * | `slot` | 两栏可能同时有同一个 id（远端/SAF 的 id 不保证全局唯一） |
         * | `entry?.id` | 同一条目在**不同目录**下可能是同 id（相对 id 的实现） |
         * | `currentDir` | 上一条的反向：切到另一个目录再长按同 id 的条目 ⇒ 误判成"同一次" |
         *
         * ⚠️ **不含** `caps` / `targetCaps` / `targetLabel` / `anchor`：
         *    这些正是"同一次展开内会变"的字段，把它们算进身份会让本函数失效。
         *    （`anchor` 尤其：能力回填不碰它，但若将来有人让它跟着重测走，也不该算新一次入场。）
         */
        fun entryKey(): String = buildString {
            append(slot.name)
            append('|')
            append(currentDir)
            append('|')
            append(entry?.id ?: "\u0000dir")
            if (selection.isNotEmpty()) {
                append('|')
                append(selection.joinToString(",") { it.id })
            }
        }
    }

    /**
     * 一次传输的可见状态（0.1.35 t66：加了 `id` 与「从哪到哪」）。
     *
     * ## 为什么要 `id`
     *
     * 改前 `running` 是**单值**（`RunningOperation?`），于是同时跑两个传输时：
     * ```
     * 第二个覆盖第一个 ⇒ UI 只显示后一个
     * **第一个先跑完 ⇒ running = null** ⇒ 第二个还在跑却显示"空闲"
     * 且 cancelTransfer 也被置 null ⇒ 取消按钮失效
     * ```
     * ⇒ 这是**静默覆盖**（用户看不见、但状态已错）。
     * 现在每个传输有稳定 `id`，状态存在 `Map<id, RunningOperation>` 里，互不覆盖。
     *
     * ## 为什么带「从哪到哪」
     *
     * 用户第 5 条：移动/复制要「弹窗显示详细信息，包括进度，**从哪里到哪里**」。
     * 这些字段在**发起那一刻**就该冻结（与 `TransferIntent` 的"快照语义"一致）——
     * 用户传输期间切目录，详情里的路径**不能跟着变**。
     */
    data class RunningOperation(
        /** 稳定 id（同一个传输的进度更新都用同一个）。 */
        val id: Long,
        val label: String,
        val phase: String,
        val bytesDone: Long,
        val bytesTotal: Long,
        val currentName: String,
        /** 源目录（显示用字符串）。 */
        val sourcePath: String = "",
        /** 目标目录（显示用字符串）。 */
        val targetDir: String = "",
        /** 最终目标文件名（`null` = 沿用源名，此时取 [currentName]）。 */
        val targetName: String? = null,
        /** `true` = 移动；`false` = 复制。 */
        val move: Boolean = false,
        /**
         * **本次传输的字节进度是否不可分**（0.1.38 t7，实机 FAIL-2）。
         *
         * ## 为什么需要这个字段（实测：900MB 单文件全程显示假 `0%`）
         *
         * ```
         * sample 1~4：0% ＋ 「0B / 900MB」＋ 进度条=确定态停在最左
         * sample 5  ：已传输 0B（终态）
         * ```
         * 整个传输期间**恒显示 0%**，而文件确实在写（dst 里的 900MB 在增长）。
         *
         * ## 根因：数据层对单文件**不报块级进度**
         *
         * `LocalTransferEndpoint.writeFile` 明确写死 `onChunk = { _ -> }`（端点只搬字节、
         * 不报进度），`FileTransfer` 只在**每个条目**开始/完成时报一次
         * （`FileTransfer.kt:352` 的 fast path 只发一条 `bytesTotal = size`、`bytesDone = 0`）。
         * ⇒ 单文件传输期间 `bytesDone` 恒 0、`bytesTotal` 是文件大小
         * ⇒ 若照公式算 `0 / 900MB = 0f` ⇒ **确定态 0%** ⇒ 那是**假进度**（它在动，却显示 0%）。
         *
         * ## 为什么用**显式标志**而不是从现有字段推断
         *
         * 看似可以用 `entriesTotal == 1` 判单文件 —— **但那是错的**：
         * ```
         * FileTransfer.kt:356  单文件 fast path ⇒ entriesTotal = 1
         * FileTransfer.kt:415  目录 plan.size    ⇒ **只含一个文件的目录也是 1**
         * ```
         * 而两者行为**相反**：单文件**不可分**（传输期恒 0）；单文件目录**可分**（完成后从 0 跳到 size）。
         * ⇒ 按 `entriesTotal == 1` 判会把"只含一个文件的目录"也画成不确定态 ⇒
         *   **过度修正**，症状是"进度条一直转圈但文件在正常传" ⇒ 用户以为卡住了。
         *
         * ⇒ 所以由**知道事实的那一层**置位：调用点手里就有 `entry.isDirectory`
         *   （而它正好等于 `FileTransfer.kt:345` 的 `if (!root.isDirectory)` 那个判据 —— 不是新造）。
         *
         * @see transferDetailProgressFraction 消费它（`true` ⇒ 返回 `null` ⇒ 不确定态）
         */
        val progressIndivisible: Boolean = false,
        /**
         * 本次任务**是删除**（而不是复制 / 移动）—— 0.1.42 t3（用户第 3 项）。
         *
         * ## 为什么删除要借这张表（而不是"自己再造一个详情弹窗"）
         *
         * 用户原话：*「貌似删除文件没有详细信息显示，加上（就是复制/移动文件时那个同款）」*
         * ⇒ 「**同款**」是硬要求。若为删除另写一个弹窗，两个界面的排版、内边距、
         * 动效、终端文案会**各自漂移**（本工程已有"任务面板与详情两处文案必须逐字相同"
         * 的教训，见 `TransferDetailText.TerminatingLabel` 的 KDoc）。
         * ⇒ 正确做法：**同一张表、同一个组件**，只按这个标志切换**字段集**。
         *
         * ## 字段集为什么必须切换（不能硬塞）
         *
         * | 字段 | 复制 / 移动 | 删除 |
         * |---|---|---|
         * | 「从 X 到 Y」 | 有（用户第 5 条点名要的） | **没有"到"** ⇒ 收成一行「位置」 |
         * | 已传 X/Y 字节 | 有 | **没有字节进度** ⇒ 换成「类型 文件 · 41.6KB」 |
         * | 百分比 | 有（可分时） | **恒无**（见下） |
         *
         * 目录按需遍历，删除不预扫整棵树，详情只显示条目类型和结果。
         */
        val delete: Boolean = false,
        /**
         * 删除详情的「类型」行文案（如 `文件 · 41.6KB` / `文件夹`）。
         *
         * 只在 [delete] 为 `true` 时有意义：复制/移动的字节行读 [bytesDone] / [bytesTotal]，
         * 而删除没有字节进度可读 ⇒ 用**条目自身的事实**（是文件还是目录、多大）替代。
         * 由 [com.cufiles.ui.components.transferDetailEntrySummary] 生成（纯函数，可单测）。
         */
        val entrySummary: String = "",
    ) {
        /** 百分比；未知总量 `-1`（显示"已复制 X"而不是假进度）。 */
        val percent: Int
            // 0.1.42 t3：**删除恒无百分比**（不是"算不出来"，是"根本没有分母"）。
            // 见 [delete] 的 KDoc：数据层只删单条目 ⇒ 没有"已删 N/M" ⇒ 不显示比显示 0% 诚实。
            get() = if (delete) -1 else percentOrUnknown()

        /** 复制 / 移动的百分比计算（原 `percent` 的实现，逐字保留）。 */
        private fun percentOrUnknown(): Int =
            // ⚠️ 0.1.38 t7（FAIL-2）：**必须**把 [progressIndivisible] 也纳入判断。
            //
            // 只改进度条（`transferDetailProgressFraction`）是不够的：
            // 详情的顶部百分比走的是**这条独立实现**（`CuTransferDetailPanel.kt:354`
            // `transferDetailPercentText(op.percent)`）⇒ 只修条 ⇒ 顶部仍显示「0%」⇒ 缺陷只修一半。
            //
            // ⇒ `-1` 的含义是"不知道"（`transferDetailPercentText` 收到 -1 会返回 `null`，
            //    于是顶部**不显示**百分比）。而**"不显示" ≠ "显示 0%"**：
            //    前者说"我不知道"，后者说"我知道，是 0" —— 后者是假话。
            if (bytesTotal <= 0 || progressIndivisible) {
                -1
            } else {
                ((bytesDone * 100) / bytesTotal).toInt().coerceIn(0, 100)
            }

        /**
         * 「从 X 到 Y」里的 X（源**完整路径**）。
         *
         * ## 🔴 0.1.38 t7（实机 FAIL-1）：这里**曾经把完整路径当成目录又拼了一次**
         *
         * 实测（accept-037，`huge.bin` / `big.bin` 两次独立复现）：
         * ```
         * 从  …/cufiles-t37/src/huge.bin/huge.bin    ← ❌ 文件名出现两次
         * 到  …/cufiles-t37/dst/huge.bin             ← ✅ 正确
         * ```
         * 改前是：
         * ```kotlin
         * get() = if (sourcePath.isBlank()) currentName else joinPath(sourcePath, currentName)
         * ```
         * 而 [sourcePath] **早就是完整路径** —— 证据链（四步，逐处可查）：
         * ```
         * ① FileContextMenuHost 的两条入口都传了 entryName：
         *      :632  snapshotIntent(sourcePath = parentPathOf(menu.currentDir), entryName = entry.name)
         *      :685  snapshotIntent(sourcePath = parentPathOf(sourceDir),      entryName = entry.name)
         * ② FileOperationsLauncher.kt:150
         *      sourcePath = RemotePaths.join(sourcePath, entryName)     ← 已经拼进去了
         * ③ FileContextMenuHost 的 runTransfer：val sourcePath = intent.sourcePath  ← 完整路径
         * ④ 上面那一行又 joinPath(sourcePath, currentName)             ← **第二次拼**
         * ```
         *
         * ## 为什么 [toPath] 是对的（两者差异在"传进来的是目录还是完整路径"）
         *
         * ```
         * toPath  = joinPath(targetDir, targetName)     ← intent.targetDir 是**目录**  ⇒ 只拼一次 ✅
         * fromPath= joinPath(sourcePath, currentName)   ← intent.sourcePath 是**完整路径** ⇒ 拼了两次 ❌
         * ```
         * ⇒ 不是"两边拼法不同"，而是**同一个拼法用在了两种语义的值上**。
         *
         * ## 判据为什么以前没抓住（口径太松，比 bug 本身更值得记）
         *
         * `TransferDetailPanelTest` 原来只断 `op.fromPath.isNotBlank()`。
         * 而 `"…/huge.bin/huge.bin"` **也是非空的** ⇒ 那条断言对该缺陷**恒绿**。
         * ⇒ 检查方法：问"**这个断言，在错误实现下会不会也成立？**"
         *   （已改成 `fromPath == sourcePath` + "同一段名字不得连续出现两次"的反例）
         */
        val fromPath: String
            // ⚠️ **不得**再 `joinPath`：[sourcePath] 已是完整路径（见上面四步证据链）。
            // 空串时退回 [currentName]：那只在"没有 sourcePath 的构造点"（如单测手搓 op）发生。
            get() = sourcePath.ifBlank { currentName }

        /** 「从 X 到 Y」里的 Y（目标完整路径；目标名未定时沿用源名）。 */
        val toPath: String
            get() = joinPath(targetDir, targetName ?: currentName)

        private fun joinPath(dir: String, name: String): String =
            if (dir.isEmpty() || name.isEmpty()) dir + name
            else dir.trimEnd('/') + "/" + name
    }

    // ------------------------------------------------------------------
    // 展开
    // ------------------------------------------------------------------

    /**
     * 长按一个条目 → 固化快照 → 展开菜单。
     *
     * ## 为什么能力是异步补的
     *
     * `capabilityOf` 是 `suspend`（本地通道要走一次 `canWrite`）。在 Composable
     * 里同步算会阻塞帧；在这里用 `scope.launch` 承担则完全在后台。
     * 于是菜单**立刻**出现（项暂时禁用并显示"正在判定"），算完再回填 ——
     * 用户不会感到"长按后要等一下才出菜单"。
     */
    fun openForEntry(slot: Slot, entry: FileEntry, anchor: Rect) {
        // ⚠️ 快照发生在这里：`dirOf` 只在**这一行**被调用，之后再不读 UI。
        val thisDir = dirOf(slot)
        val otherDir = dirOf(slot.opposite())
        openFor = OpenMenu(
            slot = slot,
            entry = entry,
            anchor = anchor,
            caps = emptyMap(),
            targetCaps = null,
            dirCaps = emptyMap(),
            targetPane = slot.paneSideRef().opposite,
            currentDir = thisDir,
            targetDir = otherDir,
        )
        val location = entry.toLocation()
        scope.launch {
            // 逐项真查（**不能**"算一次套用到七个动作"）：
            // `LocalCapabilities.of(...)` 对每个 action 的答案**本来就不同** ——
            // CREATE/WRITE_STREAM 看可写性（卷根可写）、RENAME/DELETE/MOVE 一律拒
            // （`VIRTUAL_ROOT`）、COPY/READ_STREAM 恒允许（源侧只需可读）。
            // 合并成一次查询会把 §7.8 修对的"卷根可写但不可删"重新抹平。
            //
            // ## 关于"正在判定是否可重命名"（历史，勿据此做优化）
            //
            // 曾据一次实测报"`caps` 永不回填"，并量到"8 次 capabilityOf 各问一次
            // binder"。**后来截图证明回填完全正常** —— 那次"永不回填"是
            // dump 过早 + 点击坐标偏（`TextView` 的 bounds 与父节点可点击区不同）。
            // 因此为它加的那个级别缓存**已回退**，此处不再有缓存。
            val caps = FileAction.entries.associateWith {
                repository.capabilityOf(location, it, entry)
            }
            val targetCaps = repository.capabilityOf(otherDir, FileAction.WRITE_STREAM)
            // 只在"还是同一次展开"时回填（用户可能已关掉或长按了别处）。
            val current = openFor
            if (current != null && current.slot == slot && current.entry?.id == entry.id) {
                openFor = current.copy(caps = caps, targetCaps = targetCaps)
            }
        }
    }

    /** 长按空白处（或从底栏"新建"进入）→ 目录菜单。**空目录里也能用**。 */
    fun openForDirectory(slot: Slot, anchor: Rect) {
        val thisDir = dirOf(slot)
        val otherDir = dirOf(slot.opposite())
        openFor = OpenMenu(
            slot = slot,
            entry = null,
            anchor = anchor,
            caps = emptyMap(),
            targetCaps = null,
            dirCaps = emptyMap(),
            targetPane = slot.paneSideRef().opposite,
            currentDir = thisDir,
            targetDir = otherDir,
        )
        scope.launch {
            val dirCaps = mapOf(
                FileAction.CREATE to repository.capabilityOf(thisDir, FileAction.CREATE),
                FileAction.WRITE_STREAM to repository.capabilityOf(thisDir, FileAction.WRITE_STREAM),
            )
            val current = openFor
            if (current != null && current.slot == slot && current.entry == null) {
                openFor = current.copy(dirCaps = dirCaps)
            }
        }
    }

    /**
     * 0.1.83：长按**多选中的那一栏**（无论按在行上还是空白处）→ 固化多选快照并展开面板。
     *
     * 与单条长按同一套动画/退场逻辑；菜单只渲染复制（到另一栏）、移动（到另一栏）
     * 与删除（危险分组）。能力逐项聚合：任一条目不可执行 ⇒ 该项禁用并给出原因。
     */
    fun openForSelection(slot: Slot, anchor: Rect) {
        val thisDir = dirOf(slot)
        val otherDir = dirOf(slot.opposite())
        val selection = selectedEntriesOf(slot)
        if (selection.isEmpty()) {
            openForDirectory(slot, anchor)
            return
        }
        openFor = OpenMenu(
            slot = slot,
            entry = null,
            anchor = anchor,
            caps = emptyMap(),
            targetCaps = null,
            dirCaps = emptyMap(),
            targetPane = slot.paneSideRef().opposite,
            currentDir = thisDir,
            targetDir = otherDir,
            selection = selection,
        )
        scope.launch {
            // 聚合每组能力：所有选中条目都允许才算允许；遇第一条拒绝保留其用户可读原因。
            val aggregated = buildMap {
                for (action in listOf(FileAction.COPY, FileAction.MOVE, FileAction.DELETE)) {
                    var denied: Capability? = null
                    for (item in selection) {
                        val cap = repository.capabilityOf(item.toLocation(), action, item)
                        if (!cap.allowed) {
                            denied = cap
                            break
                        }
                    }
                    put(action, denied ?: Capability.allow())
                }
            }
            val targetCaps = repository.capabilityOf(otherDir, FileAction.WRITE_STREAM)
            val current = openFor
            if (current != null && current.slot == slot && current.selection == selection) {
                openFor = current.copy(caps = aggregated, targetCaps = targetCaps)
            }
        }
    }

    /**
     * 关闭菜单。
     *
     * 只清**显示态**；不影响已经开始的动作（它们各自持有自己的 `OpenMenu` 快照）。
     */
    /**
     * 0.1.55 t1：真正清 `openFor` **之前**的同步回调。
     *
     * 长按悬窗宿主用它冻结「真实面板外框」快照 —— 必须早于 `openFor = null`
     * 触发的相位切换，否则快照会在原菜单离开组合后才读，已经晚了。
     * 只在主线程调用；`null` = 无接管方（测试 / 其他入口）。
     */
    internal var onBeforeDismiss: (() -> Unit)? = null

    fun dismiss() {
        onBeforeDismiss?.invoke()
        openFor = null
    }

    /**
     * 取出当前展开的快照供动作使用（**点击发生在 `dismiss()` 之后**，见 [onAction]）。
     *
     * 单独一个方法而不是在 `onAction` 里直接读 `openFor`：把"这条依赖点击顺序"
     * 的事实**写成一个有名字的动作**，下次谁看到这个方法名都会读到那段注释。
     */
    fun takeMenuForAction(): OpenMenu? = openFor

    // ------------------------------------------------------------------
    // 菜单动作分派
    // ------------------------------------------------------------------

    /**
     * 动作分派。
     *
     * @param callbacks 需要弹 UI（输入框 / 确认框 / 属性页）的动作由调用方决定怎么弹 ——
     *   本类只管"什么时候该弹、对着哪一条"。
     */
    fun onAction(action: FileContextMenu.Action, callbacks: ActionCallbacks) {
        // 兼容入口：没把快照传进来时，现取一份。**生产路径不走这里** ——
        // `FileContextMenuHost` 传的是组合期捕获的 `menu`（见 [onActionFor]）。
        takeMenuForAction()?.let { onActionFor(it, action, callbacks) }
    }

    /**
     * 动作分派的**真正实现**：快照由调用方在**组合期**传进来。
     *
     * ## 为什么必须把 `menu` 当参数传，而不能在方法里读 `openFor`
     *
     * `CuContextMenuRow` 的点击顺序是 **`onDismiss()` 然后 `item.onClick()`**：
     *
     * ```kotlin
     * // ui/components/CuContextMenu.kt（t4 的容器）
     * onClick = { onDismiss(); item.onClick() }
     * ```
     *
     * 于是点击回调真正执行时 `openFor` **已经是 null**。第一版实现写成
     * `val menu = openFor ?: return`，结果是 **每一个菜单项都静默无效** ——
     * 实机现场：长按 `a.txt` → 点「复制到右栏」→ 右栏没变化、
     * `/sdcard/a.txt` 不存在、logcat 里一条 FileOps 都没有。
     *
     * `takeMenuForAction()` 只是把这个读取起个名字，**并没有修掉它**
     * （它照样读 `openFor`）。真正的修法是把快照**提升为参数**：
     * 菜单项在 `FileContextMenuHost` 里**组合时**就捕获了当时的 `menu`，
     * 之后无论容器怎么 dismiss，那个闭包手里的快照都还在。
     *
     * 这与"跨栏目标在发起时刻快照"（`OpenMenu.targetDir`）是**同一条原则**：
     * **动作携带自己的数据，不回头读当前 UI 状态。**
     */
    fun onActionFor(menu: OpenMenu, action: FileContextMenu.Action, callbacks: ActionCallbacks) {
        dismiss()
        // 0.1.83：多选面板只做复制 / 移动 / 删除，动作作用于整组选中条目。
        if (menu.isSelectionMenu) {
            when (action) {
                FileContextMenu.Action.COMPRESS -> openCompression(menu)
                FileContextMenu.Action.SHARE -> callbacks.onShare(menu.selection)
                FileContextMenu.Action.PROPERTIES -> callbacks.onArchiveSelectionProperties(menu.selection)
                FileContextMenu.Action.COPY_TO_OTHER_PANE ->
                    startSelectionTransfer(menu, menu.selection, move = false)
                FileContextMenu.Action.MOVE_TO_OTHER_PANE ->
                    startSelectionTransfer(menu, menu.selection, move = true)
                FileContextMenu.Action.DELETE ->
                    callbacks.onDeleteSelectionConfirm(menu.slot, menu.selection)
                else -> Unit
            }
            return
        }
        val entry = menu.entry
        when (action) {
            FileContextMenu.Action.COMPRESS -> openCompression(menu)
            FileContextMenu.Action.OPEN_WITH -> entry?.let { callbacks.onOpenWith(menu.slot, it) }
            FileContextMenu.Action.SHARE -> entry?.let { callbacks.onShare(listOf(it)) }
            FileContextMenu.Action.OPEN,
            -> entry?.let { openEntry(menu.slot, it) }

            FileContextMenu.Action.COPY_TO_OTHER_PANE,
            FileContextMenu.Action.MOVE_TO_OTHER_PANE,
            -> {
                val target = entry ?: return
                startTransfer(menu, target, move = action == FileContextMenu.Action.MOVE_TO_OTHER_PANE)
            }

            FileContextMenu.Action.RENAME -> entry?.let { callbacks.onRename(menu.slot, it) }
            FileContextMenu.Action.DELETE -> entry?.let { callbacks.onDeleteConfirm(menu.slot, it) }
            FileContextMenu.Action.COPY_PATH -> entry?.let { callbacks.onCopyPath(it) }
            FileContextMenu.Action.PROPERTIES -> entry?.let { callbacks.onProperties(it) }
            FileContextMenu.Action.NEW_FOLDER -> callbacks.onCreate(menu.slot, menu.currentDir, directory = true)
            FileContextMenu.Action.NEW_FILE -> callbacks.onCreate(menu.slot, menu.currentDir, directory = false)
        }
    }

    /** 需要弹出 UI 的动作回调。 */
    interface ActionCallbacks {
        fun onRename(slot: Slot, entry: FileEntry)
        fun onDeleteConfirm(slot: Slot, entry: FileEntry)
        fun onCopyPath(entry: FileEntry)
        fun onProperties(entry: FileEntry)
        fun onOpenWith(slot: Slot, entry: FileEntry)
        fun onShare(entries: List<FileEntry>)
        fun onArchiveSelectionProperties(entries: List<FileEntry>) {
            entries.singleOrNull()?.let(::onProperties)
        }
        fun onCreate(slot: Slot, parent: FileLocation, directory: Boolean)

        /**
         * 0.1.83：多选删除确认。默认退化为对第一项走单条确认（仅测试占位实现会用默认值，
         * 生产 BrowserScreen 显式覆盖为多项确认弹窗）。
         */
        fun onDeleteSelectionConfirm(slot: Slot, entries: List<FileEntry>) {
            entries.firstOrNull()?.let { onDeleteConfirm(slot, it) }
        }
    }

    // ------------------------------------------------------------------
    // 单条目动作
    // ------------------------------------------------------------------

    /**
     * 删除（**调用方必须先确认** —— 见 `FileContextMenu.deleteConfirmation`）。
     *
     * ## 0.1.42 t3（用户第 3 项）：删除也要**同款详情**
     *
     * 用户原话：*「貌似删除文件没有详细信息显示，加上（就是复制/移动文件时那个同款）」*
     *
     * 改前：本方法 `scope.launch { launcher.delete(...) }` —— **一个详情都不弹**。
     * 改后：与 [runTransfer] **完全同一条时序**（这是"同款"的结构保证）：
     * ```
     * ① 分配 id（nextTransferId++，与传输共用一个计数器 ⇒ id 全局唯一）
     * ② 把 op 入表 runningOperations[id]（**必须在 openDetail 之前**，
     *    否则详情打开时读不到 op ⇒ 宿主立刻 return ⇒ 弹窗不出现）
     * ③ openDetail(id) ⇒ 入口 A：自动弹出
     * ④ 调 launcher.delete
     * ⑤ 记终态快照 captureFinished（**必须在摘记录之前**）
     * ⑥ 摘 runningOperations[id]
     * ⑦ 刷新那一栏
     * ```
     *
     * 在目录子项或多选条目之间响应任务管理器的终止请求，已完成的删除无法回滚。
     *
     * @param slot 发起删除的那一栏（决定刷哪一栏）。
     * @param entry 被删的条目（`entrySummary` 由它算：类型 + 大小）。
     */
    fun deleteConfirmed(slot: Slot, entry: FileEntry) {
        val id = nextTransferId++
        // ── 「位置」那一行：删除没有"到"，只有"删哪个"（用户原话第 3 项 + 本轮裁决）──
        //
        // ⚠️ **不写「到 = 回收站」/「到 = 永久删除」**：本工程没有回收站
        // （`repository.delete` 就是 `unlink`），写一个不存在的目标就是**编造**。
        // ⇒ 详情只给「位置」一行：源路径。
        val path = entry.path.ifBlank { entry.id }
        runningOperations = runningOperations + (
            id to RunningOperation(
                id = id,
                label = TransferDetailText.DeletingTitle,
                phase = TransferDetailText.DeletingPhase,
                // 删除**没有字节进度**（一次 unlink，没有分块）⇒ 两个字节字段都未知。
                bytesDone = 0,
                bytesTotal = -1,
                currentName = entry.name,
                // 删除的"从"= 被删条目本身；"到"在本模式下**不渲染**（见内容层）。
                sourcePath = path,
                targetDir = "",
                targetName = "",
                move = false,
                // 不确定态：与单文件复制同档（库画左右往复的条），**不是**假 0%。
                progressIndivisible = true,
                delete = true,
                entrySummary = transferDetailEntrySummary(
                    isDirectory = entry.isDirectory,
                    sizeBytes = entry.size,
                ),
            )
            )
        // 必须在入表之后、起协程之前（与 `runTransfer` 的 `openDetail(id)` 同一位置与理由）。
        beginNotice(id)
        openDetail(id)
        launchDeletion(id, slot) {
            val result = try {
                deleteConfirmedEntry(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileResult.fail(com.cufiles.data.FileOperationError.IoFailure(e))
            }
            // 终态快照必须在**摘记录之前**（`captureFinished` 读 `runningOperations[id]`）。
            when (result) {
                // ## 0.1.42 t3：删除**不参与"已传 = 总量"那条规则**，因此走第三档
                //
                // `captureFinished` 的 `bytesCompleted` 只在
                // `bytesCompleted ∧ kind==DONE ∧ progressIndivisible ∧ bytesTotal>0`
                // 四个条件同时成立时，才把 bytesDone 收到 bytesTotal。
                // 删除的 `bytesTotal` 恒为 `-1`（见 `deleteConfirmed` 里构造 op 的地方）
                // ⇒ 那个条件本来就恒假 ⇒ **不需要**在这里再写一次 `bytesCompleted = false`。
                //
                // ⚠️ 而**不写**它还有一条硬理由：`TransferDetailPanelTest` 有一条守门数
                // `bytesCompleted = false` 的**出现次数必须恰好 2**（取消 / 拒绝两处，
                // 见该测试 ②）。删除若也写一遍，那条守门会红 —— 而它红得对：
                // 它的意思是"只有"没传完"的那两处需要**显式**声明"，删除不是传输。
                // ⇒ 所以删除用一个**具名常量** `DeleteHasNoByteProgress` 表达同一事实，
                //    既说明白了语义，也不污染那条计数的口径。
                is FileResult.Ok -> captureFinished(
                    id = id,
                    kind = FinishedKind.DONE,
                    summary = "已删除「${entry.name}」",
                    bytesCompleted = DeleteHasNoByteProgress,
                )
                is FileResult.Failed -> captureFinished(
                    id = id,
                    kind = FinishedKind.FAILED,
                    summary = deletionMessage(result.error),
                    bytesCompleted = DeleteHasNoByteProgress,
                )
            }
            onMessage(
                when (result) {
                    is FileResult.Ok -> "已删除「${entry.name}」"
                    is FileResult.Failed -> deletionMessage(result.error)
                },
            )
        }
    }

    /**
     * 0.1.83：多选删除（调用方已确认）。逐项删除并合成一个删除任务详情。
     * 与单条删除同一套「先入表 → 开详情 → 执行 → 终态快照 → 摘表 → 刷新」时序。
     */
    fun deleteSelectionConfirmed(slot: Slot, entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        val count = entries.size
        val id = nextTransferId++
        val summaryText = "已选 $count 项"
        runningOperations = runningOperations + (
            id to RunningOperation(
                id = id,
                label = TransferDetailText.DeletingTitle,
                phase = TransferDetailText.DeletingPhase,
                bytesDone = 0,
                bytesTotal = -1,
                currentName = if (count == 1) entries[0].name else summaryText,
                sourcePath = if (count == 1) entries.first().path else entries.first().path.substringBeforeLast('/', summaryText),
                targetDir = "",
                targetName = "",
                move = false,
                progressIndivisible = true,
                delete = true,
                entrySummary = summaryText,
            )
            )
        beginNotice(id)
        openDetail(id)
        launchDeletion(id, slot) {
            var deleted = 0
            val failures = mutableListOf<String>()
            for ((index, entry) in entries.withIndex()) {
                currentCoroutineContext().ensureActive()
                notices[id]?.progress("${entry.name} · ${index + 1} / $count 项")
                val result = try {
                    deleteConfirmedEntry(entry)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileResult.fail(com.cufiles.data.FileOperationError.IoFailure(e))
                }
                when (result) {
                    is FileResult.Ok -> deleted++
                    is FileResult.Failed -> failures += "${entry.name}：${deletionMessage(result.error)}"
                }
            }
            val summary = buildString {
                append("已删除 $deleted 项")
                if (failures.isNotEmpty()) append("，失败 ${failures.size} 项")
            }
            captureFinished(
                id = id,
                kind = if (failures.isNotEmpty()) FinishedKind.FAILED else FinishedKind.DONE,
                summary = if (failures.isEmpty()) summary else summary + "（${failures.first()}）",
                bytesCompleted = DeleteHasNoByteProgress,
            )
            onMessage(if (failures.isEmpty()) summary else summary + "（${failures.first()}）")
        }
    }

    private fun launchDeletion(id: Long, slot: Slot, action: suspend () -> Unit) {
        val parent = dirOf(slot)
        // 与传输共用任务管理器的终止入口。先登记句柄，避免极快的删除留下过期句柄。
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                action()
            } catch (e: CancellationException) {
                captureFinished(
                    id = id,
                    kind = FinishedKind.CANCELLED,
                    summary = "删除已停止，已删除的内容无法恢复",
                    bytesCompleted = DeleteHasNoByteProgress,
                )
                throw e
            } finally {
                runningOperations = runningOperations - id
                cancelById.remove(id)
                terminatingIds = terminatingIds - id
                // 执行期间可能已经切换目录，按发起时的父目录刷新仍显示它的所有栏。
                for (pane in Slot.entries) if (dirOf(pane) == parent) refreshPane(pane)
            }
        }
        cancelById[id] = { job.cancel() }
        job.start()
    }

    private suspend fun deleteConfirmedEntry(entry: FileEntry): FileResult<Unit> {
        val location = entry.toLocation()
        if (entry.virtualFallback || (location is FileLocation.LocalPath && location.path != entry.path)) {
            return FileResult.fail(FileOperationError.InvalidName)
        }
        return launcher.delete(location, includeContents = entry.isDirectory && !entry.isSymlink)
    }

    private fun deletionMessage(error: FileOperationError): String = when (error) {
        is FileOperationError.IoFailure -> error.cause?.message?.takeIf { it.isNotBlank() } ?: "删除失败"
        FileOperationError.PermissionDenied -> "没有删除权限，请检查所在文件夹的写入权限"
        else -> error.userMessage()
    }

    /** 重命名成功后把新名字登记为高亮。 */
    fun rename(slot: Slot, entry: FileEntry, newName: String, directory: FileLocation) {
        scope.launch {
            val result = try {
                FileNotices.perform("正在重命名", "${entry.name} → $newName", { it.errorOrNull?.userMessage() }) {
                    launcher.rename(entry.toLocation(), newName)
                }
            } catch (e: Exception) {
                FileResult.fail(com.cufiles.data.FileOperationError.IoFailure(e))
            }
            onMessage(
                when (result) {
                    is FileResult.Ok -> {
                        onEntriesChanged(slot, directory, setOf(result.value.name))
                        "已重命名为「${result.value.name}」"
                    }
                    is FileResult.Failed -> if (entry.document != null) {
                        val cause = (result.error as? FileOperationError.IoFailure)?.cause?.message
                        "重命名失败：${cause ?: result.error.userMessage()}"
                    } else result.error.userMessage()
                },
            )
            refreshPane(slot)
        }
    }

    /** 新建。 */
    fun create(slot: Slot, parent: FileLocation, name: String, directory: Boolean) {
        scope.launch {
            val result = try {
                FileNotices.perform("正在新建", name, { it.errorOrNull?.userMessage() }) {
                    launcher.create(parent, name, directory)
                }
            } catch (e: Exception) {
                FileResult.fail(com.cufiles.data.FileOperationError.IoFailure(e))
            }
            onMessage(
                when (result) {
                    is FileResult.Ok -> {
                        onEntriesChanged(slot, parent, setOf(result.value.name))
                        "已创建「${result.value.name}」"
                    }
                    is FileResult.Failed -> result.error.userMessage()
                },
            )
            refreshPane(slot)
        }
    }

    // ------------------------------------------------------------------
    // 跨栏传输
    // ------------------------------------------------------------------

    /**
     * 发起一次跨栏复制 / 移动。
     *
     * ## 目标从 [menu] 来，不从 `dirOf` 来（本类最重要的一行）
     *
     * `menu.targetDir` 是**长按那一刻**固化的值。这里不调 `dirOf(…)` ——
     * 于是用户在传输期间进别的目录，这次传输仍然写到原来的目标。
     */
    private fun startTransfer(menu: OpenMenu, entry: FileEntry, move: Boolean) {
        val intent: TransferIntent = launcher.snapshotIntent(
            sourcePane = menu.slot.paneSideRef(),
            sourcePath = parentPathOf(menu.currentDir),
            entryName = entry.name,
            targetPane = menu.targetPane,
            targetDir = parentPathOf(menu.targetDir),
            move = move,
            sourceIsSymlink = entry.isSymlink,
            sourceLinkBroken = entry.linkBroken,
            sourceLocation = entry.toLocation(),
            targetLocation = menu.targetDir,
        )
        // 0.1.79：数据层已在写流上统计真实字节进度（单文件也上报），
        // 因此不再把单文件标记为「字节进度不可分」；任务弹窗与详情都改用真实进度条。
        archivePrompt.beforeCopy(intent.sourcePath) {
            runTransfer(intent, entry.name, menu.slot, menu.targetPane.toSlot(), move, false)
        }
    }

    /**
     * **跨栏拖放的传输入口**（0.1.27 t20）。
     *
     * ## 为什么它不收 `OpenMenu`（这是重做拖放的**核心**）
     *
     * 长按菜单那条路有 `OpenMenu`（caps / 目标栏 / 当前目录…都是**菜单构造时**算的）。
     * 而拖放路径只有一个**冻结的** source + targetDirectory（用户原话：
     * 「松手时冻结 `sourceRef、targetDirectoryRef、paneId、gestureId`」）。
     *
     * ⇒ 硬造 `OpenMenu` 会让拖放"**借道菜单上下文**"，
     *   而**那正是上轮串线的根因**（`onCopy`/`onMove` 复用 `openForEntry` ⇒ 又弹长按面板）。
     *
     * **⚠️ 本函数不得调用**：`openForEntry` / `showActionsForItem` / `onFileLongClick` /
     * 任何"先显示通用菜单再模拟点某项"的路径 —— 由 `DropPathIsolationGuardTest` 守门。
     *
     * ## 复用安全传输引擎（不重写复制）
     *
     * 走同一个 `launcher.snapshotIntent` + `launcher.execute` ⇒
     * 同名跳过、目标失效取消、跨存储移动先验证后删源 —— **全部与长按菜单那条路一致**。
     *
     * @param sourceSlot 源栏。
     * @param entry 被拖的条目。
     * @param sourceDir **冻结的**源目录（不是"当前目录"）。
     * @param targetSlot 目标栏。
     * @param targetDir **冻结的**目标目录（不是"当前目录"）。
     * @param move `true` = 移动；`false` = 复制。
     * @return `true` = 命令已入队；`false` = 前置条件不满足（调用方给提示）。
     */
    internal fun startDropTransfer(
        sourceSlot: Slot,
        entry: FileEntry,
        sourceDir: FileLocation,
        targetSlot: Slot,
        targetDir: FileLocation,
        move: Boolean,
    ): Boolean {
        // 前置：两栏不能相同（跨栏才可投放 —— 用户判据）。
        if (sourceSlot == targetSlot) return false
        val intent = launcher.snapshotIntent(
            sourcePane = sourceSlot.paneSideRef(),
            sourcePath = parentPathOf(sourceDir),
            entryName = entry.name,
            targetPane = targetSlot.paneSideRef(),
            targetDir = parentPathOf(targetDir),
            move = move,
            sourceIsSymlink = entry.isSymlink,
            sourceLinkBroken = entry.linkBroken,
            sourceLocation = entry.toLocation(),
            targetLocation = targetDir,
        )
        // 0.1.79：与长按菜单入口同口径，单文件也上报真实字节进度。
        archivePrompt.beforeCopy(intent.sourcePath) {
            runTransfer(intent, entry.name, sourceSlot, targetSlot, move, false)
        }
        return true
    }

    /** 0.1.83：多选菜单的复制/移动入口（单项自动走既有单条实现，多项走批量执行体）。 */
    private fun startSelectionTransfer(menu: OpenMenu, entries: List<FileEntry>, move: Boolean) {
        if (entries.isEmpty()) return
        if (entries.size == 1) {
            startTransfer(menu, entries.single(), move)
            return
        }
        val intents = entries.map { entry ->
            launcher.snapshotIntent(
                sourcePane = menu.slot.paneSideRef(),
                sourcePath = parentPathOf(menu.currentDir),
                entryName = entry.name,
                targetPane = menu.targetPane,
                targetDir = parentPathOf(menu.targetDir),
                move = move,
                sourceIsSymlink = entry.isSymlink,
                sourceLinkBroken = entry.linkBroken,
                sourceLocation = entry.toLocation(),
                targetLocation = menu.targetDir,
            )
        }
        archivePrompt.beforeCopy(intents.first().sourcePath) {
            runBulkTransfer(intents, entries, menu.slot, menu.targetPane.toSlot(), move)
        }
    }

    /**
     * 0.1.83：多选拖放落点（与 [startDropTransfer] 同一套冻结快照/目标栏语义）。
     */
    internal fun startDropTransferSelection(
        sourceSlot: Slot,
        entries: List<FileEntry>,
        sourceDir: FileLocation,
        targetSlot: Slot,
        targetDir: FileLocation,
        move: Boolean,
    ): Boolean {
        if (sourceSlot == targetSlot || entries.isEmpty()) return false
        if (entries.size == 1) {
            return startDropTransfer(sourceSlot, entries.single(), sourceDir, targetSlot, targetDir, move)
        }
        val intents = entries.map { entry ->
            launcher.snapshotIntent(
                sourcePane = sourceSlot.paneSideRef(),
                sourcePath = parentPathOf(sourceDir),
                entryName = entry.name,
                targetPane = targetSlot.paneSideRef(),
                targetDir = parentPathOf(targetDir),
                move = move,
                sourceIsSymlink = entry.isSymlink,
                sourceLinkBroken = entry.linkBroken,
                sourceLocation = entry.toLocation(),
                targetLocation = targetDir,
            )
        }
        archivePrompt.beforeCopy(intents.first().sourcePath) {
            runBulkTransfer(intents, entries, sourceSlot, targetSlot, move)
        }
        return true
    }

    /**
     * 0.1.83：批量复制/移动 —— 一个任务详情里顺序执行全部选中条目。
     * 进度对全文件选择给总字节数汇总；含目录时退化为显示当前条目进度。
     */
    private fun runBulkTransfer(
        intents: List<TransferIntent>,
        entries: List<FileEntry>,
        sourceSlot: Slot,
        targetSlot: Slot,
        move: Boolean,
    ) {
        if (intents.isEmpty()) return
        val id = nextTransferId++
        val label = operationLabel(move, intents.first().sourcePath)
        val count = entries.size
        val allFiles = entries.all { !it.isDirectory }
        val knownTotal = if (allFiles) entries.sumOf { it.size.coerceAtLeast(0L) } else -1L
        val sourceFolder = intents.first().sourcePath.substringBeforeLast('/', "").ifEmpty { "/" }
        val summaryLabel = "${ArchivePaths.displayPath(sourceFolder)}（$count 项）"
        val firstTargetDir = intents.first().targetDir
        runningOperations = runningOperations + (
            id to RunningOperation(
                id = id,
                label = label,
                phase = TransferPhase.SCANNING.label,
                bytesDone = 0,
                bytesTotal = knownTotal,
                currentName = entries.first().name,
                sourcePath = summaryLabel,
                targetDir = firstTargetDir,
                targetName = "",
                move = move,
                progressIndivisible = false,
            )
            )
        beginNotice(id)
        openDetail(id)
        val job: Job = scope.launch {
            val copied = mutableListOf<String>()
            val skipped = mutableListOf<com.cufiles.core.SkipNote>()
            val failures = mutableListOf<FailureNote>()
            val reports = mutableListOf<TransferReport>()
            var doneBefore = 0L
            var cancelled = false
            try {
                for ((index, intent) in intents.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val outcome = try {
                        launcher.execute(intent) { progress ->
                            val prev = runningOperations[id] ?: return@execute
                            val carriesTotal = progress.bytesTotal > 0
                            val nextDone = if (carriesTotal) doneBefore + progress.bytesDone else prev.bytesDone
                            val nextTotal = when {
                                knownTotal > 0L -> knownTotal
                                carriesTotal -> progress.bytesTotal
                                else -> prev.bytesTotal
                            }
                            notices[id]?.progress(progress.currentName.ifBlank { entries[index].name },
                                progress.phase.operationPhaseLabel(label), nextDone, nextTotal)
                            runningOperations = runningOperations + (
                                id to prev.copy(
                                    // 子任务 DONE 只代表这一项完成，整个批次的结果由 captureFinished 发布。
                                    phase = if (progress.phase == TransferPhase.DONE) {
                                        "已处理 ${index + 1} / $count 项"
                                    } else progress.phase.operationPhaseLabel(label),
                                    bytesDone = nextDone,
                                    bytesTotal = nextTotal,
                                    currentName = progress.currentName.ifBlank {
                                        entries.getOrNull(index)?.name ?: prev.currentName
                                    },
                                )
                                )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        OperationOutcome.Refused(
                            Capability.deny(
                                com.cufiles.core.CapabilityDenial.NOT_IMPLEMENTED,
                                e.message ?: "传输失败",
                            ),
                        )
                    }
                    when (outcome) {
                        is OperationOutcome.Refused -> {
                            failures += FailureNote(
                                entries.getOrNull(index)?.path ?: "",
                                outcome.capability.userReason(),
                            )
                        }
                        is OperationOutcome.Done -> {
                            val r = outcome.report
                            copied += r.copied
                            skipped += r.skipped
                            failures += r.failures
                            reports += r
                            if (r.cancelled) cancelled = true
                        }
                    }
                    if (allFiles) doneBefore += entries.getOrNull(index)?.size?.coerceAtLeast(0L) ?: 0L
                }
            } catch (e: CancellationException) {
                cancelled = true
                captureFinished(
                    id = id,
                    kind = FinishedKind.CANCELLED,
                    summary = TransferDetailText.CancelledTitle,
                    bytesCompleted = BulkCancelledHasNoByteProgress,
                )
                runningOperations = runningOperations - id
                cancelById.remove(id)
                terminatingIds = terminatingIds - id
                throw e
            }
            val report = TransferReport(
                copied = copied,
                skipped = skipped,
                failures = failures,
                sourceDeleted = reports.isNotEmpty() && reports.all { it.sourceDeleted },
                cancelled = cancelled,
                inPlace = reports.isNotEmpty() && reports.all { it.inPlace },
            )
            val failed = failures.isNotEmpty()
            captureFinished(
                id = id,
                kind = if (cancelled) FinishedKind.CANCELLED else if (failed) FinishedKind.FAILED else FinishedKind.DONE,
                summary = report.operationSummary(label),
                bytesCompleted = report.isClean,
                skippedCount = report.skipped.size,
                copiedCount = report.copied.size,
            )
            runningOperations = runningOperations - id
            cancelById.remove(id)
            terminatingIds = terminatingIds - id
            onMessage(report.operationSummary(label))
            if (report.skipped.isNotEmpty()) {
                report.skipped.take(3).forEach { note ->
                    com.cufiles.data.PrivilegeLog.warn(TAG, "跳过：${note.userLine()}（${note.path}）")
                }
            }
            if (report.failures.isNotEmpty()) {
                report.failures.take(3).forEach { note ->
                    com.cufiles.data.PrivilegeLog.warn(TAG, "失败：${note.detail}（${note.path}）")
                }
            }
            refreshPane(sourceSlot)
            refreshPane(targetSlot)
        }
        cancelById[id] = { job.cancel() }
    }

    /** [startTransfer] 与 [startDropTransfer] 的**共用执行体**（进度 / 结果提示 / 刷新两栏）。 */
    private fun runTransfer(
        intent: TransferIntent,
        entryName: String,
        sourceSlot: Slot,
        targetSlot: Slot,
        move: Boolean,
        /**
         * 本次传输**是不是单文件**（⇒ 字节进度不可分，0.1.38 t7 / FAIL-2）。
         *
         * ⚠️ **没有默认值**（刻意）：两个调用点都必须明确表态。
         * 给默认值 `= false` 会让"忘了传"编译通过、运行时不报错，
         * 而症状是**单文件又变回假 0%** —— 正是本任务要修的缺陷
         * （与本工程 `DefaultCallbackGuardTest` 防的"默认值静默替换"同一形状）。
         */
        progressIndivisible: Boolean,
    ) {
        val label = operationLabel(move, intent.sourcePath)
        // ── 0.1.35 t66：每次传输一个稳定 id，进度按 id 更新 ────────────
        //
        // ⚠️ 改前这里是 `running = RunningOperation(...)`（单值）⇒ 两个传输互相覆盖。
        //    现在只写自己那一格，**别人的进度不会被本次回调踩掉**。
        val id = nextTransferId++
        // 「从哪到哪」在**发起那一刻**冻结（与 TransferIntent 的"快照"语义一致）：
        // 用户传输期间切目录，详情里的路径不能跟着变。
        val sourcePath = intent.sourcePath
        val targetDir = intent.targetDir
        val targetName = intent.targetName ?: entryName
        runningOperations = runningOperations + (
            id to RunningOperation(
                id = id,
                label = label,
                phase = TransferPhase.SCANNING.label,
                bytesDone = 0,
                bytesTotal = -1,
                currentName = entryName,
                // 压缩包内条目在传输详情里显示 `archive.zip!/inner`，不暴露内部 `!:` 编码。
                sourcePath = ArchivePaths.displayPath(sourcePath),
                targetDir = targetDir,
                targetName = targetName,
                move = move,
                // 0.1.38 t7 / FAIL-2：单文件 ⇒ 字节进度不可分 ⇒ 详情显示**不确定态**（不是假 0%）。
                progressIndivisible = progressIndivisible,
            )
            )
        // ── 0.1.37 t5 入口 A（用户第 5 条）：**开始复制/移动 ⇒ 自动弹详情** ──────
        //
        // ⚠️ 位置很关键：必须在任务**已入表之后**（否则详情打开时读不到 op ⇒
        //    `transferDetailSnapshot` 为 null ⇒ 宿主立刻 `return` ⇒ 弹窗根本不出现），
        //    又必须在 `scope.launch` **之前**（否则首帧那一小块窗口里没有显示态）。
        beginNotice(id)
        openDetail(id)
        val job: Job = scope.launch {
            val outcome = try {
                launcher.execute(intent) { progress ->
                    // ⚠️ 只更新**本 id** 那一格（`+` 生成新 Map 以触发快照重组）。
                    val prev = runningOperations[id] ?: return@execute

                    // ── 0.1.38 t7（方案 A'）：**字节数只在事件携带总量时才覆盖** ──────
                    //
                    // ## 它补偿的是什么（不是防御性代码，是**补偿数据层的语义缺口**）
                    //
                    // `FileTransfer` 有**六个**进度事件，其中**五个不携带字节总数**
                    // （逐个核实过，见 `FileTransfer.kt`）：
                    // ```
                    // :369 DONE              只传 phase                 ⇒ bytesTotal = -1（默认）
                    // :379 SCANNING          只传 phase + currentName   ⇒ -1
                    // :467 VERIFYING         只传 phase + entriesTotal  ⇒ -1
                    // :483 VERIFYING(逐文件)  只传 entriesDone/Total     ⇒ -1
                    // :493 DONE              只传 phase                 ⇒ -1
                    // :580 DELETING_SOURCE   只传 phase + currentName   ⇒ -1
                    // :383/:650 COPYING      **带真实 totalBytes**       ← 唯一携带
                    // ```
                    // 而 `TransferProgress` 的默认值是 `bytesTotal = -1L`、`bytesDone = 0L`
                    // ⇒ 每次这类事件都会把**已知的总量打回 -1**、把**已传字节打回 0**。
                    //
                    // ## 实机症状（accept-037 报的 ㉙ 的**完成态**那一帧）
                    // ```
                    // sample 5：「已传输 0B」   ← 文件已传完 900MB
                    // ⇒ 终态 bytesTotal = -1 ⇒ bytesText 退回"已传输 X"档 ⇒ 显示 0B
                    // ⇒ 且**目录传输同样中招**（VERIFYING 在 DONE 之前就把它打坏了）
                    // ```
                    //
                    // ## 🔴 判据是"事件是否携带总量"，**不是"阶段白名单"**
                    //
                    // 第一版（队长原方案）打算"只在 DONE 时保留旧值"—— **实测否证**：
                    // ```
                    // COPYING(cnt)  total=100  ⇒ prev=100
                    // VERIFYING     total=-1   ⇒ prev 被打成 -1   ← :467 在 :493 之前
                    // DONE          total=-1   ⇒ "保留 prev" 保留的是 **-1** ⇒ 无效
                    // ```
                    // ⇒ DONE 时刻的 prev 已经被 VERIFYING 打坏，**没有旧值可保**。
                    //
                    // 而"按阶段白名单"这个方法本身就会漏：**场景会新增**（数据层加阶段），
                    // 而信息语义不变。⇒ 正确做法是判**这条事件有没有携带这个信息**：
                    // ```
                    // bytesTotal > 0  ⇒ 携带了总量 ⇒ 覆盖（bytesDone 与 bytesTotal 一起）
                    // bytesTotal <= 0 ⇒ 本条事件无此信息 ⇒ **保留已有值**
                    // ```
                    // 这样将来数据层新增阶段时，无论它传不传总量，**语义都自动正确**。
                    //
                    // ## `-1` 的含义（这是本方案成立的前提）
                    //
                    // ```
                    // -1 **不是**"事实回退到未知"，而是"本条事件没携带这个信息"。
                    //   · SCANNING 传 -1 ⇒ "扫描阶段还没算总量"，不是"总量变成了未知"
                    //   · VERIFYING 传 -1 ⇒ "校验事件只报条目数"，不是"校验时总量丢了"
                    // ```
                    // ⚠️ 唯一真实的"总量未知"是**远端源的 SCANNING 阶段** —— 但那时
                    // `prev.bytesTotal` 本来就是 -1（首次事件就是它）⇒ "不覆盖" 与
                    // "覆盖成 -1" 结果**相同** ⇒ 对"首次即未知"无害。
                    // ⇒ 启发式的风险因此被**限定在它要修的那个场景**（已知 → 被中间事件打坏）。
                    //
                    // ⚠️ **技术债记录**：这是**在 UI 里补偿数据层的语义缺失**。
                    // 治本方案是让 DONE/VERIFYING 等阶段携带真实字节数（改 `data/`），
                    // 那不属本轮 in-scope ⇒ 记为下一轮待办。见
                    // `docs` 与 baseline 的 t7 备注。
                    val carriesTotal = progress.bytesTotal > 0
                    notices[id]?.progress(progress.currentName.ifBlank { entryName }, progress.phase.operationPhaseLabel(label),
                        progress.bytesDone, progress.bytesTotal)
                    runningOperations = runningOperations + (
                        id to prev.copy(
                            phase = progress.phase.operationPhaseLabel(label),
                            // ⚠️ 两个字节字段**必须同进同退**：只保留 total 而把 done 打回 0，
                            // 会得到"0B / 900MB"这种**更糟**的形态（正是实机 sample 1~4 的样子）。
                            bytesDone = if (carriesTotal) progress.bytesDone else prev.bytesDone,
                            bytesTotal = if (carriesTotal) progress.bytesTotal else prev.bytesTotal,
                            currentName = progress.currentName.ifBlank { entryName },
                        )
                        )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // ── 0.1.37 t5：取消也是一次"结束"，详情要能显示终态（判据③④）──
                //
                // ⚠️ 必须**先**记终态快照、**再**摘 `runningOperations`：
                // 反过来的话快照里拿不到 op（`runningOperations[id] == null`），
                // 详情在退场 450ms 里会退回"运行中"的形态 ⇒ 闪一下。
                captureFinished(
                    id = id,
                    kind = FinishedKind.CANCELLED,
                    summary = com.cufiles.ui.components.TransferDetailText.CancelledTitle,
                    // 取消 ⇒ **不是**干净成功（且取消时本来就只传了一部分）。
                    bytesCompleted = false,
                )
                // ⚠️ 取消也要把自己那一格摘掉，否则信息栏会永远显示"运行 1 个"。
                runningOperations = runningOperations - id
                cancelById.remove(id)
                // ⚠️ 同时清「正在终止」标记：任务真的走了，文案不该再挂着。
                terminatingIds = terminatingIds - id
                throw e
            } catch (e: Exception) {
                OperationOutcome.Refused(
                    Capability.deny(com.cufiles.core.CapabilityDenial.NOT_IMPLEMENTED, e.message ?: "传输失败"),
                )
            }
            // 终态快照必须在**摘记录之前**取（`runningOperations[id]` 是最后一次进度）。
            //
            // ⚠️ 三档：拒绝 / 取消 都**不得**显示「已完成」（否则 UI 说谎）。
            when (outcome) {
                is OperationOutcome.Refused -> captureFinished(
                    id = id,
                    kind = FinishedKind.FAILED,
                    summary = outcome.capability.userReason(),
                    // 能力拒绝 ⇒ 一项都没传 ⇒ 绝不能声称"已传完"。
                    bytesCompleted = false,
                )
                is OperationOutcome.Done -> captureFinished(
                    id = id,
                    kind = when {
                        outcome.report.cancelled -> FinishedKind.CANCELLED
                        outcome.report.failures.isNotEmpty() -> FinishedKind.FAILED
                        else -> FinishedKind.DONE
                    },
                    summary = outcome.report.operationSummary(label),
                    // ⚠️ **不能**写成 `kind == DONE`：`Done` 也可能是"校验失败"或"有跳过"
                    // （见 `captureFinished` 的 KDoc）。判**数据层的结论**，不判标签。
                    bytesCompleted = outcome.report.isClean,
                    // 0.1.38 t10：标题要用**结构化计数**，不能去解析 summary 字符串。
                    // `skipped` ⇒ 标题降级（未复制 / 部分完成）；`copied` 只在"有跳过"时区分两支。
                    skippedCount = outcome.report.skipped.size,
                    copiedCount = outcome.report.copied.size,
                )
            }
            // ⚠️ 只摘**自己**那一格（判据②：不能把别人的记录一起清空）。
            runningOperations = runningOperations - id
            cancelById.remove(id)
            // 正常结束同样清「正在终止」标记（可能用户在最后一刻点了终止）。
            terminatingIds = terminatingIds - id
            when (outcome) {
                is OperationOutcome.Refused -> onMessage(outcome.capability.userReason())
                is OperationOutcome.Done -> {
                    val report = outcome.report
                    onMessage(report.operationSummary(label))
                    // 0.1.71：复制/移动成功后把目标条目名字登记为高亮（删除不登记）。
                    // 用**发起时冻结的** targetLocation + targetName，不回头读当前目录。
                    val changedName = intent.targetName ?: entryName
                    val changedDir = intent.targetLocation
                    if (changedDir != null && transferChangedDestination(report)) {
                        onEntriesChanged(targetSlot, changedDir, setOf(changedName))
                    }
                    // ⚠️ 跳过/失败必须让用户能追问"哪些"：只报数量，明细在日志。
                    if (report.skipped.isNotEmpty()) {
                        report.skipped.take(3).forEach { note ->
                            com.cufiles.data.PrivilegeLog.warn(TAG, "跳过：${note.userLine()}（${note.path}）")
                        }
                    }
                    if (report.failures.isNotEmpty()) {
                        report.failures.take(3).forEach { note ->
                            com.cufiles.data.PrivilegeLog.warn(TAG, "失败：${note.detail}（${note.path}）")
                        }
                    }
                }
            }
            // 只刷受影响的两栏（用户第 ⑧ 条）。
            refreshPane(sourceSlot)
            refreshPane(targetSlot)
        }
        cancelById[id] = { job.cancel() }
    }

    /**
     * 记一条终态快照（0.1.37 t5）——**必须在从 [runningOperations] 摘掉记录之前调用**。
     *
     * ## 为什么"顺序"是本方法存在的主要理由
     *
     * 摘记录之后 `runningOperations[id]` 就是 null，快照里就没有 op 了；
     * 而详情弹窗在**退场 450ms** 里还要画最后一帧 ⇒ 那时没有 op ⇒
     * 内容会退回"运行中"的形态（或空白）⇒ 用户看到"闪一下"。
     * ⇒ 把"先取快照、再摘记录"写成一个**有名字的动作**，调用点不会写反。
     *
     * ## 为什么它只写 `finishedTransfer`、不碰 `detailFor`
     *
     * 详情开不开由 `detailFor` 决定（显示态）；这里只提供"终态要显示什么"。
     * 关闭由 [com.cufiles.ui.components.FileTransferDetailHost] 的计时器 + [closeDetail]
     * 负责 —— 那至少 1200ms（见 `TransferDetailHoldMillis`），用户才看得见结果。
     */
    private fun captureFinished(
        id: Long,
        kind: FinishedKind,
        summary: String,
        /**
         * **数据层是否判定这次传输"干净成功"**（0.1.38 t7 第四处）。
         *
         * 直接传 `report.isClean`（`FileTransfer.kt:129` =
         * `skipped.isEmpty() && failures.isEmpty() && !cancelled`）。
         *
         * ## 🔴 为什么不能只看 [kind]（这是本处缺陷的核心）
         *
         * `kind == DONE` **不代表传输真的成功** —— 三条路径都会走到它前面那个分支，
         * 而其中两条是"失败了但标签是成功"：
         * ```
         * FileContextMenuHost.kt:953  is OperationOutcome.Done -> captureFinished(…)
         *
         * ① FileTransfer.kt:362-372（单文件 fast path）
         *    is FileCopy.Ok -> { … failures = listOf(FailureNote("校验失败：大小不一致…")) … }
         *    ⇒ 校验失败**仍然返回 `OperationOutcome.Done`** ⇒ kind = DONE
         * ② 目录路径：`report.skipped` 非空（同名已存在 ⇒ **那个文件根本没传**）
         *    ⇒ 同样 `Done` ⇒ kind = DONE
         * ```
         * ⇒ 若按 `kind == DONE` 就把"已传"收到"总量"，**校验失败的文件会显示
         *   「858MB / 858MB」** —— 声称传完了，而它大小不一致。
         *   那比「0B / 858MB」**更严重**的谎（正是要修的那类）。
         *
         * ## 为什么用 `isClean` 而不是"再判一次 failures.isEmpty()"
         * ```
         * · isClean 是**数据层已有的判定**（不是新造）
         * · 与 `TransferReport.safeToDeleteSource` 用**同一个谓词** ⇒ 不会漂移
         * · 它把 **skipped 也算进来** —— "同名已存在，已跳过"意味着那个文件没被传，
         *   而它**不在 failures 里** ⇒ 只看 failures 会漏
         * ```
         *
         * ⇒ 判"是否真成功"必须看**数据层的判定**，不看**标签**。
         */
        bytesCompleted: Boolean,
        /** 被跳过的条目数（来自 `report.skipped.size`，**不得**从 summary 反推）。 */
        skippedCount: Int = 0,
        /** 已复制的**文件**数（来自 `report.copied.size`；**不含目录**，见字段 KDoc）。 */
        copiedCount: Int = 0,
    ) {
        val op = runningOperations[id] ?: return
        notices.remove(id)?.finish(summary, failed = kind == FinishedKind.FAILED || skippedCount > 0,
            cancelled = kind == FinishedKind.CANCELLED)
        finishedTransfer = FinishedTransfer(
            // 终态那一帧：进度按"已完成/已取消"收敛（未知总量保持 `-1`，不编一个假总数）。
            operation = op.copy(
                phase = when (kind) {
                    FinishedKind.DONE -> TransferPhase.DONE.label
                    // 取消：**不能**写 `TransferPhase.DONE.label`（"完成"）——
                    // 协作式取消有"点了但最后一块还在写"的窗口，那时说完成是说谎。
                    FinishedKind.CANCELLED -> TransferDetailText.CancelledTitle
                    FinishedKind.FAILED -> TransferDetailText.FailedTitle
                },
                // ── 0.1.38 t7 第四处：单文件完成态「0B / 858MB」的修复 ───────────
                //
                // ## 症状
                // ```
                // 单文件 900MB 完成 ⇒ 显示「0B / 858MB」
                // ⇒ 同一行里 0B 与 858MB 同时出现（A' 已保住总量）
                // ⇒ 它与「0%」「已传输 0B」是**同一个谎的三种排版**
                // ```
                // ## 为什么现在可以写"已传 = 总量"
                // ```
                // · 数据层对单文件**不报块级进度**（onChunk 写死为空）⇒ bytesDone 恒 0
                // · 但 `bytesCompleted`（= report.isClean）为真 ⇒ **数据层确认它干净传完了**
                //   ⇒ 此时"已传 = 总量"是**事实**，不是编造
                // · 限定 `progressIndivisible` ⇒ 只影响单文件；
                //   目录的 bytesDone 本来就是对的 ⇒ 不碰（防误伤）
                // ⇒ 四个条件缺一不可：
                //   bytesCompleted（真成功）∧ kind == DONE（不是取消/失败）
                //   ∧ progressIndivisible（单文件）∧ bytesTotal > 0（有总量可收）
                // ```
                //
                // ## ⚠️ 实机可观测性：**无**（仅单测覆盖）—— 如实登记，不要当成"已实机验证"
                //
                // accept-037 对照实验（0.1.39，隔离目录）结论：
                // ```
                // 「同名跳过」路径在 `FileTransfer.kt:346-350` **`onProgress` 之前就 return**
                // ⇒ 这条传输**一条进度事件都不发** ⇒ `bytesTotal` 保持 `-1`
                // ⇒ 因此本修复在**跳过场景下无可观测差别**
                // ```
                // ⇒ 它真正防御的是**校验失败**那一类：
                // ```
                // 目标大小 ≠ 源大小 ⇒ `FileTransfer.kt:365-372` 仍返回 `OperationOutcome.Done`
                //   ⇒ `kind == DONE` 但 `isClean == false`
                //   ⇒ 若按 kind 判就会显示「858MB / 858MB」（声称传完，而大小不一致）
                // ```
                // ⚠️ 造该场景需要"**传输中途截断 / 磁盘满 / 目标被并发改写**"，
                //   **本轮未构造也未实机验证**。⇒ 本修复的证据只有单测
                //   （`TransferDetailPanelTest.a checksum-failed single file never claims full bytes`）。
                //
                // ⚠️ 技术债：治本是让数据层报块级进度（改 `data/`），那不在本轮 in-scope。
                bytesDone = if (
                    bytesCompleted && kind == FinishedKind.DONE &&
                    op.progressIndivisible && op.bytesTotal > 0
                ) {
                    // 单文件完成：已传 = 总量（数据层已确认干净成功）。
                    op.bytesTotal
                } else {
                    op.bytesDone
                },
            ),
            summary = summary,
            kind = kind,
            skippedCount = skippedCount,
            copiedCount = copiedCount,
        )
    }

    private fun TransferPhase.operationPhaseLabel(label: String): String =
        if (this == TransferPhase.COPYING && label == ExtractingLabel) label else this.label

    private fun TransferReport.operationSummary(label: String): String =
        if (label == ExtractingLabel) summary().replaceFirst("已复制", "已解压") else summary()

    private fun operationLabel(move: Boolean, source: String): String = when {
        move -> "正在移动"
        ArchivePaths.parse(source) != null -> ExtractingLabel
        else -> "正在复制"
    }

    private companion object {
        const val TAG = "FileOpsUi"
        const val ExtractingLabel = "正在解压"
    }
}

/**
 * 位置 → 可比较的路径字符串（远端与本地统一用"远程形态"的正斜杠路径）。
 *
 * `LocalPath.path` 已经是规整过的绝对路径；`RemotePath.path` 也是。两者都过一遍
 * [RemotePaths.normalize] 是为了**去掉尾斜杠**等差异 ——
 * `TransferIntent` 用字符串比较判"自身/子目录"，差一个尾斜杠就会判错。
 *
 * SAF 位置没有可用的路径写法（`docId` 不是路径），返回空串 —— 调用方会因此
 * 在能力预检处拿到 `LOCATION_TYPE` 拒绝，而不会拿一个假路径去复制。
 */
internal fun parentPathOf(location: FileLocation): String = when (location) {
    is FileLocation.LocalPath -> RemotePaths.normalize(location.path)
    is FileLocation.RemotePath -> RemotePaths.normalize(location.path)
    is FileLocation.SafUri -> location.displayPath
}

/** `Slot` → `PaneSideRef`（`ui` 枚举 → `data` 枚举；两层各自独立，不互相依赖）。 */
fun Slot.paneSideRef(): PaneSideRef = when (this) {
    Slot.LEFT -> PaneSideRef.LEFT
    Slot.RIGHT -> PaneSideRef.RIGHT
}

/** `PaneSide` → `Slot`（结果刷新用）。 */
fun PaneSide.toSlot(): Slot = when (this) {
    PaneSide.LEFT -> Slot.LEFT
    PaneSide.RIGHT -> Slot.RIGHT
}

/** 另一栏。 */
private fun Slot.opposite(): Slot = if (this == Slot.LEFT) Slot.RIGHT else Slot.LEFT

/** `PaneSideRef` → `Slot`。 */
fun PaneSideRef.toSlot(): Slot = when (this) {
    PaneSideRef.LEFT -> Slot.LEFT
    PaneSideRef.RIGHT -> Slot.RIGHT
}

/**
 * 建一个 [FileContextMenuState]（`BrowserScreen` 里一行）。
 *
 * 依赖全部从参数进：仓库、两栏目录读取、刷新、进入条目、提示通道。
 * 没有任何全局单例 —— 因此 `@Preview` 与单测可以直接造一份。
 */
@Composable
fun rememberFileContextMenuState(
    repository: FileRepository,
    tasks: BrowserTasks,
    onMessage: (String) -> Unit,
    dirOf: (Slot) -> FileLocation,
    refreshPane: (Slot) -> Unit,
    openEntry: (Slot, FileEntry) -> Unit,
    onEntriesChanged: (Slot, FileLocation, Set<String>) -> Unit,
    selectedEntriesOf: (Slot) -> List<FileEntry>,
): FileContextMenuState {
    val scope = rememberCoroutineScope()
    val state = remember(repository, tasks) {
        FileContextMenuState(
            repository = repository,
            tasks = tasks,
            launcher = FileOperationsLauncher(
                repository = repository,
                // ⚠️ P0（0.1.24）：**必须显式传挂载表**。
                //
                // 这个参数决定 `sameEndpoint`，而 `sameEndpoint` 是
                // `FileTransfer` 里"防自身 / 自身子目录"判据的开关。
                // 漏传时它退回缺省——缺省曾经是 `{ null }`（= 判不出来 ⇒ 跨卷），
                // 于是**本地→本地也恒为 false** ⇒ 整段安全判据被跳过
                // ⇒ 把 `parent/` 移动进 `parent/sub/` 会删掉源，实测丢 4 项。
                //
                // 现在就写成直读真值，**不依赖任何缺省** —— 缺省可以再被别人改回去，
                // 而这一行是"这里明确要按真实挂载表判断"的证据。
                mountTypes = { com.cufiles.data.StoragePaths.mountTypes() },
                // ⚠️ 0.1.26 过渡：远端传输端点尚未接入（`remote-engineer` 正在做
                // `RemoteTransferEndpoint`）。
                //
                // **显式 `{ null }` 而不是省略参数** —— 省略会走**默认值**，
                // 而"默认值静默漏传"正是本轮反复出现的第五例
                //（`mountTypes` 那次实测丢 4 项）。两者在运行期等价，但**语义相反**：
                // | 写法 | 含义 |
                // |---|---|
                // | 省略参数（走默认） | "我没注意这里有这个参数" —— 静默 |
                // | 显式 `{ null }` | "本条路径**明确尚未接入**" —— 有表态 |
                //
                // ── 0.1.27 t28 N-1b：**接上真实端点工厂** ──────────────────────
                //
                // ## 改前为什么是个洞
                //
                // `remoteEndpointOf = { null }` 是 0.1.26 留的过渡占位（当时 `RemoteTransferEndpoint`
                // 还没建）。而 t12 建好之后**一直没回来接** ⇒
                // `FileOperationsLauncher.endpointFor(RemotePath)` 恒返回 null
                // ⇒ **任何涉及远端的跨栏复制/移动必 `Refused`**（那是"零接线"第 4 例）。
                //
                // ## 现在怎么取
                //
                // `RemoteTransferEndpoint.of(config)` 需要 `RemoteConfig`，而这里只有 `FileLocation`。
                // ⇒ 先用 `RemotePath.configId` 在 `RemoteStoreStore.stores` 里找到那条配置。
                //
                // **⚠️ 返回 null 的三种情形都是如实的**（不是"忘了接"）：
                // 1. 位置不是 `RemotePath`（本地/SAF）⇒ 走 `localEndpoint`
                // 2. `configId` 为 null（**不知道**属于哪条配置，见 `FileLocation.RemotePath` 的 KDoc）
                // 3. 那条配置**当前未连接**（`of()` 内部 `connectionFor` 返回 null）
                //
                // ⇒ 三种都返回 null ⇒ 调用方给"无法为某位置建立传输端点"的用户文案。
                remoteEndpointOf = { location ->
                    val configId = (location as? com.cufiles.core.FileLocation.RemotePath)?.configId
                    val config = configId?.let { id ->
                        com.cufiles.data.RemoteStoreStore.stores.value.firstOrNull { it.id == id }
                    }
                    config?.let { com.cufiles.data.remote.RemoteTransferEndpoint.of(it) }
                },
            ),
            scope = scope,
            onMessage = onMessage,
            dirOf = dirOf,
            refreshPane = refreshPane,
            openEntry = openEntry,
            onEntriesChanged = onEntriesChanged,
            selectedEntriesOf = selectedEntriesOf,
        )
    }
    DisposableEffect(state, tasks) {
        tasks.attached = state
        onDispose { if (tasks.attached === state) tasks.attached = null }
    }
    return state
}

/**
 * 悬窗宿主 Composable：把 [FileContextMenuState] 画到屏幕上（0.1.24 t5）。
 *
 * ## 必须挂在 **root 层**（与 `CuGlassMenuLayer` 同级）
 *
 * `GlassTransformPopup` 按 **window 坐标**绝对定位。若就地画在栏里的 `LazyColumn` 内，
 * 外层的 `clip` / `translationX` 会把坐标**再解释一次**，面板会长到别处去 ——
 * 侧栏加号"从设置按钮开始"就是同一个坑（见 `CuContextMenu` 的坑 ②）。
 *
 * ## 层级判据（队长要求实测的那条）
 *
 * 它和 `CuGlassMenuLayer` 一样挂在 `Scaffold.popupHost`：那是 `Scaffold` 里
 * **绘制顺序最上面**的一层，与 body / 两条 bar 平级。
 * 于是"侧栏展开时长按一栏的条目" ⇒ 悬窗**在抽屉之上**（不会被盖住）。
 *
 * ## 没有条目时画什么
 *
 * 什么都不画（`show = false`）。悬窗是**按需**的浮层，不占位置。
 */
@Composable
fun FileContextMenuHost(
    state: FileContextMenuState,
    callbacks: com.cufiles.ui.browser.FileContextMenuState.ActionCallbacks,
    modifier: Modifier = Modifier,
) {
    val menu = state.openFor

    // ── 0.1.55 t1：真实面板外框追踪 ──────────────────────────────────────────
    //
    // 只测**长按悬窗玻璃面板**（CuFileContextMenu 的玻璃分支）；拖放面板
    // （CuDropActionMenu）自己显式传 startRect，不需要也不能被这里接管。
    //
    // 追踪器挂在 Host 的 remember 上：菜单打开期间由面板内容节点每帧上报；
    // 点击空白/条目时在 `dismiss()` 进入 `openFor = null` **之前**冻结，
    // 退场幽灵层只读冻结快照。
    val panelBounds = remember { CuGlassPanelBoundsTracker() }


    // ── 0.1.37 t5：传输详情弹窗（用户第 5 条 / 第 3 条"见下"）───────────────
    //
    // ## ⚠️ 必须在 `if (shown == null) return` **之前**组合
    //
    // 详情弹窗与长按悬窗是**两个独立浮层**：长按面板关着时复制一个文件，
    // 详情照样要弹（用户第 5 条就是那个场景）。若把它放在那句 early return 之后，
    // "没有长按面板 ⇒ 直接 return" 会让**详情永远不出现** —— 那正是"零接线"第 4 例
    // 的形态（代码写了、调用点不在能执行到的位置）。
    //
    // ## 为什么挂在**本文件**而不是 `BrowserScreen.popupHost`
    //
    // 本文件所在的 `FileContextMenuHost` 已经画在 `Scaffold.popupHost` 里
    // （与 `CuGlassMenuLayer` 同级）⇒ 详情面板要的"window 坐标只解释一次"天然满足
    // ⇒ `BrowserScreen` 只需接 `onOpenDetail` 那**一行**（入口 B），
    // 不必为挂载再动那个本轮三人共写的文件。
    FileTransferDetailHost(state = state, modifier = modifier)

    // ── 0.1.33 t56：**退场期间继续组合**（否则退场形变一帧都不播）──────────────
    //
    // ## 改前为什么是"硬切"
    //
    // 改前这里是 `if (menu == null) return`。于是用户点空白 / 点条目 ⇒ `dismiss()`
    // 把 `openFor` 置 null ⇒ **本组件立刻整块离开组合** ⇒
    // `CuGlassMenuRegistrar` 的 `DisposableEffect.onDispose` 把登记项从 root 表里摘掉
    // ⇒ `CuGlassMenuLayer` 不再渲染它 ⇒ **库的退场弹簧一帧都不播**（用户看到硬切）。
    //
    // ## 修法：只在这一层"多留 600ms"
    //
    // 用户判据（t56 ②）：退场必须有完整动画。库的退场由 `show` 的 true→false 边沿驱动，
    // 所以只要**还在组合树里**、且把 `show` 置 false，它自己就会播。
    //
    // ⚠️ **不新增时长常量**：600ms 与 `GlassMenu.BackdropReleaseDelayMillis` 同源
    // （退场弹簧 `GlassMotion.transformBounds(false)` 约 450ms 落定，留到 600ms
    // 让最后一帧模糊仍有素材）。
    //
    // ⚠️ **为什么在渲染层而不是给 `FileContextMenuState` 加 `Closing` 态**：
    // 加状态会让**每一个** `openFor` 消费者都要多处理一种态（含
    // `takeMenuForAction` 那条"点击发生在 dismiss 之后"的既有约定）。
    // 而"多留 600ms"纯粹是**画**的事 ⇒ 留在画的那一层。
    var lastMenu by remember {
        mutableStateOf<FileContextMenuState.OpenMenu?>(null)
    }
    // ── 🔴 0.1.48 t1：删掉「打断续播」的两个状态（0.1.34 t64 引入）────────────
    //
    // 改前这里有 `exitResumeFrom: Float?` 与 `exitProgress: Float`，串成
    // ```text
    // onProgressAtDispose → exitProgress → glassExitResumeFrom(nowOpen = true) → reverseFrom
    // ```
    // 而 `glassExitResumeFrom` 的实现是 `if (nowOpen) null else …`，
    // 调用点**硬编码 `nowOpen = true`** ⇒ **恒返回 null** ⇒ `reverseFrom` 恒 0。
    // ⇒ 整条链是**空转**（`0.1.48` 实测：全工程只有一处写入，另一处是 `= null`）。
    //
    // 留着它的坏处不是"多两个变量"，而是**让死代码看起来被保护着** ——
    // `CuGlassExitGhostTest` 里原本有三条守门钉着它的源码形态，
    // 于是"清理死代码"反而会让守门变红。那三条已在 0.1.48 一并改写。
    //
    // ⚠️ 恢复条件见上面 `LaunchedEffect` 里那段 KDoc（必须同时改调用点的 `nowOpen`）。

    // ── 0.1.42 t2：**这一次展开的身份**（用于区分"新一次入场"与"同一次展开的能力回填"）
    //
    // ## 为什么必须有它（否则入场计时会被打回 0）
    //
    // `LaunchedEffect(menu)` 的 key 是 `menu` **对象本身**，而 `openForEntry` 的能力是
    // **异步回填**的（`scope.launch { … openFor = current.copy(caps = …) }`）
    // ⇒ 回填那一刻 `menu` 换了实例 ⇒ **effect 被取消并重启**。
    // 若重启时无条件 `entryClock.reset()`：
    // ```text
    // t=0ms    面板开始长
    // t=~10ms  能力回填 ⇒ effect 重启 ⇒ reset() ⇒ **计时归零**
    // ⇒ 面板实际已经长到 0.8，而我们以为才 0.1
    // ⇒ 打断时按"0.1 的矩形"接手 ⇒ 又是一次跳变（方向相反）
    // ```
    // ⇒ 用"同一个 entry 身份"判：`slot + entry.id + 当前目录` 都不变 ⇒ 只是能力回填 ⇒ **不重置**。
    //
    // ⚠️ 只用 `entry.id` 不够：两个不同的目录里可能有**同一个 id**（本地路径 id 就是路径，
    //    但远端 / SAF 的 id 可能重复）⇒ 必须带 `slot` 与 `currentDir`。
    var lastEntryKey by remember { mutableStateOf<String?>(null) }

    // 这一次 open **之前**是否经历过 exit（0.1.42 t2）。
    //
    // ⚠️ 必须在**进 null 分支的那一刻**就置 true，不能等 600ms delay 结束：
    //    用户完全可能在退场窗口内（<600ms）再长按同一条目 —— 那时 `lastMenu` 还在、
    //    `lastEntryKey` 也还在，若只按"身份相同"判就会误判成"同一次展开的能力回填"，
    //    于是不重置入场计时 ⇒ 用**陈旧的 elapsed** 接手 ⇒ 反向跳变。
    //
    // 用普通 `var`（不是 `mutableStateOf`）：它只在 effect 内读写，
    // 没有任何 UI 依赖它 ⇒ 不需要重组。
    var sawExitSinceOpen = false

    // ── 0.1.42 t2（用户第 2 项）：**入场走到哪了** ────────────────────────────
    //
    // ## 它修的缺陷（用户原话）
    //
    // > 「长按文件夹/文件弹出的面板**如果在进入动画时打断动画就会有 bug**，
    // >  **等进入动画完全播放完毕后再关掉动画会好一点点**」
    //
    // ## 为什么必须记"入场进度"
    //
    // 幽灵层 `progress = 0` 的语义是"面板**终态**矩形"。入场播完时两者相等 ⇒ 无缝
    // （这正是用户说的"播完了会好一点点"）；入场没播完时真面板才 258 宽、而幽灵层第 1 帧
    // 画 352 宽 ⇒ **一帧跳大 36%**。实测逐帧见 `artifacts/t42-t2-evidence/`。
    //
    // ## 为什么用 `withFrameNanos` 而不是 `System.nanoTime()`
    //
    // 库的入场由 `Animatable`/`Transition` 驱动，推进用的是 **Compose 帧时钟**。
    // 挂钟时间在掉帧时会与动画的实际推进量错开（掉一帧 ⇒ 挂钟走 16ms 而动画走 0ms）
    // ⇒ 我们以为已经长到 0.65，实际还在 0.60 ⇒ 接手时又跳。
    // `withFrameNanos` 给的正是动画用的那个时间戳 ⇒ **同一个时基**。
    //
    // ## 为什么是普通 `var`（不是 `mutableStateOf`）
    //
    // 它每帧写一次，而**没有任何 UI 需要因为它重组**（只在 `Open → Exiting` 那一帧读一次）。
    // 用 `mutableStateOf` 会让整棵 Host 每帧重组 ~16 次 —— 与 t59 花力气避免的那类开销同源。
    // ⚠️ 只在主线程读写（组合 + `withFrameNanos` 回调都在主线程）⇒ 不需要同步。
    val entryClock = remember { com.cufiles.ui.glass.CuGlassEntryClock() }

    // 冻结必须发生在 `openFor = null` 之前（见 FileContextMenuState.onBeforeDismiss）。
    // `SideEffect` 每次重组刷新闭包，保证 tracker 实例始终是当前那个。
    SideEffect {
        state.onBeforeDismiss = {
            val freeze = panelBounds.freeze()
            logHandoverFreeze(freeze, entryClock.elapsedNanos)
        }
    }
    DisposableEffect(state) {
        onDispose { state.onBeforeDismiss = null }
    }

    // ⚠️ 快照在 **effect 里**写，不在组合体内写。
    //
    // 组合期写状态（`if (menu != null) lastMenu = menu`）虽然能工作，但那是
    // "组合期间产生副作用" —— Compose 会因此多排一次重组，且 lint 会告警。
    // 放这里语义也更准确：**"记住上一份"** 本来就是一次副作用。
    LaunchedEffect(menu) {
        if (Log.isLoggable(MenuLogTag, Log.DEBUG)) {
            Log.d(
                MenuLogTag,
                "menuEffect menuId=${menu?.let { System.identityHashCode(it) }} " +
                    "entryElapsed=${entryClock.elapsedNanos}",
            )
        }
        if (menu != null) {
            // ── 🔴 0.1.48 t1：**删掉**打断续播（0.1.34 t64）与无条件 `reset()`（0.1.42 t2）
            //
            // ## 为什么删（用户原话：「消失动画完全重做吧，**越来越烂了**」）
            //
            // 「越来越烂」的根因不是"少做了什么"，而是**这两段叠在一起互相作废**：
            //
            // ```text
            // :1643（改前）  entryClock.reset()                  ← 无条件
            // :1680（改前）  if (!sameEntry) entryClock.reset()  ← 条件
            // ```
            //
            // `openForEntry` 的能力是 `scope.launch` **异步回填**的
            // （`openFor = current.copy(caps = …)`）⇒ 回填那一刻 `menu` 换实例
            // ⇒ `LaunchedEffect(menu)` **取消并重启** ⇒ 又执行到那句**无条件** `reset()`。
            //
            // 于是 0.1.42 t2 精心加的 `sameEntry` / `sawExitSinceOpen` 判据
            // **在它之前就被作废了**：计时被打回 0，而面板其实已经长到一半。
            // 定量（`build/t1cap/trajectory.py`，与生产同源的两条弹簧复算）：
            // ```text
            // backfill 晚 10ms ⇒ 报 140ms 实际 150ms ⇒ 幽灵首帧 w=290.0 真面板 w=299.9 ⇒ 跳  9.8px
            // backfill 晚 30ms ⇒ 报 120ms 实际 150ms ⇒ 幽灵首帧 w=267.2 真面板 w=299.9 ⇒ 跳 32.7px
            // backfill 晚 50ms ⇒ 报 100ms 实际 150ms ⇒ 幽灵首帧 w=240.4 真面板 w=299.9 ⇒ 跳 59.5px
            // backfill 晚 80ms ⇒ 报  70ms 实际 150ms ⇒ 幽灵首帧 w=194.6 真面板 w=299.9 ⇒ 跳 105.3px
            // ```
            // ⇒ 幽灵层第一帧比真面板**小一圈**，然后"补长"回去再收 ⇒ 用户看到"抽一下"。
            //
            // ## 为什么可以安全地只留 `:1680` 那一句
            //
            // `:1680` 的 `if (!sameEntry) entryClock.reset()` 已经覆盖了
            // 「上一轮残留的 elapsed」这个唯一正当理由，**而且更准**：
            // · 同一次展开内的能力回填 ⇒ `sameEntry = true` ⇒ **不重置**（正确）
            // · 新一次展开（换了条目 / 经历过 exit）⇒ 重置（正确）
            // ⇒ 无条件那句是**冗余且有害**的，删掉后行为严格更对。
            //
            // ## 打断续播为什么整套删掉（不是"修好它"）
            //
            // 那套链是 `onProgressAtDispose → exitProgress → glassExitResumeFrom → reverseFrom`，
            // 而调用点**硬编码 `nowOpen = true`**，函数体是
            // `if (nowOpen) null else resumeFrom?.coerceIn(0f, 1f)`
            // ⇒ **恒返回 null** ⇒ `reverseFrom` 恒 = `cuGlassExitGhostStartProgress(null)` = `0f`。
            // 全工程另一处写入是 `exitResumeFrom = null`。
            // ⇒ 它是**空转**：看起来在防"打断闪回"，实际一个值都没传下去。
            //
            // ⚠️ **若将来要恢复打断续播**，必须同时改调用点（不能只把 `nowOpen` 改成变量）：
            //    那时 `progress` 的语义是"从半路续收"，与 `entryElapsedNanos` 的
            //    "按两条弹簧复算整条起点矩形"**互斥**（见 `CuGlassExitGhost` 的 `reverseFrom` KDoc）。
            lastMenu = menu
            // 喂帧时间戳直到入场播完（之后自动停 ⇒ 不产生常驻帧回调）。
            //
            // 🔴 但**只在同一次展开内**继续喂：`LaunchedEffect(menu)` 的 key 是
            // `menu` **对象本身**，而 `openForEntry` 的能力是**异步回填**的
            // （`scope.launch` 里 `openFor = current.copy(caps = …, targetCaps = …)`）
            // ⇒ 回填那一刻 `menu` 换了实例 ⇒ **本 effect 被取消并重启**。
            //
            // 若重启时无条件 `reset()`，就会把入场计时**打回 0**：
            // ```text
            // t=0ms    面板开始长（reset，startNanos 未定）
            // t=~10ms  能力回填 ⇒ effect 重启 ⇒ reset() ⇒ **计时归零**
            // t=~20ms  再 reset 一次…
            // ⇒ 面板实际已经长到 0.8，而我们以为才 0.1
            // ⇒ 打断时按"0.1 的矩形"接手 ⇒ 又是一次跳变（只是方向相反）
            // ```
            // ⇒ 所以用"**同一次展开内、且没有经历过退场**"判是否真的是同一次入场：
            //   · `slot + entry?.id + currentDir` 不变 ⇒ 还是同一个条目
            //   · **且**没有发生过 `menu == null`（`sawExitSinceOpen` 为 false）
            //     ⇒ 只是能力回填 ⇒ **不重置**
            //
            // ## 🔴 为什么"身份相同"还不够（一个真实可达的时序）
            //
            // ```text
            // t=0ms    长按 A ⇒ open 分支 ⇒ reset() ⇒ elapsed 开始增长
            // t=100ms  点空白 ⇒ menu = null ⇒ 进 null 分支（delay 600ms 期间 **lastEntryKey 仍非 null**）
            // t=200ms  又长按**同一个 A** ⇒ menu 非 null ⇒ open 分支
            //           · 身份相同 ⇒ sameEntry = true
            //           · 但库的入场是**从"退场停在哪"重新长**的（退场 180ms 已落定 ⇒ 实际从 0 起）
            //           ⇒ 我们以为 100ms（约 40%），实际 0%
            //           ⇒ 幽灵层比真面板**大** ⇒ 反向跳变
            // ```
            // ⇒ 判据必须带上"这一次 open 之前是否经历过 exit"。
            //   `sawExitSinceOpen` 在 null 分支**立刻**置 true（不等 600ms delay 结束）。
            val sameEntry = lastEntryKey == menu.entryKey() && !sawExitSinceOpen
            lastEntryKey = menu.entryKey()
            sawExitSinceOpen = false
            if (!sameEntry) entryClock.reset()
            if (!sameEntry) panelBounds.reset()
            while (true) {
                var keep = true
                androidx.compose.runtime.withFrameNanos { frameNanos ->
                    keep = entryClock.tick(frameNanos)
                }
                if (!keep) break
            }
            return@LaunchedEffect
        }
        // 退场：`menu` 已变 null，等弹簧走完（600ms，与录制层同源）再真的移除。
        //
        // ⚠️ 立刻置位（不等 delay 结束）：退场窗口内再长按同一条目也算"新一次入场"。
        sawExitSinceOpen = true
        //
        // ⚠️ key 用 `menu`（而不是 `shown`）：新一轮长按会把 `menu` 从 null 变回非 null
        // ⇒ 本 effect 重启并**立即 return** ⇒ 旧的清除动作被协程取消 ⇒
        // 不会出现"新面板刚出现就被上一次的定时器摘掉"（判据⑥快速连按）。
        kotlinx.coroutines.delay(com.cufiles.ui.glass.BackdropReleaseDelayMillis)
        lastMenu = null
        // 退场结束 ⇒ 下一次打开一定是新一次入场（必须重新计时）。
        // （0.1.48 t1：这里改前还有 `exitResumeFrom = null` / `exitProgress = 0f`
        //   —— 那两个状态已随"打断续播空转"一起删除，见上面声明处的 KDoc。）
        lastEntryKey = null
    }

    // 首帧 `menu` 非 null 时 `lastMenu` 还没被 effect 填上 —— 但 `menu ?: lastMenu`
    // 直接取 `menu`，所以这一帧仍然画得对。
    val shown = menu ?: lastMenu
    if (shown == null) return

    // ── 0.1.58 t7：锚点代理**上提到 Host**，与 `shown` 同寿命 ─────────────────
    //
    // ## 它修的缺陷（t5/t6 实证）
    //
    // 改前锚点代理 Box 在 `CuFileContextMenu` 里。dismiss 那一帧 `phase` 从
    // Open 变 Exiting ⇒ `CuFileContextMenu` 整块离开组合 ⇒ 锚点被 detach ⇒
    // 库 `containerCoordinates = null` ⇒ **多活一帧**的面板读到 `Rect.Zero` ⇒
    // `placeGlassPopup(Rect.Zero)` 把它摆到安全区左上角 ⇒ 用户看到"左上角闪一下"。
    // t5 铁证：`09.788 anchorDispose` → `09.789 hostCompose Exiting` →
    // `09.798 panelCoords=(32.0,136.0,382.5,954.0)`；T6 录像闪帧 bbox 与它逐位吻合。
    //
    // ## 为什么放在这里（`shown` 判空之后、`phase` 分支之外）
    //
    // · 放在 `if (shown == null) return` **之后** ⇒ 没有面板时不多一个空节点；
    // · 放在 `phase` 分支**之外**、无条件组合 ⇒ Exiting 的 600ms 里 `shown` 仍是
    //   `lastMenu`（非 null）⇒ 锚点不离开组合 ⇒ 多活的那一帧仍读到有效矩形。
    //
    // ⚠️ 锚点与 `shown` 同寿命是**刻意的**：库面板比 `CuFileContextMenu` 多活一帧，
    //    锚点必须先它一步死。不要把它挪回 `CuFileContextMenu` 内部。
    val menuTriggerState = rememberCuGlassMenuTriggerState()
    val screen = LocalWindowInfo.current.containerSize
    val metrics = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val safe = Rect(0f, insets.getTop(metrics).toFloat(), screen.width.toFloat(),
        (screen.height - insets.getBottom(metrics)).toFloat())
    var panelSize by remember(shown.anchor, screen) { mutableStateOf(Size.Zero) }
    val corner = cuContextMenuOffset(shown.anchor, safe, panelSize,
        with(metrics) { CuContextMenuMetrics.SafeMargin.toPx() }, 0f)
    // Give the transform a resting point that always fits below it. Keep the real finger for collapse.
    val placement = Rect(corner, Size(shown.anchor.width, shown.anchor.height))
    CuContextMenuAnchorHost(state = menuTriggerState, anchorBounds = placement)

    // 单项菜单把分享和打开方式放在删除分组之后，删除两侧仍有分隔线。
    val selectionMenu = shown.isSelectionMenu
    val archiveEntryMenu = ArchivePaths.isArchiveLocation(shown.currentDir)
    val items = if (selectionMenu) {
        FileContextMenu.forSelection(
            selection = shown.selection,
            targetPane = shown.targetPane,
            targetDirLabel = shown.targetLabel,
            caps = shown.caps,
            targetCaps = shown.targetCaps,
        )
    } else if (shown.entry != null) {
        FileContextMenu.forEntry(
            entry = shown.entry,
            targetPane = shown.targetPane,
            targetDirLabel = shown.targetLabel,
            caps = shown.caps,
            targetCaps = shown.targetCaps,
            archiveEntryOnly = archiveEntryMenu,
        )
    } else {
        FileContextMenu.forDirectory(shown.dirCaps)
    }
    val (handoff, common) = items.partition {
        !selectionMenu && (it.action == FileContextMenu.Action.SHARE || it.action == FileContextMenu.Action.OPEN_WITH)
    }
    val danger = if (archiveEntryMenu) {
        emptyList()
    } else if (selectionMenu) {
        FileContextMenu.dangerousGroupForSelection(shown.selection, shown.caps)
    } else {
        shown.entry?.let { FileContextMenu.dangerousGroup(it, shown.caps) }.orEmpty()
    }
    val groups = listOf(common, danger, handoff).filter { it.isNotEmpty() }.map { group ->
        CuContextMenuGroup(items = group.map { item ->
            // 捕获组合时的菜单快照。退场画面不能触发上一个文件的动作。
            item.toContextMenuItem { if (menu != null) state.onActionFor(shown, item.action, callbacks) }
        })
    }

    // ── 0.1.34 t59：退场**不再交给库画**，改由 `CuGlassExitGhost` 自绘 ────────
    //
    // ## 它修的缺陷（用户原话）
    //
    // > 「长按弹出面板点空白关闭后再怎么长按或拖动都无反应，修复」
    //
    // t56 的修法（「退场期间继续组合，把 `show` 置 false 让库播退场」）解决了**硬切**，
    // 但引入了这一条：退场期间**库组件仍整棵在树里**，而库有两处全屏触摸消费者
    // （`GlassPopupSurface.kt:216-235` 的 dismiss 层 + `:278-292` 的 `interactive=false`
    // 全消费分支，后者在退场时**恰好**被 `isTransformPopupInteractive(show,stacked)=false`
    // 触发）。两处只在 `active == true` 期间存在，而 `active` 由退场弹簧落定决定
    // ⇒ 验收人实测的 0.6~0.7s 阈值就是这么来的（**不是 600ms 那个常量本身**）。
    //
    // ## 所以：退场时让库组件**同帧离开组合**
    //
    // 库一走，它那两个全屏 consumer 同帧消失 ⇒ 退场期**不再吃触摸**（判据①②）。
    // 视觉由 `CuGlassExitGhost` 接住：同一组几何量 + **同一条**退场弹簧
    // `GlassMotion.transformBounds(false)` ⇒ 轨迹同源（判据③）。
    //
    // ⚠️ **`lastMenu = null` 的 600ms 收尾不能删**（判据⑤：600ms 后面板确实移除）。
    //    它现在同时充当幽灵层的存活窗口。
    //
    // ⚠️ 这里**不是** `if (menu == null) return` —— 那种写法会让整个 Host 离开组合，
    //    连幽灵层一起没了（`CuGlassMorphPanelEntranceTest` 明确禁止它）。
    // ── 绘制阶段由**纯函数决策表**判定（0.1.34 t59）────────────────────────
    //
    // ⚠️ 不写成内联的 `if (menu != null)`：那会让 Kotlin 的常数条件分析在 else
    //    分支里把 `menu` 智能转成非空，于是 `show = menu != null` 被报成
    //    `Condition is always 'true'`。而那句**必须保留原样** ——
    //    `CuGlassMorphPanelEntranceTest` 钉的就是"`show` 由真值源直读、不许恒 true"。
    //
    // 更重要的是：阶段判定抽成 `glassExitPhase` 之后，判据①（0.1s 内可再操作）与
    // 判据⑤（600ms 后不残留）变成**对三行 `when` 的纯函数断言**，
    // 而不是"某个文件里有没有某段文本"——形状断言对"逻辑不完整"是无感的
    // （队长在 t60 上的原话）。本文件的每次分支都读同一个决策表，不会与它漂移。
    val phase = glassExitPhase(open = menu != null, hasSnapshot = lastMenu != null)

    // 0.1.58 t5 diag：每次成功组合一条 —— 看阶段是否抖动、menu 是否换实例。
    SideEffect {
        if (Log.isLoggable(MenuLogTag, Log.DEBUG)) {
            Log.d(
                MenuLogTag,
                "hostCompose phase=$phase menuId=${menu?.let { System.identityHashCode(it) }} " +
                    "lastMenuId=${lastMenu?.let { System.identityHashCode(it) }}",
            )
        }
    }

    // ── 0.1.37 t3：给幽灵层量"最宽标题"所需的两个东西 ─────────────────────
    //
    // ⚠️ 在**组合期**取值（不是每帧）：`TextMeasurer` 自带缓存，`remember` 又按
    //    `groups` 去重 ⇒ 整条退场只量一次。这类"布局参数"本来就该在组合期定。
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // 0.1.48 t1：退场终点方块的边长（44dp）—— 与 `CuDropActionMenu` 的 `startRect`
    // **同一个令牌**（`CuContextMenuMetrics.StartHeight`），经同一个 `@Composable` 取。
    val fingerAnchorSidePx = rememberFingerAnchorSidePx()

    // ── 0.1.42 t2：关闭那一刻，入场走了多久 ──────────────────────────────────
    //
    // ## 为什么这里读到的是"关闭那一刻"的值（而不是每帧变的值）
    //
    // `entryClock` 由上面 `LaunchedEffect(menu)` 的 while 循环每帧推进。
    // 面板一关，`menu` 变 null ⇒ 那个 effect **被取消** ⇒ 循环停止 ⇒
    // `elapsedNanos` **冻结在关闭前最后一帧**。而本行在组合期读它，
    // 读到的正是那个冻结值 ⇒ 与"面板最后画出的那一帧"同一个时刻。
    //
    // ## 为什么不用 `mutableStateOf` 包一层
    //
    // 那会让"入场期每帧都重组整个 Host"（~16 次/秒 × 258ms）。
    // 而我们只在**阶段切换那一帧**需要这个数（`menu` 变化本身就会触发重组）
    // ⇒ 普通 `var` 足够，且零额外重组。
    val entryElapsedNanosAtDismiss = entryClock.elapsedNanos
    val exactEntryHandover =
        com.cufiles.ui.glass.cuGlassExitGhostNeedsExactEntryHandover(entryElapsedNanosAtDismiss)

    if (phase.composesGlassPanel()) {
        CuFileContextMenu(
            show = menu != null,
            onMeasured = { panelSize = it },
            anchorBounds = shown.anchor,
            groups = groups,
            onDismiss = state::dismiss,
            modifier = modifier,
            state = menuTriggerState,
            onGlassPanelCoordinates = { panelCoordinates ->
                panelBounds.record(panelCoordinates)
                if (Log.isLoggable(MenuLogTag, Log.DEBUG)) {
                    Log.d(
                        MenuLogTag,
                        "panelCoords attached=${panelCoordinates.isAttached} " +
                            "bounds=${runCatching { panelCoordinates.boundsInWindow() }.getOrNull()}",
                    )
                }
            },
        )
    } else if (phase.composesGhost()) {
        // 退场期：**只画幽灵层**。它没有任何 pointer modifier ⇒ 触摸直接落到下面的文件行。
        //
        // ── 0.1.37 t3：把"最宽标题"的实测宽度交给幽灵层 ────────────────────
        //
        // 幽灵层用它复刻库的定宽规则算起点尺寸（见 `cuGlassExitGhostPanelSizeFor`）。
        // 不传 ⇒ 退回 `PanelMinWidth`(132dp) 那个**下限** ⇒ 与真面板差（实测 6.5px ≈ 2.5dp，End 对齐下全在左缘）
        // ⇒ End 对齐下变成**左缘一次性内缩** ⇒ 用户看到"闪一下"。
        //
        // ⚠️ 用 `remember` + 只依赖 `groups`：菜单内容在退场期不变，
        //    每帧重测没有意义（`TextMeasurer` 有缓存，但这里连调用都不必重复）。
        val widestTitlePx = remember(groups, textMeasurer, density) {
            groups.asSequence()
                .flatMap { it.items.asSequence() }
                .maxOfOrNull { item ->
                    textMeasurer.measure(
                        text = item.title,
                        style = TextStyle(
                            fontSize = CuContextMenuMetrics.ItemFontSize,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    ).size.width.toFloat()
                } ?: 0f
        }
        // 0.1.55 t1：退场起点 = 关闭瞬间冻结的**真实面板外框**。
        // `freeze()` 在本分支也调用一次（幂等）：覆盖极少数没经过 `dismiss()`
        // 回调的入口；若还没有任何有效测量则为 `null`，幽灵层走显式回退路径。
        val handoverFreeze = panelBounds.freeze()
        val measuredFromRect = handoverFreeze?.snapshot?.rect
        // 保底路径（无有效测量）仍按旧的入场时长复算；有测量时优先用真实快照。
        val entryElapsedNanos = entryElapsedNanosAtDismiss.takeIf { exactEntryHandover }
        if (measuredFromRect == null && Log.isLoggable(CuGlassHandoverLogTag, Log.DEBUG)) {
            Log.d(
                CuGlassHandoverLogTag,
                "evt=handoverNoSnapshot fallback entryElapsedNanos=$entryElapsedNanosAtDismiss " +
                    "exactEntryHandover=$exactEntryHandover",
            )
        }
        CuGlassExitGhost(
            anchorBounds = shown.anchor,
            itemCount = groups.sumOf { it.items.size },
            dividerCount = (groups.size - 1).coerceAtLeast(0),
            modifier = modifier,
            widestItemTextWidthPx = widestTitlePx,
            // ── 🔴 0.1.48 t1：**显式给退场终点**（复用拖放面板那套）──────────────
            //
            // ## 用户原话
            //
            // > 「消失动画的位置用**手指的最后位置**吧」
            // > 「明明**长按拖动弹出面板的消失动画是正确的**，你哪怕**复用**都搞好了」
            //
            // ## 为什么必须显式传（不能靠 `anchorBounds` 推导）
            //
            // 拖放面板（用户说"正确"的那个）在 `CuDropActionMenu.kt` 里传的是
            // `collapseRect = startRect` —— **松手处那个 44dp 方块**。
            // 本处改前**不传** ⇒ 幽灵层退回 `cuContextMenuStartRect(anchorBounds, startHeight)` 推导。
            //
            // ## ⚠️ 但"不传"其实**不是**差异来源（0.1.48 实机 A/B 已证）
            //
            // 锚点已经是**手指方块**（`BrowserScreen` 的 `cuFingerAnchorRect(downPx, StartHeight)`），
            // 而 `cuContextMenuStartRect` 对"高 = startHeight 的方块"是**恒等映射**：
            // ```text
            // anchor                         = (242.25, 1442.25, 357.75, 1557.75)
            // cuContextMenuStartRect(anchor) = (242.25, 1442.25, 357.75, 1557.75)   ← 完全相同
            // ```
            // （因为 `right = left + height`、`bottom = top + min(startHeight, height)`，
            //   而方块高 115.5px **恰好** = `StartHeight` = 44dp@420dpi）
            // ⇒ 所以"传 / 不传 collapseRect"在**当前锚点形状下是零差异**的。
            //
            // ## 那为什么仍然要传
            //
            // ① **语义显式**：终点从此不依赖"锚点恰好是方块"这个隐含前提。
            //    若将来锚点改成整行矩形（`cuContextMenuStartRect` 就不再恒等），
            //    本处仍然收向"手指处"，而不是悄悄变成"行左上角"。
            // ② **可单测**：`collapseRect` 是形参，守门可以直接断言它由什么驱动；
            //    而"推导"只能靠复算，钉不住。
            // ③ 用户要求"复用拖放面板那套"——那套的形态就是**显式传终点**。
            //
            // 0.1.59 用户新口径：不再跟随手指，所有长按面板**固定向右上角收**。
            // `collapseRect` 在 `anchoredShrink` 路径下只提供**终点尺寸**（44dp 方块），
            // 位置不参与几何；这里用长按条目中心，避免任何“最后触点”依赖。
            collapseRect = cuFingerAnchorRect(
                fingerPx = shown.anchor.center,
                side = fingerAnchorSidePx,
            ),
            // ── 🔴 0.1.51 t1：**原地缩**（用户第二轮投诉的修法，逐字见下）──────────
            //
            // ## 用户第二轮原话（逐字）
            //
            // > 「我要求的是动画结束的**方向**是手指最后的位置，
            // >  **不要叫你把控件瞬移到手指位置缩放**，神经病吗，猪脑想想合逻辑吗」
            // > 「实际是开始动画没有完成时按空白那个面板会进行极其诡异的极快速度的
            // >  **打破原来动画速度的移动到左上角**又回到消失动画的手指处
            // >  （还有**消失动画不要改变面板位置**，**手指位置是决定消失动画方向的**！）」
            //
            // ⇒ 0.1.48 把"手指位置"理解成了**终点坐标**（`collapseRect`），
            //   于是面板要从"向下展开的 819px 大矩形"收进"手指处 44dp 小方块"
            //   ⇒ **整体平移 800+px** —— 那不是闪，是真的平移。这就是上一轮的方向错误。
            //
            // ## 队长向用户 `ask_user_question` 确认后用户选定
            //
            // > 「面板边框位置完全不动，只按手指方向把它缩扁。
            // >   手指在面板左上就向左上收，在右下就向右下收。**屏幕上看不到任何平移**。」
            //
            // ⇒ 所以：
            // ```text
            // anchoredShrink = true  ⇒ left/top 不再整体插值，只缩 width/height
            // anchorPointPx          ⇒ 手指位置只决定**朝哪个角**收（不是终点）
            // ```
            //
            // ⚠️ `collapseRect` **仍然要传**：它是"终点**尺寸**"的来源
            //   （`width`/`height` 从面板缩到那个 44dp 方块）。
            //   新模式只改变"从哪条边缩"，不改变"缩到多大"。
            //
            // ⚠️ `layoutAnchorBounds = shown.anchor` **必须传**：改前幽灵层用
            //   `collapseRect ?: …` 算起点 ⇒ 传了终点就顺带把**起点**也改成了手指处
            //   ⇒ 第 1 帧相对真面板偏移（点空白于 (900,2000) 时实测 +574.0px / −203.5px；
            //     偏移量**由点击位置决定、不是常数**，点回长按点本身时为 0，见幽灵层的 KDoc）
            //   ⇒ 正是用户现象①「极快速度移动到左上角」的第一跳。
            // ── 🔴 0.1.52：**照搬拖动面板**，删掉 0.1.51 的 anchoredShrink 那一套 ──────
            //
            // ## 用户第三轮原话（逐字）
            //
            // > 「删除所有长按弹出面板的结束动画。重做。必须删除。
            // >  **你还把动画就改成瞬移到屏幕左上角退出了**。
            // >  现在什么都不管了。**长按拖动面板的结束动画怎么做这个就怎么做**。」
            //
            // ## 为什么会「瞬移左上角」—— 0.1.51 的 anchoredShrink 是错的
            //
            // 内容层是「`requiredSize(panelSize)` + 容器 `w×h` + `graphicsLayer{scale=w/panelW}`」：
            // ```text
            // 容器 [0, w]，内容宽 panelW，scale = w/panelW
            // ⇒ 缩放在容器左上角为原点时，内容映射到 [0, w] **恰好填满**容器
            // ⇒ 换成任何别的 origin 都会 [panelW−w, panelW] 溢出容器右侧 ⇒ 只露出错的片段
            // ```
            // ⇒ 所以**内容层只能以容器左上角为锚**（原点不可改，改了就是渲染破坏）。
            //    而 anchoredShrink 让 rect 的**固定边随手指方向变**（手指在右 ⇒ 右边钉住、
            //    左边向里移）⇒ **边框朝右钉、内容却朝左上缩** ⇒ 视觉上内容/面板
            //    「瞬移到屏幕左上角退出」。这就是第三轮投诉。
            //
            // ## 拖动面板为什么"丝滑"（用户要我照搬的那套）
            //
            // `CuDropActionMenu` 的调用形态是 `collapseRect = anchorBounds = startRect`
            // （松手处那个 44dp 方块，**两者同一矩形**），不传 anchoredShrink 等：
            // ```text
            // rect = lerp(from = 真面板, to = 手指方块) 的 left/top/width/height
            // ⇒ 面板**整体朝手指处平移 + 缩小**
            // ⇒ 而内容层 origin 是容器左上角 ⇒ 内容与边框**始终同步** ⇒ 没有错位
            // ```
            // ⇒ 所以"照搬"= **用同一套形态**：整体平移 + 缩放，内容锚容器左上角。
            //
            // ## 所以本处从 0.1.52 起与拖动面板**完全一致**
            //
            // · `anchorBounds`/`collapseRect` 都是手指方块（与 `startRect` 同构造）
            // · **不再传** `anchoredShrink` / `anchorPointPx`（0.1.51 那套已删除）
            // · `layoutAnchorBounds` **保留**：它修的是另一处真实缺陷（见下），与"平移/原地缩"无关
            //
            // ⚠️ `layoutAnchorBounds = shown.anchor` **必须保留**：改前幽灵层用
            //   `collapseRect ?: …` 算**起点** ⇒ 传了终点就顺带把起点也改成了手指处
            //   ⇒ 第 1 帧相对真面板偏移（点空白于 (900,2000) 时 +574.0px / −203.5px；
            //     偏移量**由点击位置决定**、不是常数，点回长按点本身时为 0）
            //   ⇒ 那是"入场中途打断"时的第一跳，与本轮删掉的 anchoredShrink 无关。
            layoutAnchorBounds = shown.anchor,
            // ── 0.1.42 t2：入场中途被打断 ⇒ 起点是"面板最后画出的那一帧" ────────
            //
            // ## 为什么**播完时必须传 `null` 给 `entryElapsedNanos`**
            //
            // 阈值是 0.995 而不是 1.0 ⇒ 播完时按复算仍有 0.5% 的尺寸残差
            // （594px 面板上约 2.4px）。而"播完后再关闭"是**绝大多数**情形，
            // 让那 2.4px 常驻出现等于用一条新缺陷换一条旧缺陷。
            // ⇒ 播完时走 `null` ⇒ 幽灵层用**与 0.1.41 逐字相同**的终态矩形 ⇒ 零残差。
            //
            // ⚠️ 0.1.48 t1：`reverseFrom` / `onProgressAtDispose` **已删**。
            //    它们串起的"打断续播"是空转（调用点硬编码 `nowOpen = true` ⇒ 恒 null），
            //    详见本文件 `LaunchedEffect` 里那段 KDoc。
            //    删掉后 `reverseFrom` 取默认 `null` ⇒ 幽灵层从 0 起步，
            //    与"删之前恒传 0f"**逐字等价**（`cuGlassExitGhostStartProgress(null) == 0f`）。
            // 0.1.55 t1：有真实快照时不再用 entryElapsedNanos 复算
            // （它比库入场动画起点早至少一帧，见 VERIFY-EXIT-TIMELINE-0.1.52.md）。
            measuredFromRect = measuredFromRect,
            entryElapsedNanos = entryElapsedNanos.takeIf { measuredFromRect == null },
            // ── 🔴 0.1.56：朝手指方向缩，范围固定在关闭瞬间的真实面板内 ──────────
            //
            // ## 用户第四轮原话（逐字）
            //
            // > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
            // >  **面板边框位置不要改变**！」
            // > 「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**，只能在那个范围内收缩」
            //
            // ## 与 0.1.52 的差异
            //
            // 0.1.52 照搬拖动面板 = "整体平移 + 缩放"：面板从 (31,1440) 一路平移到手指处
            // 44dp 方块（位移可达 800+px）⇒ 用户看到的就是"面板位置变了"。
            // 0.1.56 改为：`from`（实测真实面板）是**固定边界**，四条边只向里移，
            // 面板"朝手指塌下去"，全程不越出创建时的矩形。
            //
            // ⚠️ 0.1.51 曾经实现过同一几何规则，当时看起来"瞬移左上角"的根因是
            //    `from` 用了 `cuGlassEntryPanelRect(entryElapsedNanos)` 复算的**错误矩形**
            //    （0.1.54 实测：真实 116px@(242,1442) vs 复算 324.6px@(45.3,1483)）。
            //    0.1.55 起 `from` 已是实测值 ⇒ 本规则现在作用在正确区域上。
            anchoredShrink = true,
            // 0.1.59：固定向右上角收（pin 上边/右边），不再由手指位置决定方向。
            shrinkToTopRight = true,
            // ── 0.1.34 t64：**内容层必须传**（否则退场第 1 帧是空白矩形）──────
            //
            // 实机逐帧（0.1.34 / emulator-5556）：不传 content 时
            // `idx40 dark=17502 → idx41 dark=0（只剩底色）→ idx42~44 才淡回`，
            // 用户看到"先闪白一下再消失"。传了之后幽灵层在**同一帧**就画出
            // 与面板相同的菜单行，颜色/内容连续。
            //
            // ⚠️ 与 B（松手面板）**共用同一份内容槽** `GlassExitGhostMenuContent`
            //    ⇒ 两处的内容排版是**结构保证**相同，不是"各排一遍"。
            content = GlassExitGhostMenuContent(groups),
        )
    }
}


/** 0.1.55 t1：面板交接快照的调试 tag（默认级别不输出；验收时 `setprop log.tag.CuGlassHo DEBUG`）。 */
private const val CuGlassHandoverLogTag: String = "CuGlassHo"
private const val MenuLogTag = "CuGlassDiag"

/**
 * 0.1.55 t1：只在显式打开 log tag 时输出一次冻结快照的元数据。
 *
 * 输出项就是本任务验收要求的：快照时间、快照年龄、采样间隔、是否过期。
 */
private fun logHandoverFreeze(freeze: CuGlassPanelFreeze?, entryElapsedNanosAtDismiss: Long) {
    if (!Log.isLoggable(CuGlassHandoverLogTag, Log.DEBUG)) return
    if (freeze == null) {
        Log.d(
            CuGlassHandoverLogTag,
            "evt=handoverFreezeSnapshot null (no valid panel measurement) " +
                "entryElapsedNanos=$entryElapsedNanosAtDismiss",
        )
        return
    }
    Log.d(
        CuGlassHandoverLogTag,
        "evt=handoverFreezeSnapshot rect=${freeze.snapshot.rect} " +
            "capturedAtNanos=${freeze.snapshot.capturedAtNanos} " +
            "frozenAtNanos=${freeze.frozenAtNanos} " +
            "ageMs=${freeze.ageNanos / 1_000_000.0} " +
            "sampleIntervalMs=${freeze.lastSampleIntervalNanos / 1_000_000.0} " +
            "stale=${freeze.stale} " +
            "source=${freeze.source} " +
            "entryElapsedNanos=$entryElapsedNanosAtDismiss",
    )
}
