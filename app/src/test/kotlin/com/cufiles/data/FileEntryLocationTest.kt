package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `FileEntry.toLocation()` 的回归测试（0.1.24 t5）。
 *
 * ## 这条测试是怎么来的（实机发现的真缺陷）
 *
 * `remote-engineer` 在模拟器 + 本机 FTP 上跑 t1 的链路时，logcat 是：
 *
 * ```
 * 02:45:42.978 [BrowserLoad] load(LEFT) 完成：2 项
 * 02:46:30.638 [BrowserLoad] load(LEFT) 发起 list：LocalPath(path=/subdir)
 * ```
 *
 * 第一行说明**远端根目录列出来了**；第二行说明点了那个**远程**文件夹之后，
 * 浏览器去列的却是**本地** `/subdir` —— "进子目录"这一跳从远端掉回本机。
 *
 * 根因是 `toLocation()` 恒返回 `LocalPath(path)`，而远程条目的 `path` 是
 * **服务端路径**（`/subdir`），不是本机路径。
 *
 * ## 为什么这个缺陷必须由"类型"守，不能靠"约定"
 *
 * 在修复前，`toLocation()` 对远程条目**不会报错、不会抛**，它只是安静地返回了
 * 一个"看起来完全合法"的 `LocalPath`。所以：
 * - 编译期无信号；
 * - 单测若不专门写这条，也无信号；
 * - 只有**真的在模拟器上点一下远程文件夹**才会暴露。
 *
 * 因此修法是加一个**字段** `remote: Boolean`（默认 `false`，不破坏既有构造点），
 * 而不是让调用方去猜 `id.startsWith("remote://")` —— 后者任何一次 id 格式调整
 * 都会静默失效，且没有类型约束可守。
 */
class FileEntryLocationTest {

    private fun entry(path: String, remote: Boolean = false, directory: Boolean = false) = FileEntry(
        id = if (remote) "remote://cfg$path" else path,
        name = Paths.name(path),
        path = path,
        isDirectory = directory,
        size = if (directory) -1L else 1L,
        lastModified = 0L,
        hidden = false,
        remote = remote,
    )

    @Test
    fun `local entry maps to LocalPath`() {
        val location = entry("${Paths.PRIMARY_STORAGE}/Download/a.txt").toLocation()
        assertTrue(location is FileLocation.LocalPath)
        assertEquals(
            "${Paths.PRIMARY_STORAGE}/Download/a.txt",
            (location as FileLocation.LocalPath).path,
        )
    }

    @Test
    fun `remote entry maps to RemotePath not LocalPath`() {
        // ⭐ 这就是那个实机缺陷的回归钉：`/subdir` 是**服务端**路径。
        val location = entry("/subdir", remote = true, directory = true).toLocation()
        assertTrue(
            "远程条目必须转成 RemotePath —— 否则点远程文件夹会跳回本地文件系统",
            location is FileLocation.RemotePath,
        )
        assertEquals("/subdir", (location as FileLocation.RemotePath).path)
        assertEquals(GrantMethod.NATIVE, location.channel)
    }

    @Test
    fun `remote entry never accidentally resolves to a local path`() {
        // 反证：即使远程路径**恰好**与本机某个路径同名，也不能落到 LocalPath。
        // （这是最容易让人误判"它其实能用"的形状。）
        val sameLooking = entry(Paths.PRIMARY_STORAGE, remote = true, directory = true).toLocation()
        assertTrue(sameLooking is FileLocation.RemotePath)
        assertFalse(sameLooking is FileLocation.LocalPath)
    }

    @Test
    fun `default value keeps every existing construction site local`() {
        // `remote` 的缺省必须是 `false`：既有构造点（含全部测试 fake）零改动，
        // 且它们的语义（本地）保持不变。
        val legacyStyle = FileEntry(
            id = "/a/b.txt",
            name = "b.txt",
            path = "/a/b.txt",
            isDirectory = false,
            size = 1L,
            lastModified = 0L,
            hidden = false,
        )
        assertFalse("缺省必须是本地，否则既有构造点会静默变成远程", legacyStyle.remote)
        assertTrue(legacyStyle.toLocation() is FileLocation.LocalPath)
    }
}
