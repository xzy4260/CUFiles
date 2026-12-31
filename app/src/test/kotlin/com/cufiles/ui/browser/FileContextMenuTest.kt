package com.cufiles.ui.browser

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import com.cufiles.data.PaneSideRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按悬窗**动作清单**的判据测试（0.1.24 t5）。
 *
 * ## 这一组为什么值得存在
 *
 * 用户对这份菜单的六条要求全部是**可判定**的，但它们平时只体现为"界面上有/没有
 * 某一项"。而"菜单里少了一项"或"某项该禁用却是可点的"这类缺陷，
 * **靠肉眼看截图发现不了** —— 它需要有人真的去点，而点下去可能是删除。
 *
 * 因此这些判据被抽进 `FileContextMenu`（纯数据）。这里逐条钉死：
 * 文案、顺序、启用条件、禁用原因。
 */
class FileContextMenuTest {

    private fun file(
        name: String = "a.txt",
        directory: Boolean = false,
        symlink: Boolean = false,
        broken: Boolean = false,
        writable: Boolean = true,
    ) = FileEntry(
        id = "/storage/emulated/0/Download/$name",
        name = name,
        path = Paths.PRIMARY_STORAGE + "/Download/" + name,
        isDirectory = directory,
        size = if (directory) -1L else 12L,
        lastModified = 0L,
        hidden = name.startsWith("."),
        permissions = EntryPermissions(readable = true, writable = writable, executable = directory),
        isSymlink = symlink,
        linkBroken = broken,
    )

    private fun allowAll(action: FileAction) = Capability.allow()

    private fun allowed(blocked: Set<FileAction> = emptySet()) =
        FileAction.entries.associateWith { action ->
            if (action in blocked) {
                Capability.deny(CapabilityDenial.PERMISSION_DENIED, "没有权限执行「${action.label}」")
            } else {
                Capability.allow()
            }
        }

    // ═══════════════════════════════════════════════════════════════
    // 1. 文件 vs 文件夹：首项不同
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `file offers open while folder menu no longer offers enter`() {
        val fileMenu = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(),
            targetCaps = Capability.allow(),
        )
        assertEquals(FileContextMenu.Action.OPEN, fileMenu.first().action)
        assertEquals("打开", fileMenu.first().title)

