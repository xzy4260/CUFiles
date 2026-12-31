package com.cufiles.ui.open

import org.junit.Assert.assertFalse

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **外部打开必须真的被接线**（0.1.27 t27）。
 *
 * ## 它防的是本轮**第三例**"组件都对、但零调用"
 *
 * | # | 零调用 | 后果 |
 * |---|---|---|
 * | 1 | `CuDragPreview` | 拖动时没有预览 |
 * | 2 | `openRead` 零注册 | 远端读文件不可用 |
 * | 3 | **`ActivityExternalOpener` / `RemoteStagingCache`** | **用户点"使用其他应用打开"看到「后续版本提供」** |
 *
 * 共同形态：**组件写好、测试全绿、但没人调用它**。
 *
 * **⇒ 本测试读源码，断言"宿主必须传"** —— 因为这是唯一能在**不装包**的情况下
 * 发现"没接线"的判据。
 *
 * ⚠️ 已知局限：它只能证明"那一行代码在"，不能证明"运行时真的走了那条分支"
 * （后者由 `ExternalOpenHostTest` 的行为断言 + 真机验收覆盖）。
 */
class ExternalOpenWiringGuardTest {

    private fun sourcesRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin/com/cufiles"),
            File("app/src/main/kotlin/com/cufiles"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin：工作目录=${File(".").absolutePath}")
    }

    private fun sanitize(src: String): String {
        // ⚠️ 顺序必须是**先剥 `//` 行注释、再剥块注释**（t37 实测）。
        // 反过来时，`// … \`ui/remote/**\` …` 这种写在行注释里的 glob 会被当成块注释起始符，
        // `.*?` 一路吞到下一个真正的结束符（本文件实测吞了 35 774 字符），
        // 把中间的**真实代码**一起抹掉 ⇒ 守门对被测代码"视而不见"，却报"找不到"。
        val noLine = src.replace(Regex("//[^\n]*"), "")
        val bs = "/" + "*"; val be = "*" + "/"
        return noLine.replace(
            Regex(Regex.escape(bs) + ".*?" + Regex.escape(be), RegexOption.DOT_MATCHES_ALL), "",
        )
    }

    private fun read(relative: String): String {
        val f = sourcesRoot().walkTopDown().firstOrNull { it.path.endsWith(relative) }
            ?: error("找不到 $relative")
        return sanitize(f.readText())
    }

    /**
     * `BrowserScreen` 必须**显式**传 `onOpenExternal`。
     *
     * ## 为什么必须显式
     *
     * `BrowserState` 给它留了默认实现（`onMessage("…该入口在后续版本提供")`）。
     * 那个默认值**不会**让编译失败 —— 于是"忘了传"的表现是：
     * **用户点了一个文件，看到一个"以后会有"的提示**，而组件其实早就写好了。
     *
     * **⇒ 这正是用户报的缺陷原文**：「**这不是错误提示，而是所要求的打开功能
     * 根本没有交付。**」
     */
    @Test
    fun `BrowserScreen passes a real onOpenExternal implementation`() {
        val src = read("ui/browser/BrowserScreen.kt")
        assertTrue(
            "⚠️ `BrowserScreen` 必须显式传 `onOpenExternal = ...`。\n" +
                "不传的话 `BrowserState` 会走默认实现 ⇒ 用户看到「该入口在后续版本提供」，\n" +
                "而 `ActivityExternalOpener` / `RemoteStagingCache` 的生产调用点会是 0\n" +
                "（这正是本轮第三例「组件都对但零调用」）。",
            Regex("""onOpenExternal\s*=""").containsMatchIn(src),
        )
    }

    /** 同样必须传 `onOpenUnknown`（否则"类型不明"时用户只有"后续版本"一条路）。 */
    @Test
    fun `BrowserScreen passes a real onOpenUnknown implementation`() {
        val src = read("ui/browser/BrowserScreen.kt")
        assertTrue(
            "⚠️ `BrowserScreen` 必须显式传 `onOpenUnknown = ...` —— " +
                "否则「类型不明」时用户看不到「使用其他应用打开」这个选项",
            Regex("""onOpenUnknown\s*=""").containsMatchIn(src),
        )
    }

    /**
     * **`ExternalOpenHost` 必须有生产调用点**（不能只是"被测试调用"）。
     *
     * 判据：除定义文件外，`ui/` 下必须有别的文件引用它。
     */
    @Test
    fun `ExternalOpenHost is referenced from production code`() {
        val root = sourcesRoot()
        val refs = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") && !it.path.contains("/test/") }
            .filter { it.name != "ExternalOpenHost.kt" }
            .filter { sanitize(it.readText()).contains("ExternalOpenHost") }
            .map { it.name }
            .toList()
        assertTrue(
            "⚠️ `ExternalOpenHost` 只在定义文件里出现 ⇒ **零调用**（本轮第三例的形态）。\n" +
                "宿主应在 `BrowserScreen` 里 `rememberExternalOpenHost(...)` 并把它传给 `onOpenExternal`。",
            refs.isNotEmpty(),
        )
    }

    /** **反例**：证明上面的扫描不是空转（一个不存在的名字必须扫不到）。 */
    @Test
    fun `the scan itself detects absence`() {
        val root = sourcesRoot()
        val refs = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .filter { sanitize(it.readText()).contains("NoSuchSymbolXyz123") }
            .count()
        assertTrue("扫描器必须能返回 0（否则上面几条恒真）", refs == 0)
    }

    @Test
    fun `unknown types open the in-app sheet with a direct text route`() {
        val screen = read("ui/browser/BrowserScreen.kt")
        assertTrue(screen.contains("onOpenUnknown = { entry -> showTargets(entry) }"))
        assertTrue(screen.contains("BuiltIn.TEXT -> openInEditor(entry, knownHead = null)"))
    }

    @Test
    fun `external route waits for explicit target selection`() {
        val screen = read("ui/browser/BrowserScreen.kt")
        assertTrue(screen.contains("onOpenExternal = { entry -> showTargets(entry) }"))
        val targets = read("ui/open/FileTargets.kt")
        assertTrue(targets.contains("component = this@ActivityExternalOpener.component"))
        assertTrue(targets.contains("FLAG_GRANT_READ_URI_PERMISSION"))
        assertFalse(targets.contains("FLAG_GRANT_WRITE_URI_PERMISSION"))
        assertFalse(targets.contains("createChooser("))
    }

    @Test
    fun `sheet passes the chosen app to the staging host`() {
        assertTrue(read("ui/browser/BrowserScreen.kt").contains("FileActionSheet(request)"))
        assertTrue(read("ui/open/FileActionSheet.kt").contains("request.deliver(context, target)"))
        assertTrue(read("ui/open/FileTargets.kt").contains("ExternalOpenHost("))
    }

    @Test
    fun `local and archive staging use readable streams`() {
        val src = read("ui/open/ExternalOpenHost.kt")
        assertTrue(src.contains("FileLocation.LocalPath") && src.contains("ArchiveTransferEndpoint()"))
        assertTrue(src.contains("local.inputStream()"))
    }

    @Test
    fun `saf uses the document within the granted tree`() {
        val src = read("ui/open/ExternalOpenHost.kt")
        assertTrue(src.contains("FileLocation.SafUri") && src.contains("buildDocumentUriUsingTree"))
        assertTrue(src.contains("loc.treeUri") && src.contains("loc.docId"))
    }

    @Test
    fun `system chooser is never launched from the open module`() {
        val sources = File(sourcesRoot(), "ui/open").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        sources.forEach { assertFalse(it.name, sanitize(it.readText()).contains("createChooser(")) }
    }
}
