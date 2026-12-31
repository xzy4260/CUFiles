package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路径安全判据测试（0.1.24 / T2）。
 *
 * ## 这一组守的是**数据丢失级别**的错误
 *
 * 用户原话：*「防自身/自身子目录（包括 `/sdcard` 别名和符号链接造成的等价路径）」*、
 * *「删除/重命名符号链接应作用于链接本身，不递归伤及目标」*。
 *
 * 每一条漏网判据的后果都是用户数据没了，而不是"操作失败"。因此这里覆盖
 * 三个层次：**词法**（`..` / 重复斜杠）、**别名**（`/sdcard`）、
 * **物理**（符号链接解析后等价）。第三层靠注入 `realPathProvider` 精确构造。
 */
class PathSafetyTest {

    private val primary = Paths.PRIMARY_STORAGE

    // ═══════════════════════════════════════════════════════════════
    // 1. 别名：`/sdcard` 与 `/storage/self/primary`
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `sdcard alias resolves to the same entry as primary storage`() {
        val safety = PathSafety()
        // 用户点名的用例：/sdcard 与 /storage/emulated/0 是同一个目录。
        assertTrue(safety.isSame("/sdcard/Download", "$primary/Download"))
        assertTrue(safety.isSame("/storage/self/primary/Download", "$primary/Download"))
        assertTrue(safety.isSame("/sdcard", primary))
    }

    @Test
    fun `sdcard alias is recognized as an ancestor of a primary storage child`() {
        val safety = PathSafety()
        // 把 /sdcard 移进 /sdcard/Download 必须被挡住（等价于 primary 的自身子目录）。
        assertTrue(safety.isAncestor("/sdcard", "$primary/Download"))
        assertTrue(safety.isAncestor(primary, "/sdcard/DCIM"))
    }