        val folderMenu = FileContextMenu.forEntry(
            entry = file(name = "DCIM", directory = true),
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(),
            targetCaps = Capability.allow(),
        )
        // 0.1.71：长按文件夹菜单取消「进入」项；文件夹菜单直接从复制开始。
        assertTrue("文件夹菜单不得再有「进入」", folderMenu.none { it.title == "进入" })
        assertTrue("ENTER 动作也已删除", FileContextMenu.Action.entries.none { it.id == "enter" })
        assertEquals(FileContextMenu.Action.COPY_TO_OTHER_PANE, folderMenu.first().action)
        assertEquals("复制到右栏", folderMenu.first().title)
    }

    @Test
    fun `both file and folder offer copy move rename copy path and properties`() {
        // 用户原话：「两者提供"复制到另一栏""移动到另一栏"、重命名、删除、复制路径、属性」
        listOf(false, true).forEach { isDir ->
            val menu = FileContextMenu.forEntry(
                entry = file(name = "x", directory = isDir),
                targetPane = PaneSideRef.RIGHT,
                caps = allowed(),
                targetCaps = Capability.allow(),
            )
            val actions = menu.map { it.action }.toSet()
            listOf(
                FileContextMenu.Action.COPY_TO_OTHER_PANE,
                FileContextMenu.Action.MOVE_TO_OTHER_PANE,
                FileContextMenu.Action.RENAME,
                FileContextMenu.Action.COPY_PATH,
                FileContextMenu.Action.PROPERTIES,
            ).forEach { required ->
                assertTrue("isDirectory=$isDir 时缺少 ${required.id}", required in actions)
            }
            // 删除在**危险分组**里（用户要求"删除与常用动作分隔"）。
            val danger = FileContextMenu.dangerousGroup(file(name = "y", directory = isDir), allowed())
            assertTrue(danger.any { it.action == FileContextMenu.Action.DELETE })
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 跨栏文案：必须写清"到哪一栏"（用户硬要求）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `cross pane items name the target pane explicitly`() {
        val toRight = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(),
            targetCaps = Capability.allow(),
        )
        val titles = toRight.associateBy({ it.action }, { it.title })
        assertEquals("复制到右栏", titles[FileContextMenu.Action.COPY_TO_OTHER_PANE])
        assertEquals("移动到右栏", titles[FileContextMenu.Action.MOVE_TO_OTHER_PANE])

        val toLeft = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.LEFT,
            caps = allowed(),
            targetCaps = Capability.allow(),
        )
        val leftTitles = toLeft.associateBy({ it.action }, { it.title })
        assertEquals("复制到左栏", leftTitles[FileContextMenu.Action.COPY_TO_OTHER_PANE])
        assertEquals("移动到左栏", leftTitles[FileContextMenu.Action.MOVE_TO_OTHER_PANE])
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 不能执行 ⇒ 禁用 **并且给原因**（用户硬要求：不能默默拒绝）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `blocked action is disabled and always carries a reason`() {
        val menu = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(blocked = setOf(FileAction.COPY, FileAction.RENAME)),
            targetCaps = Capability.allow(),
        )
        menu.forEach { item ->
            if (!item.enabled) {
                assertTrue(
                    "禁用项「${item.title}」必须说明原因（用户：不能默默拒绝）",
                    item.disabledReason.isNotBlank(),
                )
            }
        }
        assertFalse(menu.first { it.action == FileContextMenu.Action.COPY_TO_OTHER_PANE }.enabled)
        assertFalse(menu.first { it.action == FileContextMenu.Action.RENAME }.enabled)
    }

    @Test
    fun `unknown capability no longer disables the item`() {
        // ⭐ 0.1.41 t1 **反转了这条判据**（用户第 1 条）。
        //
        // 它原来钉的是"默认拒绝"：能力还没算出来（空 map）时**不能**当作可用。
        // 那条原则本身没错 —— 但它把「**还不知道**」与「**已经知道不行**」折成了
        // 同一个 `enabled = false`，于是菜单弹出后的整个回填窗口里 5 项全灰，
        // 用户看到的是「正在判定是否可删除、根本删不了」。
        //
        // 用户原话：「**不要判定，直接删**」⇒ 现在只有**已知道拒绝**才禁用；
        // `null`（未回填）一律可点，真不行由执行层带原因拒绝（不会假沉默）。
        val menu = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = emptyMap(),
            targetCaps = null,
        )
        listOf(
            FileContextMenu.Action.COPY_TO_OTHER_PANE,
            FileContextMenu.Action.MOVE_TO_OTHER_PANE,
            FileContextMenu.Action.RENAME,
        ).forEach { action ->
            val item = menu.first { it.action == action }
            assertTrue(
                "能力**未知**时 ${action.id} 必须可点（已知拒绝才禁用）—— 见 FileContextMenuCapabilityGateTest",
                item.enabled,
            )
        }
    }

    @Test
    fun `target side denial blocks copy and move even when the source allows`() {
        val menu = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(),
            targetCaps = Capability.deny(CapabilityDenial.READ_ONLY, "这条网络存储处于只读模式"),
        )
        listOf(
            FileContextMenu.Action.COPY_TO_OTHER_PANE,
            FileContextMenu.Action.MOVE_TO_OTHER_PANE,
        ).forEach { action ->
            val item = menu.first { it.action == action }
            assertFalse("目标只读时 ${action.id} 必须禁用", item.enabled)
            assertTrue(
                "原因要透传目标侧的真实原因，而不是一句泛泛的「不能」",
                item.disabledReason.contains("只读"),
            )
        }
    }

    @Test
    fun `virtual root reason says root not permission`() {
        // 区分「虚拟根」与「权限不足」是用户明确要求的两回事，文案不能混。
        val menu = FileContextMenu.forEntry(
            entry = file(),
            targetPane = PaneSideRef.RIGHT,
            caps = mapOf(
                FileAction.COPY to Capability.allow(),
                FileAction.MOVE to Capability.deny(CapabilityDenial.VIRTUAL_ROOT),
                FileAction.RENAME to Capability.deny(CapabilityDenial.VIRTUAL_ROOT),
            ),
            targetCaps = Capability.allow(),
        )
        val move = menu.first { it.action == FileContextMenu.Action.MOVE_TO_OTHER_PANE }
        assertFalse(move.enabled)
        assertTrue("虚拟根的原因要说「根目录」，不是「没有权限」", move.disabledReason.contains("根"))
        assertFalse("虚拟根的文案不该出现「权限」", move.disabledReason.contains("权限"))
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 符号链接：失效不能"打开"，但**可以**删除（作用于链接本身）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `broken symlink cannot be opened but can be deleted`() {
        val entry = file(name = "dead", symlink = true, broken = true)
        val menu = FileContextMenu.forEntry(
            entry = entry,
            targetPane = PaneSideRef.RIGHT,
            caps = allowed(),
            targetCaps = Capability.allow(),
        )
        val open = menu.first { it.action == FileContextMenu.Action.OPEN }
        assertFalse("失效链接不能打开", open.enabled)
        assertTrue("原因要说清是链接失效", open.disabledReason.contains("失效"))

        // ⚠️ 但删除必须允许 —— 删的是链接本身（t2 §4.3），不碰目标。
        val danger = FileContextMenu.dangerousGroup(entry, allowed())
        val delete = danger.first { it.action == FileContextMenu.Action.DELETE }
        assertTrue("失效链接必须可以删除", delete.enabled)
        assertTrue("删除项必须标记为危险动作", delete.destructive)
    }

    // ═══════════════════════════════════════════════════════════════
    // 5. 当前目录菜单：空目录里也能用（用户第 ③ 条）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `directory menu always offers new folder and new file`() {
        // 判据是**目录的写入能力**，与目录里有什么**无关** ——
        // 否则空目录永远建不了东西（用户点名的场景）。
        val menu = FileContextMenu.forDirectory(
            mapOf(FileAction.CREATE to Capability.allow()),
        )
        assertEquals(2, menu.size)
        assertEquals(FileContextMenu.Action.NEW_FOLDER, menu[0].action)
        assertEquals("新建文件夹", menu[0].title)
        assertEquals(FileContextMenu.Action.NEW_FILE, menu[1].action)
        assertEquals("新建空文件", menu[1].title)
        assertTrue(menu.all { it.enabled })
    }

    @Test
    fun `read only directory disables create with a reason`() {
        val menu = FileContextMenu.forDirectory(
            mapOf(
                FileAction.CREATE to Capability.deny(CapabilityDenial.READ_ONLY, "这条网络存储处于只读模式"),
            ),
        )
        assertTrue(menu.none { it.enabled })
        assertTrue(menu.all { it.disabledReason.contains("只读") })
    }

    // ═══════════════════════════════════════════════════════════════
    // 6. 删除确认框：必须说清删的是什么、不可恢复、链接不碰目标
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `delete confirmation names the entry and says it is permanent`() {
        val confirmation = FileContextMenu.deleteConfirmation(file(name = "报告.docx"))
        assertTrue("标题要点名删的是哪一条", confirmation.title.contains("报告.docx"))
        assertTrue("必须说明不可恢复", confirmation.body.contains("无法恢复"))
        assertEquals("删除", confirmation.confirmLabel)
    }

    @Test
    fun `delete confirmation for a symlink says the target is untouched`() {
        val confirmation = FileContextMenu.deleteConfirmation(
            file(name = "link", symlink = true),
        )
        assertTrue(
            "删链接时必须告诉用户「只删链接不删目标」，否则他不敢删",
            confirmation.body.contains("链接本身") && confirmation.body.contains("目标"),
        )
    }

    @Test
    fun `delete confirmation for a folder warns about its contents`() {
        val confirmation = FileContextMenu.deleteConfirmation(file(name = "DCIM", directory = true))
        assertTrue(confirmation.body.contains("内容"))
    }
}


