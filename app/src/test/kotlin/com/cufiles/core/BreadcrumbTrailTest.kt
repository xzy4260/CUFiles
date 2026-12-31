package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面包屑「显示路径 ⇄ 实际位置」分离模型测试（用户第 ⑤ 条需求）。
 *
 * 覆盖用户给的三条规则原话：
 * 1. 点面包屑只把高亮挪到前面，**不截断**后面的部分；
 * 2. 任何返回类操作（返回 / 点 `..` / 底栏上级）**截断**面包屑；
 * 3. 逐例：`/0/1/2/3/` 点「1」→ 仍显示 `/0/1/2/3/`、高亮「1」；
 *    此时返回上一级 → `/0/`；`/0/1/2/` 点返回 → `/0/1/`。
 */
class BreadcrumbTrailTest {

    private fun loc(path: String): FileLocation = FileLocation.LocalPath.of(path)

    private val root = "/storage/emulated/0"
    private val one = loc("$root/1")
    private val two = loc("$root/1/2")
    private val three = loc("$root/1/2/3")

    /** 把显示层级折叠成 `名称` 列表，断言起来比下标直观。 */
    private fun names(view: BreadcrumbView): List<String> = view.segments.map { it.name }

    // ------------------------------------------------ 规则 1：点面包屑不截断

    @Test
    fun `tapping a breadcrumb keeps the full path and only moves the highlight`() {
        // 用户原话：`/storage/emulated/0/1/2/3/` 点「1」→ 高亮跳到 1，面包屑仍是完整路径。
        val view = BreadcrumbTrail.build(location = one, pinned = three)

        // 显示层级仍是完整路径（内部存储 / 1 / 2 / 3），**没有**被截断成「内部存储 / 1」
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1", "2", "3"), names(view))
        // 高亮落在「1」（下标 1：0 是「内部存储」）
        assertEquals("1", view.segments[view.highlightIndex].name)
        assertEquals(1, view.highlightIndex)
    }

    @Test
    fun `without a pin the highlight sits on the last segment`() {
        val view = BreadcrumbTrail.build(location = three, pinned = null)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1", "2", "3"), names(view))
        assertEquals(3, view.highlightIndex)
    }

    @Test
    fun `tapping an intermediate level of a deeper pin highlights that level`() {
        // 点「2」而不是「1」：位置变 /1/2/，面包屑仍是 /0/1/2/3/，高亮到「2」。
        val view = BreadcrumbTrail.build(location = two, pinned = three)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1", "2", "3"), names(view))
        assertEquals("2", view.segments[view.highlightIndex].name)
    }

    // ------------------------------------------------ 规则 2：返回类操作截断

