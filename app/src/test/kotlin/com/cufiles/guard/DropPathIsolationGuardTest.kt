package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **"串线"的结构性守门**（0.1.27 t20）。
 *
 * ## 用户报的缺陷（原话）
 *
 * > 「跨栏松手后点『复制/移动』，竟然**又弹出普通文件长按面板**。**两个交互串线。**」
 *
 * ## 根因（上轮实测）
 *
 * 上轮为了让拖放"能执行"，`onCopy`/`onMove` 两处**转调了 `fileMenu.openForEntry`**
 * （打开普通长按菜单）—— 于是点"复制"时：
 * ```
 * 点复制 → openForEntry → 弹出普通文件菜单 → 用户又看到一堆无关动作
 * ```
 * **⇒ 两个独立交互被同一条路径触发 ⇒ 串线。**
 *
 * ## 本守门守两件事
 *
 * | # | 断言 | 用户原话 |
 * |---|---|---|
 * | 1 | 拖放路径**不得调用**长按菜单的三条入口 | 「『复制/移动』绑定专用回调，**不能转调** `onFileLongClick` / `showActionsForItem` / "先显示通用菜单再模拟点某项"」|
 * | 2 | `FileActions` 与 `DropChoice` 必须是**同一个 sealed 状态**（不是两个 Boolean）| 「用**同一个互斥状态**，**不准用两个独立 Boolean**」|
 */
class DropPathIsolationGuardTest {