/**
 * **"原因必须能到达用户"** 的回归测试（0.1.24 t5，实机缺陷）。
 *
 * ## 缺陷现场
 *
 * `FileContextMenu` 的三个工厂一共算出 **7 处** `disabledReason`
 * （"链接已失效（指向的目标不存在）"、"这条网络存储处于只读模式…"…），
 * 但 `toContextMenuItem()` 转成 `CuContextMenuItem` 时**把它们全丢了** ——
 * 于是那些文案**用户一个字都看不到**。
 *
 * 与 t4 那侧的缺陷（`CuContextMenuRow` 不读 `enabled`）正好拼成一条完整的
 * **"假沉默"**链：
 * ```
 * 能力判定不支持 → 算出原因 → 丢在转换处 → 行不灰也能点
 * → 点了 → launcher 再拒一次 → 原因从未显示 → 用户看到"点了没反应"
 * ```
 *
 * ## 这条测试守什么
 *
 * 用户原话：*「不能执行的动作说明原因，不要给出假成功」*。
 * **算出来 ≠ 用户看到** —— 中间每一次数据搬运都可能丢掉它。
 * 所以断言必须落在**最终的 `CuContextMenuItem`** 上，而不是停在 `Item` 上。
 */
class FileContextMenuReasonDeliveryTest {

