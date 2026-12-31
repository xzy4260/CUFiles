package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * **`configId` 不得在"经过本地仓库中转"时丢失**（0.1.24 t10）。
 *
 * ## 它守的是什么
 *
 * 两个本地仓库（`NativeFileRepository` / `ShellFileRepository`）的 `parentOf` 有这样一条分支：
 * ```kotlin
 * is FileLocation.RemotePath ->
 *     FileLocation.RemotePath(location.channel, parent, location.configId)
 * ```
 * **它不是笔误，是配套设计**：两者的 `localPathOf` 都**刻意接受**
 * `RemotePath(channel = NATIVE)` 并把它当本地路径处理，因此 `parentOf`
 * 也保持类型不变、只换路径。
 *
 * ## 为什么必须沿用 `configId`
 *
 * `HybridFileRepository` 的降级链会把**任意** location **先**交给本地仓库这一级
 * （`nativeRepo` 是第一级）。于是"远端位置从这里中转一次"是**真实存在的路径**。
 * 若不传 `configId`：
 * ```
 * 远端位置 → 本地仓库中转 → configId 静默丢成 null
 *   ⇒ 产出的父级位置进入导航（DualPaneNavigator.parentOf）
 *   ⇒ 所有按 configId 的判据（RemoteSessionRoot.isAtRoot(configId, path)）全部失效
 * ```
 * 而**失效是静默的**：不抛异常、不返回错误，只是判据恒 false。
 *
 * ## 这条测试为什么用**源码判据**而不是行为判据
 *
 * 行为判据需要一个"真实构造的仓库 + 假的 IO 层"，成本远高于价值；
 * 而这里要守的是一件**结构性事实**：**那一行里必须出现第三参**。
 * ⇒ 源码判据直接、且失败信息能精确指向哪一行。
 *
 * ⚠️ **已知局限**：它读源码文本，所以它证明"代码里有这一行"，
 * 不证明"运行时真的传了"（后者由编译器和类型系统保证 —— `RemotePath` 的
 * 第三参是 `String?` 的位置参数，写了就传了）。
 */
class LocalRepoConfigIdCarryTest {