    private fun source(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/$rel"),
            File(cwd, "app/src/main/kotlin/$rel"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue("找不到 $rel", hit != null)
        return hit!!.readText()
    }

    /**
     * **拖放的动作入口不得转调长按菜单**。
     *
     * 检查 `startDropTransfer` 的函数体里**没有** `openForEntry` /
     * `showActionsForItem` / `onFileLongClick`。
     */
    @Test
    fun `the drop path never calls the long-press menu`() {
        val src = sanitize(source("com/cufiles/ui/browser/FileContextMenuHost.kt"))

        // 取出 startDropTransfer 的函数体（按花括号配平）
        val marker = "fun startDropTransfer("
        val start = src.indexOf(marker)
        assertTrue(
            "⚠️ `FileContextMenuHost.kt` 里找不到 `startDropTransfer` —— " +
                "若它被改名/删了，拖放就没有专用入口了（本守门失效，请同步更新）",
            start >= 0,
        )
        var depth = 0
        var end = start
        var seenBrace = false
        for (i in start until src.length) {
            when (src[i]) {
                '{' -> { depth++; seenBrace = true }
                '}' -> { depth--; if (seenBrace && depth == 0) { end = i; break } }
            }
        }
        val body = src.substring(start, end + 1)

        val forbidden = listOf("openForEntry", "showActionsForItem", "onFileLongClick")
        val hits = forbidden.filter { body.contains(it) }
        assertFalse(
            buildString {
                appendLine("⚠️ `startDropTransfer` 里出现了长按菜单的入口：$hits")
                appendLine("  用户原话：「『复制/移动』绑定**专用回调**，**不能转调**")
                appendLine("  `onFileLongClick` / `showActionsForItem` 或『先显示通用菜单再模拟点某项』。」")
                appendLine()
                appendLine("  ⇒ 转调的结果就是用户报的「点复制又弹普通长按面板」（两个交互串线）。")
            },
            hits.isNotEmpty(),
        )
    }

    /**
     * **互斥浮层必须是同一个 `sealed` 状态**，且**只保留真正会被渲染的那些分支**。
     *
     * 用户原话：「用**同一个互斥状态**，**不准用两个独立 Boolean** 分别控制。」
     *
     * ⇒ 两个 Boolean 有 4 种组合，`(true, true)` 是**非法态**；
     *   而非法态能被表示 ⇒ 一定出现 ⇒ 那正是串线的机制。
     *
     * ## 0.1.28 t48 的第二半：`FileActions` 必须**不存在**
     *
     * 这条原来断言的是「`FileActions` 必须是 `Overlay` 的子类型」——
     * 但那个态**从未被渲染侧读取**（普通长按面板由 `fileMenu` 自己渲染），
     * 而 `dismiss()` 只有 `DropChoice` 会调 ⇒ 置了之后**永久回不到 `None`**。
     *
     * 而 `blocksTouches()` 的实现是 `overlay != Overlay.None` ——
     * ⇒ 谁哪天把 `blocksTouches()` 接上做"面板挡住底层"，就是
     *   **「长按一次之后整个列表点不动」**（与本轮修的"Popup 截走手势"同族）。
     *
     * ⇒ 已删除该分支，本断言**反向**钉住"不许加回来"。
     */
    @Test
    fun `the two overlays share one sealed state`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))

        assertTrue(
            "⚠️ `CrossPaneDragHost.kt` 里找不到 `sealed interface Overlay` —— " +
                "用户要求两个浮层用**同一个互斥状态**。\n" +
                "  若改成两个 Boolean，`(true, true)` 这个非法态就会被表示出。",
            Regex("""sealed\s+interface\s+Overlay""").containsMatchIn(src),
        )
        assertTrue(
            "`DropChoice` 必须是 `Overlay` 的子类型",
            Regex("""data\s+class\s+DropChoice[^)]*\).*:\s*Overlay""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(src),
        )
        // ⚠️ 0.1.28 t48：反向断言 —— 死态不许加回来
        assertFalse(
            buildString {
                appendLine("⚠️ `Overlay.FileActions` 被加回来了：")
                appendLine("  ⇒ 它没有任何渲染读取点（普通长按面板由 `fileMenu` 自己渲染），")
                appendLine("    且 `dismiss()` 只有 `DropChoice` 会调")
                appendLine("  ⇒ 置了之后 `overlay` **永久回不到 `None`**")
                appendLine("  ⇒ 而 `blocksTouches()` 是 `overlay != Overlay.None`")
                appendLine("  ⇒ 谁接上 `blocksTouches()` 就是「长按一次之后整个列表点不动」。")
                appendLine()
                appendLine("  「原地松手弹普通长按面板」由 `ReleaseResult.OpenFileActions`")
                appendLine("  → `fileMenu.openForEntry(...)` 负责，**不要**用浮层态表达。")
                appendLine("  详见 `Overlay` 的 KDoc（t48 记录）。")
            },
            Regex("""data\s+class\s+FileActions\b""").containsMatchIn(src),
        )
        // 它的构造函数也不许回来（否则又是一条能置死态的路径）
        assertFalse(
            "⚠️ `DragOverlayState.openFileActions(` 被加回来了 —— " +
                "它是 `Overlay.FileActions` 的唯一构造路径，会让 `overlay` 永久卡死。",
            Regex("""fun\s+openFileActions\s*\(""").containsMatchIn(src),
        )
        // 持有者必须**单字段**（不是两个 Boolean）
        assertTrue(
            "⚠️ `DragOverlayState` 必须是**单字段**持有（`var overlay: Overlay`）—— " +
                "两个独立字段就是用户禁止的形态。",
            Regex("""var\s+overlay\s*:\s*Overlay\s+by""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ `DragOverlayState` 里不得出现 `showFileActions` / `showDropChoice` 这类独立 Boolean 字段。",
            Regex("""var\s+show(FileActions|DropChoice)\s*:\s*Boolean""").containsMatchIn(src),
        )
    }

    /**
     * **点动作只发一次**：`chooseDropAction` 必须先切 `Closing` **再**入队。
     *
     * ## 为什么顺序重要
     *
     * 若先入队再切态，两次快速点击之间**两次入队都可能成立** ⇒ 用户点一次、传输跑两次。
     * 先切态 ⇒ 第二次进入时 `overlay as? DropChoice` 已为 null ⇒ 直接 return。
     */
    @Test
    fun `choosing an action enqueues exactly once`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))

        val fn = src.indexOf("fun chooseDropAction(")
        assertTrue("找不到 `chooseDropAction`", fn >= 0)
        // 取函数体
        var depth = 0; var end = fn; var seen = false
        for (i in fn until src.length) {
            when (src[i]) {
                '{' -> { depth++; seen = true }
                '}' -> { depth--; if (seen && depth == 0) { end = i; break } }
            }
        }
        val body = src.substring(fn, end + 1)

        val closingIdx = body.indexOf("Overlay.Closing(")
        val enqueueIdx = body.indexOf("enqueue(")
        assertTrue("`chooseDropAction` 里找不到 `Overlay.Closing(` 切换", closingIdx >= 0)
        assertTrue("`chooseDropAction` 里找不到 `enqueue(`", enqueueIdx >= 0)
        assertTrue(
            buildString {
                appendLine("⚠️ `Overlay.Closing(` 必须在 `enqueue(` **之前** —— 现在顺序反了。")
                appendLine("  Closing 位置 = $closingIdx，enqueue 位置 = $enqueueIdx")
                appendLine()
                appendLine("  先切态 ⇒ 第二次点击时 `overlay as? DropChoice` 为 null ⇒ 直接 return（只发一次）")
                appendLine("  后切态 ⇒ 两次快速点击之间两次入队都成立 ⇒ **用户点一次、传输跑两次**")
            },
            closingIdx < enqueueIdx,
        )
    }

    // ═══════════════════════ 退场动画（用户原话：移除就永不播放）

    /**
     * **渲染条件必须同时接受 `Closing`**。
     *
     * ## 用户原话
     * > 「如果一设 `visible=false` 就从组合树移除，**退出动画永远不会播放**。」
     *
     * ⇒ 若渲染只认 `DropChoice`，点动作后 `overlay` 立刻变 `Closing`
     *   ⇒ 面板被移出组合树 ⇒ **库根本没机会播退场**。
     */
    @Test
    fun `the panel stays composed while closing`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ 找不到对 `Overlay.Closing` 的渲染处理 —— 退场期间面板会被移出组合树，" +
                "退出动画永远不播放（用户原话）。",
            Regex("""is\s+Overlay\.Closing\s*->""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `show =` 不得恒为 `true` —— 退场时必须 `false` 让库播退出动画。",
            Regex("""show\s*=\s*stillOpen""").containsMatchIn(src),
        )
    }

    /**
     * **退场结束后必须真的回到 `None`**（否则 `Closing` 永远停留）。
     *
     * ## 为什么这条必要
     *
     * `Overlay.Closing` 若没有人置回 `None`：
     * - 面板永远留在树里
     * - `blocksTouches()` 恒真 ⇒ **底层永远点不动**（比"动画不播"更严重）
     */
    @Test
    fun `closing eventually returns to none`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ `BrowserScreen` 里没有调用 `finishClosing(` —— `Overlay.Closing` 会永远停留，" +
                "底层从此点不动。",
            Regex("""finishClosing\s*\(""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `finishClosing` 必须有延迟（≥ 600ms）—— 立即置 `None` 会让退场动画被截断；" +
                "而库的 `transformBounds(false)` ≈ 450ms 落定。",
            Regex("""delay\s*\(\s*600\s*\)""").containsMatchIn(src),
        )
    }

    /**
     * **退场期间锚点不得从屏幕原点开始**（传 `Rect.Zero` 会"闪一下"）。
     *
     * ⇒ 必须有 `lastDropChoice` 缓存，且 `anchorBoundsInWindow` 从它读。
     */
    @Test
    fun `the closing panel keeps its anchor`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ 找不到 `lastDropChoice` 缓存 —— `Overlay.Closing` 只有 `id`，" +
                "退场期间拿不到 `releasePx` ⇒ 面板会从屏幕原点开始收（观感「闪一下」）。",
            Regex("""lastDropChoice""").containsMatchIn(src),
        )
    }

    // ═══════════════════════ N-1b（零接线第 4 例）

    /**
     * **`remoteEndpointOf` 不得是 `{ null }`**（0.1.27 t28 N-1b）。
     *
     * ## 它守的缺陷
     *
     * `FileContextMenuHost` 里曾写着：
     * ```kotlin
     * remoteEndpointOf = { null },   // 0.1.26 的过渡占位
     * ```
     * 而 `RemoteTransferEndpoint` 建好之后**一直没回来接** ⇒
     * `FileOperationsLauncher.endpointFor(RemotePath)` 恒返回 null
     * ⇒ **任何涉及远端的跨栏复制/移动必 `Refused`**。
     *
     * ⇒ 这是本轮"零接线"的**第 4 例**（前三次：`showHiddenItemVisible` / `TextSniffer` / `dropFileAreas`）。
     */
    @Test
    fun `the remote transfer endpoint factory is actually wired`() {
        val src = sanitize(source("com/cufiles/ui/browser/FileContextMenuHost.kt"))
        assertFalse(
            buildString {
                appendLine("⚠️ `FileContextMenuHost` 里仍有 `remoteEndpointOf = { null }`：")
                appendLine("  ⇒ 远端位置拿不到端点 ⇒ **任何远端跨栏复制/移动必 Refused**。")
                appendLine()
                appendLine("  修法：用 `RemoteTransferEndpoint.of(config)`，")
                appendLine("  其中 config 由 `RemotePath.configId` 在 `RemoteStoreStore.stores` 里查。")
            },
            Regex("""remoteEndpointOf\s*=\s*\{\s*null\s*\}""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `FileContextMenuHost` 里找不到 `RemoteTransferEndpoint.of(` —— 端点工厂没接上。",
            Regex("""RemoteTransferEndpoint\.of\s*\(""").containsMatchIn(src),
        )
    }

    // ═══════════════════ t31：N-9 / N-6b / N-11（审计 t29 的残留）

    @Test
    fun `unknown route presents tools without launching an external app on tap`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(src.contains("onOpenUnknown = { entry -> showTargets(entry) }"))
        assertTrue(src.contains("present(FileRequest(listOf(entry), slot, sharing = false))"))
        assertTrue(src.contains("FileActionSheet(request)"))
        assertFalse(src.contains("createChooser("))
    }

    @Test
    fun `the editor route receives the sniffed head`() {
        val src = sanitize(source("com/cufiles/ui/AppNavHost.kt"))
        assertFalse(
            buildString {
                appendLine("⚠️ `AppNavHost` 里仍有 `EditorDraft(…, knownHead = null)`：")
                appendLine("  ⇒ 探测头被丢掉 ⇒ 编辑器重读一遍（远端多一次往返 + 两处字节可能不同源）。")
                appendLine()
                appendLine("  修法：`onRequestOpenEditor` 签名带 `knownHead`，这里用实参。")
            },
            Regex("""EditorDraft\([^)]*knownHead\s*=\s*null""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `AppNavHost` 里找不到 `knownHead = knownHead` —— 没把探测头传下去。",
            Regex("""knownHead\s*=\s*knownHead""").containsMatchIn(src),
        )
    }

    /**
     * **N-11：默认值必须"说实话"** —— 不得再写「将在后续版本提供」。
     *
     * ## 判据
     *
     * `DefaultCallbackGuardTest` 的立场是"默认值可以存在，但**必须让用户看见**"。
     * 而「将在后续版本提供」在功能已落地之后就是**不实**。
     * ⇒ 改成「未接入（宿主未传 …）」—— 那是**此刻的真话**。
     */
    @Test
    fun `default callbacks do not promise future versions`() {
        val state = sanitize(source("com/cufiles/ui/browser/BrowserState.kt"))
        val screen = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        // 只查**面向用户的字符串**（sanitize 已剥注释，所以这里都是字面量）
        assertFalse(
            "⚠️ `BrowserState.kt` 的用户可见字符串里仍有「后续版本」—— " +
                "功能已落地后那就是不实。改成「未接入（宿主未传 …）」。",
            state.contains("后续版本"),
        )
        assertFalse(
            "⚠️ `BrowserScreen.kt` 的用户可见字符串里仍有「后续版本」。",
            screen.contains("后续版本"),
        )
    }

    // ═══════════════ t32：远端读头能力（验收阻断 N2）

    /**
     * **`readHead` 必须能读远端**（0.1.27 t32）。
     *
     * ## 它守的缺陷（验收阻断 N2）
     *
     * `BrowserState` 注入的 `readHead` 只调了 `TextOpenPolicy.readHead`，
     * 而它里面是 `is FileLocation.RemotePath -> null`（硬编码）⇒
     * `FileOpenRouter` 拿 null ⇒ 走 `Refused("…（没有权限或文件已不存在）")`
     * ⇒ **远端 SFTP 文本文件点不开，且提示原因是假的**（服务端文件明明在）。
     *
     * **⚠️ 这是"新链路覆盖旧链路时丢了能力"**：0.1.26 的 `readRemoteHead`
     * 在清死代码时被删，而新链路没把远端分支补回来。
     */
    @Test
    fun `the sniffing readHead can read remote locations`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserState.kt"))

        // 取 readHead 的 lambda 体（从 `readHead = {` 到配平的 `}`）
        val i = src.indexOf("readHead = {")
        assertTrue("找不到 `readHead = {`", i >= 0)
        var depth = 0; var end = i; var seen = false
        for (j in i until src.length) {
            when (src[j]) {
                '{' -> { depth++; seen = true }
                '}' -> { depth--; if (seen && depth == 0) { end = j; break } }
            }
        }
        val body = src.substring(i, end + 1)

        assertTrue(
            buildString {
                appendLine("⚠️ `readHead` 里没有处理 `RemotePath` 的分支：")
                appendLine("  ⇒ 远端文件嗅探读不到头 ⇒ `FileOpenRouter` 走 `Refused`")
                appendLine("  ⇒ **远端文本文件点不开，且提示原因是假的**（验收阻断 N2）。")
            },
            body.contains("RemotePath"),
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `readHead` 的远端分支没有走 `RemoteFileRepository.openRead`：")
                appendLine("  ⇒ 必须走仓储（带 gate 串行化 + 超时、六协议通用），")
                appendLine("  **不要直接碰 `client`** —— 那是 t17 审计查出的同类缺陷。")
            },
            body.contains("openRead("),
        )
    }

    /**
     * **`route()` 的结果必须有日志**（0.1.27 t32）。
     *
     * ## 为什么这条必要
     *
     * 验收人这次报「**零日志**」—— 根因就是这条路径**没有任何日志点**：
     * 用户点了远端文件、没打开、提示还是假的，而 logcat 里一条都没有
     * ⇒ 只能靠读源码推（本轮花了四环追根因）。
     */
    @Test
    fun `the open route result is logged`() {
        // ⚠️ **不能用 `sanitize`**：它会把字符串字面量的内容替换成空格
        // （`"OpenRoute"` 会变成 `"         "`）⇒ 断言"含 OpenRoute"**永远红**。
        // ⇒ 这个判据要看的是**字符串内容本身**，所以用原始源码。
        val src = source("com/cufiles/ui/browser/BrowserState.kt")
        assertTrue(
            "⚠️ `openEntry` 里没有 `OpenRoute` 日志点 —— 失败时 logcat 零输出，" +
                "只能靠读源码推根因（本轮就是这样花了四环）。",
            // ⚠️ 调用是**跨行**的（`PrivilegeLog.debug(` 换行后才是 `"OpenRoute"`）⇒ 用 DOT_MATCHES_ALL
            Regex("""PrivilegeLog\.(debug|warn)\(\s*"OpenRoute"""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `route()` 没有 try/catch —— 它契约上不抛，但**契约不等于实现**；" +
                "真抛了会让整个点击静默消失。",
            Regex("""try\s*\{[^}]*openRouter\.route\(""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(src),
        )
    }

    // ═══════════════ t39 N9：readInto 必须三分派（不只远端）

    /**
     * **`readInto` 必须覆盖 `LocalPath` / `SafUri` / `RemotePath` 三种位置**。
     *
     * ## 它守的缺陷
     *
     * 改前只有远端一支：
     * ```kotlin
     * val configId = (ref.location as? RemotePath)?.configId   // ← 本地 ⇒ null
     * val config = configId?.let { … } ?: error("无法确定该远端位置属于哪条配置")
     * ```
     * ⇒ 本地 `LocalPath` / `SafUri` **必然抛** ⇒ 被 `stage()` 吞成 `StagingResult.Failed`
     * ⇒ **暂存目录为空、用户只看到"打不开"**（验收实测：点本地 PNG，`cache/open_staging/` 为空）。
     *
     * **⚠️ 这是"只写了一半"**：`readInto` 是给**所有**位置用的，实现里却按"只有远端"写。
     * ⇒ 与 t32 的 `readHead` 同族（新入口只覆盖一种位置）。
     */
    @Test
    fun `staging covers local archive remote and saf streams`() {
        val src = sanitize(source("com/cufiles/ui/open/ExternalOpenHost.kt"))
        val body = src.substringAfter("suspend fun copyForDelivery(").substringBefore("private fun remoteEndpoint(")
        for (branch in listOf("LocalPath", "RemotePath", "SafUri", "ArchiveTransferEndpoint")) {
            assertTrue(branch, body.contains(branch))
        }
    }

    /**
     * **`SafUri` 必须用 `treeUri` + `docId` 造文档 URI**（不是 `uri`）。
     *
     * `FileLocation.SafUri(val treeUri: String, val docId: String)` —— `fileops` 在这上面踩过。
     */
    @Test
    fun `the saf branch builds the document uri from treeUri and docId`() {
        val src = sanitize(source("com/cufiles/ui/open/ExternalOpenHost.kt"))
        assertTrue(
            "⚠️ SAF 分支没有 `buildDocumentUriUsingTree(` —— SAF 的 `treeUri` 不能直接" +
                "当文档 URI 用，必须经它转换。",
            Regex("""buildDocumentUriUsingTree\s*\(""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ SAF 分支应该用 `treeUri` 与 `docId` —— 字段名不是 `uri`。",
            Regex("""treeUri""").containsMatchIn(src) && Regex("""docId""").containsMatchIn(src),
        )
    }
}