    private fun denied() = com.cufiles.core.Capability.deny(
        com.cufiles.core.CapabilityDenial.READ_ONLY,
        "这条网络存储处于只读模式，复制已被阻止",
    )

    private fun entry(name: String = "a.txt", symlink: Boolean = false, broken: Boolean = false) = FileEntry(
        id = "/storage/emulated/0/Download/$name",
        name = name,
        path = "/storage/emulated/0/Download/$name",
        isDirectory = false,
        size = 6L,
        lastModified = 0L,
        hidden = false,
        isSymlink = symlink,
        linkBroken = broken,
    )

    @Test
    fun `disabled reason survives the conversion to a context menu item`() {
        val items = FileContextMenu.forEntry(
            entry = entry(),
            targetPane = com.cufiles.data.PaneSideRef.RIGHT,
            caps = mapOf(
                com.cufiles.core.FileAction.COPY to denied(),
                com.cufiles.core.FileAction.MOVE to denied(),
                com.cufiles.core.FileAction.RENAME to denied(),
            ),
            targetCaps = com.cufiles.core.Capability.allow(),
        )

        val converted = items.map { it.toContextMenuItem { } }
        val disabled = converted.filter { !it.enabled }
        assertTrue("前提：必须有禁用项", disabled.isNotEmpty())
        disabled.forEach { item ->
            assertTrue(
                "⚠️ 禁用项「${item.title}」转换后丢了 disabledReason —— 用户将永远看不到原因（假沉默）",
                item.disabledReason.isNotBlank(),
            )
        }
        // 逐条对齐：源侧的 reason 与转换后的 reason 必须**逐字相同**。
        items.filter { !it.enabled }.zip(disabled).forEach { (source, convertedItem) ->
            assertEquals(source.disabledReason, convertedItem.disabledReason)
        }
    }

    @Test
    fun `broken symlink reason reaches the final item`() {
        val items = FileContextMenu.forEntry(
            entry = entry("dead", symlink = true, broken = true),
            targetPane = com.cufiles.data.PaneSideRef.RIGHT,
            caps = FileAction_allowed(),
            targetCaps = com.cufiles.core.Capability.allow(),
        )
        val open = items.first { it.action == FileContextMenu.Action.OPEN }.toContextMenuItem { }
        assertFalse(open.enabled)
        assertTrue(
            "失效链接的原因必须到达最终项",
            open.disabledReason.contains("失效"),
        )
    }

    @Test
    fun `dangerous group delete reason reaches the final item`() {
        val items = FileContextMenu.dangerousGroup(
            entry = entry(),
            caps = mapOf(com.cufiles.core.FileAction.DELETE to denied()),
        )
        val converted = items.map { it.toContextMenuItem { } }
        val delete = converted.first { it.destructive }
        assertFalse(delete.enabled)
        assertTrue(
            "删除不可用时必须说明原因",
            delete.disabledReason.contains("只读"),
        )
    }

    @Test
    fun `directory new entry reason reaches the final item`() {
        val items = FileContextMenu.forDirectory(
            mapOf(com.cufiles.core.FileAction.CREATE to denied()),
        )
        items.map { it.toContextMenuItem { } }.forEach { item ->
            assertFalse(item.enabled)
            assertTrue("新建不可用时必须说明原因", item.disabledReason.contains("只读"))
        }
    }