    private fun sourcesRoot(): java.io.File {
        val candidates = listOf(
            java.io.File("src/main/kotlin/com/cufiles/data"),
            java.io.File("app/src/main/kotlin/com/cufiles/data"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin：工作目录=${java.io.File(".").absolutePath}")
    }

    private fun sanitize(src: String): String {
        val bs = "/" + "*"; val be = "*" + "/"
        val noBlock = src.replace(
            Regex(Regex.escape(bs) + ".*?" + Regex.escape(be), RegexOption.DOT_MATCHES_ALL), "",
        )
        return noBlock.replace(Regex("//[^\n]*"), "")
    }

    private fun sourceOf(name: String): String {
        val f = sourcesRoot().walkTopDown().firstOrNull { it.name == "$name.kt" }
            ?: error("找不到 $name.kt")
        return sanitize(f.readText())
    }

    /**
     * 两个本地仓库的 `parentOf` 里，`RemotePath(...)` 必须带第三参 `location.configId`。
     *
     * **判据写成完整形态**（而不是 `grep 'configId'`）：
     * 完整形态自然唯一，不需要"总数减定义数"这类容易错的减法
     * （见 `docs/T10-HIDDEN-REMOTE.md` §17 对"数构造点"三次数错的记录）。
     */
    @Test
    fun `local repositories carry configId when re-wrapping a remote parent`() {
        val expected = "FileLocation.RemotePath(location.channel, parent, location.configId)"
        listOf("NativeFileRepository", "ShellFileRepository").forEach { name ->
            val src = sourceOf(name)
            org.junit.Assert.assertTrue(
                "⚠️ `$name.parentOf` 必须把 `configId` 沿用到父级位置。\n" +
                    "缺了它：远端位置经本地仓库中转（Hybrid 降级链第一级就是本地）后，\n" +
                    "configId 会静默丢成 null ⇒ 按 configId 的判据（isAtRoot）全部失效。\n" +
                    "期望出现：$expected",
                src.contains(expected),
            )
        }
    }

    /**
     * **反例**：证明上面的判据不是空转 —— 喂一个"漏了第三参"的假源码，它必须不匹配。
     */
    @Test
    fun `the criterion rejects a version that drops configId`() {
        val withoutConfigId = "is FileLocation.RemotePath -> " +
            "FileLocation.RemotePath(location.channel, parent)"
        val expected = "FileLocation.RemotePath(location.channel, parent, location.configId)"
        org.junit.Assert.assertFalse(
            "守门必须能发现漏传（否则它是空转的）",
            withoutConfigId.contains(expected),
        )
    }

    /**
     * **本地仓库刻意接受 NATIVE 通道 `RemotePath`** 这个前提，也必须被钉住。
     *
     * 若哪天有人"清理"掉 `localPathOf` 里那条兼容分支，那么 `parentOf` 里的
     * `RemotePath` 分支就没有存在理由了 —— **两处必须一起改或一起在**。
     * 这条测试保证了"读到 `parentOf` 时不会误以为那是笔误"。
     */
    @Test
    fun `localPathOf deliberately accepts NATIVE-channel remote paths`() {
        listOf("NativeFileRepository", "ShellFileRepository").forEach { name ->
            val src = sourceOf(name)
            org.junit.Assert.assertTrue(
                "⚠️ `$name.localPathOf` 必须仍然接受 `RemotePath(channel = NATIVE)` ——\n" +
                    "它是 `parentOf` 里那个 `RemotePath` 分支的存在理由。\n" +
                    "若这条被有意删除，请同时删掉 `parentOf` 的对应分支，并把本测试一起改。",
                src.contains("is FileLocation.RemotePath") && src.contains("GrantMethod.NATIVE"),
            )
        }
    }
}

/**
 * **路由契约**：本地仓库只认 `NATIVE` 通道的远端位置，其它通道必须返回 `null`
 * （0.1.24 t10，队长批准的"路由守门"）。
 *
 * ## 它守的是什么
 *
 * `NativeFileRepository.localPathOf` / `ShellFileRepository.localPathOf` 都有这条分支：
 * ```kotlin
 * is FileLocation.RemotePath -> if (location.channel == GrantMethod.NATIVE) {
 *     StoragePaths.canonical(location.path)
 * } else {
 *     null                      // ← **非 NATIVE 通道必须 null**
 * }
 * ```
 *
 * **`null` 是降级链的"我不处理"信号**：`HybridFileRepository.runChain` 靠它判断
 * "这一级处理不了，交给下一级"。若这里错误地返回了路径（而不是 `null`），
 * **本地仓库就会拿一个 SFTP/SMB 的路径去 `File.exists()`** ——
 * 它当然会返回 false，于是表现为"远端文件在本地看不存在"，而**没有任何报错**。
 *
 * ## 与 `parentOf` 那条的关系（成对约束）
 *
 * | 位置 | 约束 |
 * |---|---|
 * | `localPathOf` | **只认 NATIVE** |
 * | `parentOf` | 对收到的 `RemotePath` **沿用 `configId`** |
 *
 * **两处必须一起在**：若 `localPathOf` 收窄到只认 NATIVE，那 `parentOf` 里的
 * `RemotePath` 分支处理的就只能是 NATIVE 通道的位置；
 * 若哪天 `localPathOf` 放宽到接受任意通道，`parentOf` 那条就必须重新审。
 *
 * ## 为什么用**行为**测而不是源码测
 *
 * 这一条有可观测的输出（`null` vs 路径），而且 `StoragePaths.canonical` 只是
 * `Paths.normalize`（纯 JVM，无 Android 依赖）⇒ **可以在 JVM 单测里直接跑真实仓库。**
 * 比读源码文本强：它验的是**实际返回值**。
 */
class LocalRepoRoutingContractTest {

    private fun nativeRepo() = NativeFileRepository(sdkInt = 33, permissionOverride = { true })

    @Test
    fun `native repository accepts NATIVE-channel remote paths`() {
        val native = nativeRepo()
        val location = FileLocation.RemotePath(GrantMethod.NATIVE, "/storage/emulated/0/rep/a.txt")
        assertEquals(
            "NATIVE 通道的远端位置应被当本地路径处理（`parentOf` 的 RemotePath 分支依赖这条）",
            "/storage/emulated/0/rep/a.txt",
            native.localPathOf(location),
        )
    }

    @Test
    fun `native repository refuses non-NATIVE remote paths`() {
        val native = nativeRepo()
        listOf(GrantMethod.SHIZUKU, GrantMethod.ROOT).forEach { channel ->
            assertEquals(
                "⚠️ `localPathOf` 对 $channel 通道必须返回 null ——\n" +
                    "null 是降级链的『我不处理』信号。若返回路径，本地仓库会拿远端路径去 " +
                    "File.exists()，结果恒 false，表现为『远端文件在本地看不存在』且没有任何报错。",
                null,
                native.localPathOf(FileLocation.RemotePath(channel, "/srv/remote/x.txt")),
            )
        }
    }

    @Test
    fun `native repository refuses SAF uris`() {
        assertEquals(
            "SAF 不是本地文件系统路径，`localPathOf` 必须返回 null",
            null,
            nativeRepo().localPathOf(FileLocation.SafUri("content://doc/1", "doc")),
        )
    }

    @Test
    fun `a NATIVE remote location keeps its configId through parentOf`() {
        val native = nativeRepo()
        val location = FileLocation.RemotePath(
            channel = GrantMethod.NATIVE,
            path = "/storage/emulated/0/rep/sub/a.txt",
            configId = "cfg-42",
        )
        val parent = native.parentOf(location)
        org.junit.Assert.assertTrue("父级应是 RemotePath（类型保持）", parent is FileLocation.RemotePath)
        assertEquals(
            "⚠️ `configId` 必须沿用到父级 —— 丢了它，父级位置进导航后按 configId 的判据全部失效",
            "cfg-42",
            (parent as FileLocation.RemotePath).configId,
        )
    }

    @Test
    fun `a plain local location yields a LocalPath parent with no configId`() {
        val native = nativeRepo()
        val parent = native.parentOf(FileLocation.LocalPath.of("/storage/emulated/0/rep/a.txt"))
        org.junit.Assert.assertTrue("本地位置 ⇒ LocalPath", parent is FileLocation.LocalPath)
    }
}