    @Test
    fun `moving a directory into itself through the alias is rejected`() {
        val safety = PathSafety()
        // 源用别名、目标用真路径 —— 这是最容易漏的一种"自身子目录"。
        val check = safety.assess(
            sourcePath = "/sdcard/DCIM",
            sourceIsDirectory = true,
            targetPath = "$primary/DCIM/Camera",
            targetDir = "$primary/DCIM",
        )
        assertTrue("别名写法的自身子目录必须被拒绝", check is SafetyCheck.Reject)
        assertEquals(CapabilityDenial.SELF_OR_DESCENDANT, (check as SafetyCheck.Reject).denial)
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 自身 / 自身子目录（词法层）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `copying an entry onto itself is rejected`() {
        val safety = PathSafety()
        val check = safety.assess(
            sourcePath = "$primary/Download/a.txt",
            sourceIsDirectory = false,
            targetPath = "$primary/Download/./a.txt",
            targetDir = "$primary/Download",
        )
        assertTrue(check is SafetyCheck.Reject)
        assertEquals(CapabilityDenial.SELF_OR_DESCENDANT, (check as SafetyCheck.Reject).denial)
    }

    @Test
    fun `moving a directory into its own subdirectory is rejected`() {
        val safety = PathSafety()
        val check = safety.assess(
            sourcePath = "$primary/DCIM",
            sourceIsDirectory = true,
            targetPath = "$primary/DCIM/2026",
            targetDir = "$primary/DCIM",
        )
        assertTrue(check is SafetyCheck.Reject)
    }

    @Test
    fun `sibling directory is not an ancestor`() {
        val safety = PathSafety()
        // 前缀相同的兄弟目录（/a/DCIM vs /a/DCIM2）**不是**父子关系 ——
        // 纯 startsWith 判据在这里会误判，必须按段判断。
        assertFalse(safety.isAncestor("$primary/DCIM", "$primary/DCIM2"))
        val check = safety.assess(
            sourcePath = "$primary/DCIM",
            sourceIsDirectory = true,
            targetPath = "$primary/DCIM2/x",
            targetDir = "$primary/DCIM2",
        )
        assertTrue("兄弟目录之间的复制必须允许", check is SafetyCheck.Ok)
    }

    @Test
    fun `a file may be copied into a directory of the same name`() {
        val safety = PathSafety()
        val check = safety.assess(
            sourcePath = "$primary/Download/a.txt",
            sourceIsDirectory = false,
            targetPath = "$primary/DCIM/a.txt",
            targetDir = "$primary/DCIM",
        )
        assertTrue(check is SafetyCheck.Ok)
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 符号链接造成的等价路径（注入 realpath）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `symlink equivalence is detected when a realpath provider is supplied`() {
        // `/storage/emulated/0/ms` 实际是指向 `…/Download` 的软链。
        //
        // ⚠️ provider 收到的是**已经过词法规整**的路径（`/sdcard/ms` 会先变成
        // `$primary/ms`），因为别名映射必须发生在查询真实路径**之前** ——
        // 否则同一个条目会因为两种写法得到两次不同的真理解析。
        val links = mapOf(
            "$primary/ms" to "$primary/Download",
        )
        val safety = PathSafety(realPathProvider = { links[it] })
        assertTrue(
            "链接与其目标必须是同一个条目",
            safety.isSame("/sdcard/ms", "$primary/Download"),
        )
    }

    @Test
    fun `symlinked source equal to target directory is rejected`() {
        val links = mapOf("/storage/emulated/0/ms" to "$primary/Download")
        val safety = PathSafety(realPathProvider = { links[it] })
        // 把 /…/ms（其实是 Download）复制进 Download 之内：必须被挡住。
        val check = safety.assess(
            sourcePath = "$primary/ms",
            sourceIsDirectory = true,
            targetPath = "$primary/Download/ms",
            targetDir = "$primary/Download",
        )
        assertTrue("符号链接造成的自身子目录必须被拒绝", check is SafetyCheck.Reject)
    }

    @Test
    fun `without a realpath provider lexical conclusion is kept`() {
        // 缺省**不解析**：没有注入解析器时不能凭空断言"这两个路径不同"。
        val safety = PathSafety()
        assertEquals("$primary/a", safety.resolve("$primary/a"))
        // 相对链接不解析 → 词法不同 → 视为不同条目（保守方向由调用方处理）。
        assertFalse(safety.isSame("$primary/a", "$primary/b"))
    }

    @Test
    fun `throwing realpath provider never escapes`() {
        val safety = PathSafety(realPathProvider = { error("boom") })
        // 解析失败必须退回词法结论，且**不抛** —— 一个抛异常的判据会让整次操作崩。
        assertEquals("$primary/a", safety.resolve("$primary/a"))
        assertTrue(safety.isSame("/sdcard/x", "$primary/x"))
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 远程路径（无别名）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `remote assess uses plain prefix comparison and never maps sdcard`() {
        val safety = PathSafety()
        // 远程的 /sdcard 是服务器真实目录名，不能被当成 primary 的别名。
        assertTrue(
            safety.assessRemote("/sdcard/a", "/sdcard/a/b", "/sdcard/a") is SafetyCheck.Reject,
        )
        assertTrue(
            safety.assessRemote("/data/src", "/data/dst/src", "/data/dst") is SafetyCheck.Ok,
        )
        // 自身上覆盖自身必须拒绝。
        assertTrue(
            safety.assessRemote("/data/a", "/data/a", "/data") is SafetyCheck.Reject,
        )
    }

    @Test
    fun `remote path join and parent handle root correctly`() {
        assertEquals("/", RemotePaths.normalize(""))
        assertEquals("/a/b", RemotePaths.join("/a", "b"))
        assertEquals("/b", RemotePaths.join("/", "b"))
        assertEquals("/a", RemotePaths.parentOf("/a/b"))
        assertEquals("b", RemotePaths.nameOf("/a/b"))
        assertEquals("/a/b", RemotePaths.nameOf("/a/b/").let { RemotePaths.join("/a", it) })
    }

    // ═══════════════════════════════════════════════════════════════
    // 5. 卷判定（决定"能否原地 rename"）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `same volume is decided by mount point`() {
        val mounts = mapOf(
            "/" to "rootfs",
            "/storage/emulated/0" to "fuse",
            "/storage/ABCD-1234" to "vfat",
        )
        assertTrue(Volumes.sameVolume("$primary/Download", "$primary/DCIM", mounts))
        assertFalse(
            "内部存储与 SD 卡是两个文件系统，不能原地 rename",
            Volumes.sameVolume("$primary/Download", "/storage/ABCD-1234/x", mounts),
        )
    }

    @Test
    fun `unknown mount table means cross volume so the caller copies and verifies`() {
        // 判不出来时必须按"跨卷"处理（复制 + 校验 + 删源），这是安全方向。
        assertFalse(Volumes.sameVolume("$primary/a", "$primary/b", null))
        assertEquals(null, Volumes.mountPointOf("$primary/a", null))
        // 空表同理：不知道就是不知道，不能当成同一个卷。
        assertFalse(Volumes.sameVolume("$primary/a", "$primary/b", emptyMap()))
    }

    @Test
    fun `mount point is the longest matching prefix`() {
        val mounts = mapOf("/" to "rootfs", "/storage" to "tmpfs", "/storage/emulated/0" to "fuse")
        assertEquals("/storage/emulated/0", Volumes.mountPointOf("$primary/DCIM", mounts))
        assertEquals("/storage", Volumes.mountPointOf("/storage/ABCD", mounts))
    }
}