    private fun FileAction_allowed(): Map<com.cufiles.core.FileAction, com.cufiles.core.Capability> =
        com.cufiles.core.FileAction.entries.associateWith { com.cufiles.core.Capability.allow() }
}

/**
 * **能力未回填时菜单项必须可点**（0.1.41 t1）—— 用户第 1 条的守门。
 *
 * ## 用户原话（逐字）
 *
 * > 「删除文件**一直显示判定是否可删除**，**根本删不了**，**不要判定，直接删**」
 *
 * ## 这条缺陷的形状（为什么一个 `== true` 就能让功能看起来全坏）
 *
 * `FileContextMenu` 的 5 处能力判定曾经都写成：
 * ```kotlin
 * enabled = cap?.allowed == true            // ← null ⇒ false
 * disabledReason = … ?: if (cap == null) "正在判定是否可…" else ""
 * ```
 * 而 `caps` 由 `FileContextMenuHost.openForEntry` 用 `scope.launch` **异步**回填
 * （`capabilityOf` 是 `suspend`，长按那一刻要串行问 7 个动作 + 目标栏）。
 * ⇒ 菜单弹出后那一段窗口里 `caps` 是 `emptyMap()` ⇒ **每一项都灰**。
 *
 * ## 实测（0.1.41 t1，emulator-5556 / 0.1.40 装机包，隔离目录 `/sdcard/cufiles-t41/`）
 *
 * | 场景 | 观测（uiautomator dump 出的**真实文案**，不是截图猜色） |
 * |---|---|
 * | 冷启 → 长按 → 等 10s → 点「删除」 | 仍是 `正在判定是否可删除` |
 * | 冷启 + 长按 + 等 5s ×5 次 | **5/5** 出现判定文案 |
 * | 冷启 → 长按 → 点「重命名」 | `正在判定是否可重命名`（**同一个病，不止删除**） |
 * | 热态长按 | 1~2s 内回填成功：删除变红 → 点它真弹确认框 → 真删得掉 |
 *
 * 并且**排除**了"异常/死锁"：同一条 `capabilityOf` 在「新建」路径上完全正常
 * （实测建出 `probe041` 目录）⇒ 能力模型没坏，只是那一刻的串行查询慢。
 *
 * ## 判据（**`null` 与"已知道拒绝"必须分开**，这是本缺陷的修复形态）
 *
 * | 输入 | `enabled` | `disabledReason` |
 * |---|---|---|
 * | `null`（未回填） | **true** | `""` |
 * | `allowed = true` | true | `""` |
 * | `allowed = false` | false | 非空（`userReason()`） |
 *
 * ⚠️ 第三行**不是**"先禁用"：判据④要的"不可删场景 ⇒ 明确提示"与
 * "知道答案时禁用 + 写清原因"是同一件事，后者让用户不必先点一次无效操作。
 * 真正要消灭的是**第一行**那个"不知道却装作不许"的形态。
 */
class FileContextMenuCapabilityGateTest {

    private fun entry(name: String = "a.txt", directory: Boolean = false) = FileEntry(
        id = "/storage/emulated/0/Download/$name",
        name = name,
        path = com.cufiles.core.Paths.PRIMARY_STORAGE + "/Download/" + name,
        isDirectory = directory,
        size = if (directory) -1L else 12L,
        lastModified = 0L,
        hidden = false,
    )

    private fun readOnlyDenial() = Capability.deny(
        CapabilityDenial.READ_ONLY,
        "这条网络存储处于只读模式，删除已被阻止",
    )