    @Test
    fun `going up after a breadcrumb tap truncates the breadcrumb`() {
        // 用户原话：点「1」之后按「返回上一级」→ 面包屑变 `/storage/emulated/0/`。
        // 返回类操作会取消钉住（BrowserState 负责），这里验证取消后的显示结果。
        val view = BreadcrumbTrail.build(location = loc(root), pinned = null)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME), names(view))
        assertEquals(0, view.highlightIndex)
    }

    @Test
    fun `stale pin is ignored once the location leaves its ancestor chain`() {
        // 兜底：即使调用方漏了取消钉住，只要实际位置已不在那条链上，也必须截断。
        val view = BreadcrumbTrail.build(location = loc("$root/Download"), pinned = three)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "Download"), names(view))
        assertEquals(1, view.highlightIndex)
    }

    @Test
    fun `stale pin on a different volume is ignored`() {
        val other = FileLocation.LocalPath.of("/data/local/tmp")
        val view = BreadcrumbTrail.build(location = other, pinned = three)
        // 1.4.0：卷外路径首段带前导斜杠（「真实路径」口径，见 PathBreadcrumb.split）。
        assertEquals(listOf("/data", "local", "tmp"), names(view))
        assertEquals(2, view.highlightIndex)
    }

    @Test
    fun `pin is only honoured while it is a descendant of the location`() {
        // 反向不成立：位置比钉住的路径**更深**时，钉住的短路径不该被采用
        // （它会显示一条比实际位置浅的面包屑，等于骗人）。
        val view = BreadcrumbTrail.build(location = three, pinned = one)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1", "2", "3"), names(view))
        assertEquals(3, view.highlightIndex)
    }

    // ------------------------------------------------ 前缀判定的边界

    @Test
    fun `path prefix compares whole segments not raw characters`() {
        // `/storage/emulated/0/DCIM` 是 `/storage/emulated/0/DCIMX` 的**字符串**前缀，
        // 但不是路径前缀 —— 用 startsWith 会误判成"同一棵子树"。
        assertFalse(BreadcrumbTrail.isPathPrefix("$root/DCIM", "$root/DCIMX"))
        assertTrue(BreadcrumbTrail.isPathPrefix("$root/DCIM", "$root/DCIM/Camera"))
        assertTrue(BreadcrumbTrail.isPathPrefix("$root/DCIM", "$root/DCIM"))
        // 尾斜杠不影响判定
        assertTrue(BreadcrumbTrail.isPathPrefix("$root/DCIM/", "$root/DCIM/Camera"))
        // 根 `/` 是一切的前缀
        assertTrue(BreadcrumbTrail.isPathPrefix("/", "$root/DCIM"))
    }

    @Test
    fun `ancestor check respects channels and shapes`() {
        assertTrue(BreadcrumbTrail.isAncestorOrSelf(one, three))
        assertTrue(BreadcrumbTrail.isAncestorOrSelf(three, three))
        assertFalse(BreadcrumbTrail.isAncestorOrSelf(three, one))

        // 同路径不同通道 → 不是同一棵子树（Shizuku 与 Root 读到的可能是不同内容）
        val remoteShizuku = FileLocation.RemotePath(GrantMethod.SHIZUKU, "$root/1")
        val remoteRoot = FileLocation.RemotePath(GrantMethod.ROOT, "$root/1/2")
        assertFalse(BreadcrumbTrail.isAncestorOrSelf(remoteShizuku, remoteRoot))
        assertTrue(
            BreadcrumbTrail.isAncestorOrSelf(
                remoteShizuku,
                FileLocation.RemotePath(GrantMethod.SHIZUKU, "$root/1/2"),
            ),
        )

        // 本地 vs 远程：形状不同，永不相含
        assertFalse(BreadcrumbTrail.isAncestorOrSelf(one, remoteRoot))

        // SAF 只有 documentId 相等才算（没有层级概念）
        val saf = FileLocation.SafUri("content://tree/x", "primary:DCIM")
        assertTrue(BreadcrumbTrail.isAncestorOrSelf(saf, saf))
        assertFalse(
            BreadcrumbTrail.isAncestorOrSelf(saf, FileLocation.SafUri("content://tree/x", "primary:DCIM/Camera")),
        )
    }

    // ------------------------------------------------ 用户给的完整时间线

    @Test
    fun `user timeline tap one then go up then go up again`() {
        // 1) 在 /0/1/2/3/ 点面包屑「1」
        val afterTap = BreadcrumbTrail.build(location = one, pinned = three)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1", "2", "3"), names(afterTap))
        assertEquals(1, afterTap.highlightIndex)

        // 2) 按「返回上一级」：位置到 /0/，钉住被取消 → 面包屑截断成 /0/
        val afterUp = BreadcrumbTrail.build(location = loc(root), pinned = null)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME), names(afterUp))

        // 3) 从 /0/1/2/ 点「返回上一级」→ 面包屑 /0/1/
        val fromTwo = BreadcrumbTrail.build(location = one, pinned = null)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "1"), names(fromTwo))
        assertEquals(1, fromTwo.highlightIndex)
    }

    @Test
    fun `empty location list never produces a negative highlight`() {
        // 防御：任何情况下高亮下标都必须落在 [0, size-1]，否则 UI 取段会越界。
        val view = BreadcrumbTrail.build(location = loc("/"), pinned = three)
        assertFalse(view.isEmpty)
        assertEquals(0, view.highlightIndex)
    }
}
