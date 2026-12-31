package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 能力模型的判据测试（0.1.24 / T2）。
 *
 * ## 这一组在守什么
 *
 * 用户原话：*「区分只读位置、虚拟根、权限不足和协议能力；不能执行的动作说明原因，
 * 不要给出假成功」*。
 *
 * 因此这里的每一条断言都在钉一件事：**拒绝是可判定的、且带原因**。
 * 尤其是第一组 —— 它钉的是"默认值必须是拒绝"，那是整套模型的前提：
 * 一旦默认变成允许，后面所有覆盖都只是"碰巧正确"。
 */
class FileCapabilitiesTest {

    // ═══════════════════════════════════════════════════════════════
    // 1. 默认值必须是**拒绝**（用户：「不能给出假成功」）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `denied unknown is the conservative default with a reason`() {
        val capability = Capability.DENIED_UNKNOWN
        assertFalse("默认值必须是拒绝 —— 否则未接入的通道会假成功", capability.allowed)
        assertEquals(CapabilityDenial.NOT_IMPLEMENTED, capability.denial)
        assertTrue("拒绝必须带可展示的原因", capability.userReason().isNotBlank())
    }

    @Test
    fun `allow carries no reason and deny always carries one`() {
        assertTrue(Capability.allow().allowed)
        assertEquals("", Capability.allow().userReason())

        // 每一种拒绝原因都必须有非空文案：界面菜单要直接显示它。
        CapabilityDenial.entries.forEach { denial ->
            val reason = Capability.deny(denial).userReason()
            assertTrue("拒绝原因 ${denial.name} 缺少文案", reason.isNotBlank())
        }
    }

    @Test
    fun `deny prefers the specific detail over the generic reason`() {
        val capability = Capability.deny(CapabilityDenial.PERMISSION_DENIED, "没有权限执行「删除」")
        assertEquals("没有权限执行「删除」", capability.userReason())
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 本地：虚拟根 / 只读 / 权限 / 链接
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `virtual root refuses rename delete and move`() {
        val caps = LocalCapabilities.of(writable = true, isVirtualRoot = true)
        listOf(FileAction.RENAME, FileAction.DELETE, FileAction.MOVE).forEach { action ->
            val capability = caps.getValue(action)
            assertFalse("卷根不允许 ${action.label}", capability.allowed)
            assertEquals(CapabilityDenial.VIRTUAL_ROOT, capability.denial)
        }
        // 复制**源**在根上仍然允许（把卷本身拷走无意义，但拒绝它不是靠能力表）。
        assertTrue(caps.getValue(FileAction.COPY).allowed)
    }

    @Test
    fun `non writable location refuses rename and delete with permission reason`() {
        val caps = LocalCapabilities.of(writable = false)
        assertEquals(CapabilityDenial.PERMISSION_DENIED, caps.getValue(FileAction.RENAME).denial)
        assertEquals(CapabilityDenial.PERMISSION_DENIED, caps.getValue(FileAction.DELETE).denial)
        // 只读位置**仍然可以复制出去**（复制源只需要可读）。
        assertTrue(caps.getValue(FileAction.COPY).allowed)
        assertTrue(caps.getValue(FileAction.READ_STREAM).allowed)
    }

    @Test
    fun `writing into a symlink is refused because it would hit the target`() {
        val caps = LocalCapabilities.of(writable = true, isSymlink = true)
        val capability = caps.getValue(FileAction.WRITE_STREAM)
        assertFalse(capability.allowed)
        assertEquals(CapabilityDenial.SYMLINK_UNSAFE, capability.denial)
        // 但**删除/改名链接本身**是安全的，必须允许。
        assertTrue(caps.getValue(FileAction.DELETE).allowed)
        assertTrue(caps.getValue(FileAction.RENAME).allowed)
    }

    @Test
    fun `create requires the location to be a directory`() {
        val onFile = LocalCapabilities.of(writable = true, isDirectory = false)
        assertEquals(CapabilityDenial.LOCATION_TYPE, onFile.getValue(FileAction.CREATE).denial)
    }

    @Test
    fun `target side capability only answers writability`() {
        // ⚠️ 这一条**曾经断言** `forTargetOf(true, isVirtualRoot = true)` 应被
        // `VIRTUAL_ROOT` 拒绝 —— 那是把**一个有缺陷的判据当成了不变量**钉住
        // （与 1.7.2 那次"把浅色卡片纯白当不变量"同一类错误）。
        //
        // 实机证据（`docs/t5-e2e/29-menu-src.png`）：右栏停在「内部存储」根时
        // 「复制到右栏」永久不可用。卷根是**合法的写入目标** ——
        // `/storage/emulated/0` 就是用户最常复制的目的地。
        //
        // 「虚拟根」的拒绝只对"把根**本身**改名/删除/移动"成立（见
        // `volume root accepts new files even though it refuses rename and delete`）。
        assertTrue(
            "目标侧（往这里放东西）与「是不是根」无关",
            LocalCapabilities.forTargetOf(true, isVirtualRoot = true).allowed,
        )
        assertEquals(CapabilityDenial.PERMISSION_DENIED, LocalCapabilities.forTargetOf(false).denial)
        assertTrue(LocalCapabilities.forTargetOf(true).allowed)
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 六协议能力矩阵（**逐个列全**，不用 else）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `every protocol declares every action - no silent gaps`() {
        // 这条断言的价值：新增第七个协议时，`ProtocolCapabilities.of` 的穷举 `when`
        // 会先编译报错；即使有人绕过，这里也会因为 entries.size 对不上而失败。
        RemoteProtocolRef.entries.forEach { protocol ->
            val caps = ProtocolCapabilities.of(protocol)
            FileAction.entries.forEach { action ->
                assertTrue(
                    "$protocol 缺少 ${action.name} 的能力声明",
                    caps.containsKey(action),
                )
            }
        }
    }

    @Test
    fun `protocol move is allowed everywhere but S3 warns it is not atomic`() {
        RemoteProtocolRef.entries.forEach { protocol ->
            val move = ProtocolCapabilities.of(protocol).getValue(FileAction.MOVE)
            assertTrue("$protocol 的移动应当允许", move.allowed)
            if (protocol == RemoteProtocolRef.S3) {
                // S3 没有原子 rename：允许移动，但必须**如实告知**会留下副本。
                // 注意断言的是 userNote()（允许时也可能有告警），不是 userReason()。
                assertTrue("S3 必须提示移动非原子", move.userNote().contains("非原子"))
            } else {
                assertEquals("$protocol 移动不应带告警文案", "", move.userNote())
            }
        }
    }

    @Test
    fun `only sftp and smb report symlinks`() {
        assertTrue(ProtocolCapabilities.reportsSymlinks(RemoteProtocolRef.SFTP))
        assertTrue(ProtocolCapabilities.reportsSymlinks(RemoteProtocolRef.SMB))
        // 这四个协议**没有符号链接概念** —— 报 true 就是凭名字猜。
        listOf(
            RemoteProtocolRef.FTP,
            RemoteProtocolRef.FTPS,
            RemoteProtocolRef.WEBDAV,
            RemoteProtocolRef.S3,
        ).forEach { protocol ->
            assertFalse("$protocol 不应声称能报符号链接", ProtocolCapabilities.reportsSymlinks(protocol))
        }
    }

    @Test
    fun `protocol capability table maps all six protocols`() {
        // RemoteProtocolRef 必须与 data.remote.RemoteProtocol 一一对应（六个都得在）。
        assertEquals(6, RemoteProtocolRef.entries.size)
        assertEquals(
            setOf("FTP", "FTPS", "SFTP", "SMB", "WEBDAV", "S3"),
            RemoteProtocolRef.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `remote path helper keeps sdcard as a server side name`() {
        // 网络存储里的 `/sdcard` 是**服务器上真实的目录名**，绝不能映射成本地共享存储。
        assertEquals("/sdcard/Download", RemotePaths.normalize("/sdcard/Download"))
        assertNull(RemotePaths.parentOf("/"))
    }
}

/**
 * **卷根可以当写入目标** 的回归测试（0.1.24 t5，实机发现的真缺陷）。
 *
 * ## 现场
 *
 * 模拟器上（`docs/t5-e2e/29-menu-src.png`）：左栏在 `cufiles-t5src`，
 * **右栏停在「内部存储」根（`/storage/emulated/0`）**，点「复制到右栏」**毫无反应**。
 *
 * 表面看是"点了没反应"，实际是能力表在**静默拒绝一个完全正常的操作**。
 *
 * ## 根因
 *
 * `LocalCapabilities.of` 把 `rootDenial`（虚拟根）也套到了「写入」与「新建」上：
 * ```kotlin
 * val writeDenial = when {
 *     rootDenial != null -> rootDenial    // ← 卷根 ⇒ 连"往里复制"都被拒
 *     …
 * }
 * ```
 * 而 `/storage/emulated/0` 正是 [NativeFileRepository.isVirtualRootPath] 判定的虚拟根之一。
 *
 * ## 为什么这条判据本身是错的（不是"太保守"，是**错**）
 *
 * 两种动作作用的对象不同：
 * | 动作 | 作用对象 | 卷根该不该拒 |
 * |---|---|---|
 * | RENAME / DELETE / MOVE | **根本身**（改名/删掉/移走它） | ✅ 该拒 |
 * | CREATE / WRITE_STREAM | **根里的内容**（往里放东西） | ❌ **不该拒** |
 *
 * 「内部存储」是用户最常往里复制东西的目的地。把它禁用等于让
 * **"复制到右栏"在默认布局（右栏停在根）下永久不可用** ——
 * 把一个边界情况（不能删卷根）错误地放大成了主路径不可用。
 */
class VolumeRootWritableTest {

    @Test
    fun `volume root accepts new files even though it refuses rename and delete`() {
        val caps = LocalCapabilities.of(writable = true, isVirtualRoot = true)
        assertTrue(
            "⚠️ 实机缺陷：卷根当写入目标时必须允许 —— 否则右栏停在「内部存储」时「复制到右栏」永久不可用",
            caps.getValue(FileAction.WRITE_STREAM).allowed,
        )
        assertTrue(
            "卷根里新建文件同样必须允许",
            caps.getValue(FileAction.CREATE).allowed,
        )
        // 但**根本身**仍然不能改名/删除/移动 —— 那一条是对的，不能一起改掉。
        assertEquals(CapabilityDenial.VIRTUAL_ROOT, caps.getValue(FileAction.RENAME).denial)
        assertEquals(CapabilityDenial.VIRTUAL_ROOT, caps.getValue(FileAction.DELETE).denial)
        assertEquals(CapabilityDenial.VIRTUAL_ROOT, caps.getValue(FileAction.MOVE).denial)
    }

    @Test
    fun `target side capability only looks at writability not at root-ness`() {
        assertTrue(
            "目标侧（往这里放东西）与「是不是根」无关",
            LocalCapabilities.forTargetOf(writable = true, isVirtualRoot = true).allowed,
        )
        // 只读仍然拒绝 —— 这条不能被上面的修改顺带放开。
        assertEquals(
            CapabilityDenial.PERMISSION_DENIED,
            LocalCapabilities.forTargetOf(writable = false).denial,
        )
    }

    @Test
    fun `read only volume root still refuses writes`() {
        // 对照：卷根**只读**时写入仍必须拒绝（不能为了修上一条而放松只读判据）。
        val caps = LocalCapabilities.of(writable = false, isVirtualRoot = true)
        assertEquals(CapabilityDenial.PERMISSION_DENIED, caps.getValue(FileAction.WRITE_STREAM).denial)
        assertEquals(CapabilityDenial.PERMISSION_DENIED, caps.getValue(FileAction.CREATE).denial)
    }
}