    // ═══════════════════════════════════════════════════════════════
    // ① 纯函数：三种输入 × 三种输出（口径的唯一来源）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `gate lets an unfilled capability through`() {
        val (enabled, reason) = FileContextMenu.capabilityGate(null)
        assertTrue(
            "⚠️ `null` = **还没算出来**，不是「不行」。这里若返回 false，" +
                "用户看到的就是「正在判定是否可删除、根本删不了」—— 本测试就是那条缺陷的守门。",
            enabled,
        )
        assertEquals("可点时不得带原因（否则行内会多出一行莫名其妙的字）", "", reason)
    }

    @Test
    fun `gate lets an allowed capability through`() {
        val (enabled, reason) = FileContextMenu.capabilityGate(Capability.allow())
        assertTrue(enabled)
        assertEquals("", reason)
    }

    @Test
    fun `gate blocks a denied capability and carries the reason`() {
        val denial = readOnlyDenial()
        val (enabled, reason) = FileContextMenu.capabilityGate(denial)
        assertFalse("**已经知道**不行 ⇒ 必须禁用（这不是「先禁用」，是更早告知）", enabled)
        assertTrue(
            "禁用必须带原因（用户硬要求：不能执行的动作说明原因）",
            reason.contains("只读"),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 删除（用户骂的那一项）：文件与文件夹**同一处**
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `delete is clickable before capabilities arrive, for files and folders`() {
        // 用户说「文件/夹」都删不了 —— 而这两者走的是**同一条** dangerousGroup。
        listOf(false to "文件", true to "文件夹").forEach { (isDir, label) ->
            val danger = FileContextMenu.dangerousGroup(
                entry = entry(if (isDir) "d" else "a.txt", directory = isDir),
                caps = emptyMap(), // ← 就是菜单刚弹出、caps 还没回填的那一刻
            )
            val delete = danger.first { it.action == FileContextMenu.Action.DELETE }
            assertTrue(
                "长按$label ⇒ 菜单刚弹出 ⇒ 「删除」**必须立刻可点**（用户要「直接删」）",
                delete.enabled,
            )
            assertFalse(
                "不得再出现「正在判定…」这类「你等着」的文案：`${delete.disabledReason}`",
                delete.disabledReason.contains("判定"),
            )
            assertTrue("删除仍必须标记为危险动作", delete.destructive)
        }
    }

    @Test
    fun `delete still explains a known denial`() {
        val danger = FileContextMenu.dangerousGroup(
            entry = entry(),
            caps = mapOf(FileAction.DELETE to readOnlyDenial()),
        )
        val delete = danger.first { it.action == FileContextMenu.Action.DELETE }
        assertFalse("已知道拒绝 ⇒ 禁用", delete.enabled)
        assertTrue("且必须说明原因", delete.disabledReason.contains("只读"))
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ 另外 4 处（复制 / 移动 / 重命名 / 新建）**同一口径**
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `copy move and rename are clickable before capabilities arrive`() {
        val items = FileContextMenu.forEntry(
            entry = entry(),
            targetPane = PaneSideRef.RIGHT,
            caps = emptyMap(),
            targetCaps = null,
        )
        listOf(
            FileContextMenu.Action.COPY_TO_OTHER_PANE to "复制到右栏",
            FileContextMenu.Action.MOVE_TO_OTHER_PANE to "移动到右栏",
            FileContextMenu.Action.RENAME to "重命名",
        ).forEach { (action, label) ->
            val item = items.first { it.action == action }
            assertTrue(
                "caps 未回填时「$label」必须可点（与删除同一口径，不能只改用户骂的那一处）",
                item.enabled,
            )
            assertFalse(
                "「$label」不得再出现「正在判定…」文案：`${item.disabledReason}`",
                item.disabledReason.contains("判定"),
            )
        }
    }

    @Test
    fun `new folder and new file are clickable before capabilities arrive`() {
        val items = FileContextMenu.forDirectory(dirCaps = emptyMap())
        items.forEach { item ->
            assertTrue(
                "dirCaps 未回填时「${item.title}」必须可点（空目录里点新建不能像「没反应」）",
                item.enabled,
            )
            assertFalse("不得再出现「正在判定…」文案", item.disabledReason.contains("判定"))
        }
    }

    @Test
    fun `a known target denial still disables the cross pane items`() {
        // 目标栏只读 ⇒ 复制/移动**已经知道**不行 ⇒ 禁用 + 原因（不是"点了才失败"）。
        val items = FileContextMenu.forEntry(
            entry = entry(),
            targetPane = PaneSideRef.RIGHT,
            caps = FileAction.entries.associateWith { Capability.allow() },
            targetCaps = readOnlyDenial(),
        )
        listOf(
            FileContextMenu.Action.COPY_TO_OTHER_PANE,
            FileContextMenu.Action.MOVE_TO_OTHER_PANE,
        ).forEach { action ->
            val item = items.first { it.action == action }
            assertFalse("目标栏只读 ⇒ ${item.title} 必须禁用", item.enabled)
            assertTrue("且原因要说清是只读", item.disabledReason.contains("只读"))
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ 源码级：口径必须**只有一处**，且"正在判定是否可…"必须绝迹
    // ═══════════════════════════════════════════════════════════════

    /**
     * 5 处能力判定必须**都调 [FileContextMenu.capabilityGate]**。
     *
     * ## 为什么用源码断言而不是只留纯函数测试
     *
     * 纯函数测试只能证明"gate 本身对"，**不能**证明"5 个调用点都用了它"。
     * 而这正是本缺陷的原始形态：每处各写一遍 `cap?.allowed == true`，
     * 于是改一处、留四处。队长原话：「5 处同一个病只改 1 处，会被他下次骂回来」。
     *
     * ⇒ 这里数的是**调用点数量**（删除 1 + 复制/移动/重命名 3 + 新建 1 = 5）。
     * 有人新增一处能力判定却忘了用 gate ⇒ 计数不对 ⇒ 红。
     */
    @Test
    fun `all five capability decisions go through the single gate`() {
        val source = readMainSource("ui/browser/FileContextMenu.kt")
        // 剥掉注释与 KDoc 再数：`[capabilityGate]` 这种**文档引用**不是调用点，
        // 若把它们也数进来，这条断言就会随"注释写得多不多"漂移（形状断言的老陷阱）。
        val code = source
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//[^\n]*"""), "")
        val calls = Regex("""capabilityGate\s*\(""").findAll(code).count()
        // 6 个调用点（copy / move / targetCaps / rename / delete / create）
        // + 1 处声明（`fun capabilityGate(cap: Capability?)`）
        assertEquals(
            "FileContextMenu 的能力判定必须**全部**走 capabilityGate（6 处调用 + 1 处声明）。\n" +
                "实测 $calls 处。少一处 ⇒ 那一项在 caps 回填前又变灰 ⇒ 用户再次报「根本删不了」。",
            7,
            calls,
        )
        // 反例：`?.allowed == true` 这种"null 当 false"的写法**不得**回来。
        assertFalse(
            "不得再出现 `?.allowed == true` 这种把「还没算出来」当成「不行」的写法" +
                "（正是它让 5 项在 caps 回填前全部变灰）。",
            code.contains("?.allowed == true"),
        )
    }

    @Test
    fun `the waiting for capability wording is gone from the whole main source tree`() {
        // 用户已明确否掉这类文案（它意味着"你等着"）。
        // ⚠️ 只扫**字符串字面量与代码**，不扫注释：KDoc 里记述"这条缺陷曾经长这样"
        // 是**必要的教训**（删掉它，下一个人就会再写回来）。而注释里的字**不会显示给用户**。
        val offenders = walkMainKotlin().filter { (_, text) ->
            val code = text
                .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("""//[^\n]*"""), "")
            code.contains("正在判定是否可")
        }.map { it.first }
        assertTrue(
            "「正在判定是否可…」必须绝迹（用户原话：「不要判定，直接删」）。仍在：$offenders",
            offenders.isEmpty(),
        )
    }

    private fun repoRoot(): java.io.File {
        // 单测的 cwd 是 app/（Gradle 默认）⇒ 上跳一层才是工程根。
        var dir = java.io.File(".").absoluteFile
        while (!java.io.File(dir, "app/src/main/kotlin").isDirectory) {
            dir = dir.parentFile ?: error("找不到工程根（app/src/main/kotlin 不存在）")
        }
        return dir
    }

    private fun readMainSource(relative: String): String =
        java.io.File(repoRoot(), "app/src/main/kotlin/com/cufiles/$relative").readText()

    private fun walkMainKotlin(): List<Pair<String, String>> {
        val root = java.io.File(repoRoot(), "app/src/main/kotlin")
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).path to it.readText() }
            .toList()
    }
}

