package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortField
import com.cufiles.data.SortOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RemoteFileRepository] 的测试：**用 [FakeRemoteClient]，不连网**。
 *
 * ## 这里覆盖的是"仓库层"而不是"协议层"
 *
 * 六个协议客户端的真实网络行为无法在 JVM 单测里验证（要真服务器）。但仓库层的
 * 逻辑**全部**可以：排序、过滤、位置类型校验、父目录边界、id 生成、错误翻译、
 * 不支持操作的显式失败。这些正是"界面完全不用改"这个承诺能成立的部分 ——
 * 只要 `list()` 的返回与本地通道同构，界面就无感。
 *
 * 真实网络验证在真机上做（见 `docs/T1-REMOTE-STORAGE.md` §6 的如实说明）。
 */
class RemoteRepositoryTest {

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
    }

    // ---------------- 辅助 ----------------

    private fun connectedRepository(
        config: RemoteConfig = FakeRemoteClient.testConfig(),
        failures: Map<String, RemoteError> = emptyMap(),
        root: String? = null,
        seed: FakeRemoteClient.() -> Unit = {},
    ): RemoteFileRepository = runBlocking {
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg, failures = failures)
                .apply(seed)
                .let { if (root != null) it.withRoot(root) else it }
        }
        val result = RemoteConnectionManager.connect(config)
        assertTrue("fake 连接应当成功：$result", result is RemoteConnectResult.Ok)
        RemoteFileRepository(config)
    }

    /**
     * 远程位置（**必须带 configId**）。
     *
     * ## ⚠️ 为什么默认值是 `"test-config"`（这是 GIGO 的修正）
     *
     * `RemoteFileRepository.parentOf` 的实现是：
     * ```kotlin
     * val childConfigId = (location as? RemotePath)?.configId
     * return RemotePath(GrantMethod.NATIVE, parent, childConfigId ?: config.id)
     * ```
     * —— **入参优先、入参没有才兜底**（这样"逐跳传播"与"上游漏传时当场终止"两者都成立）。
     *
     * 而本文件的配置几乎都是 `FakeRemoteClient.testConfig()`，它的默认 id 就是
     * **`"test-config"`**。所以：
     * - 若本函数只传 2 参（`configId = null`）⇒ 实现会兜底成 `"test-config"` ⇒
     *   产出 `RemotePath(NATIVE, "/", "test-config")`，而断言期望的是
     *   `RemotePath(NATIVE, "/", null)` ⇒ **不相等 ⇒ 三条 parentOf 用例红**；
     * - 而**实现是对的**（兜底正是它该做的）。
     *
     * ⇒ 这是典型的 GIGO：**"断言某字段被传播"的测试，必须让该字段在输入上非空。**
     * 否则你测的是"null 传 null"，而那是永远正确的；反过来实现正确而输入 null，
     * 测试就会红 —— **这类红最容易被误判成"实现有缺陷"。**（本轮我诊断
     * `navigation-engineer` 的同类问题时用的就是这条判据，他踩的也是它。）
     */
    private fun remote(path: String, configId: String? = "test-config"): FileLocation =
        FileLocation.RemotePath(GrantMethod.NATIVE, path, configId)

    // ---------------- 列表：排序与过滤 ----------------

    @Test
    fun `list returns entries sorted folders first`() = runBlocking {
        val repo = connectedRepository {
            seed(
                RemoteEntry("b.txt", "/b.txt", isDirectory = false, size = 10),
                RemoteEntry("a-dir", "/a-dir", isDirectory = true),
                RemoteEntry("a.txt", "/a.txt", isDirectory = false, size = 20),
            )
        }
        val result = repo.list(remote("/"))
        assertTrue(result.isOk)
        val names = result.valueOrNull!!.map { it.name }
        // 默认 SortOrder：目录置顶 + 名称升序。
        assertEquals(listOf("a-dir", "a.txt", "b.txt"), names)
    }

    @Test
    fun `list applies sort order from caller`() = runBlocking {
        val repo = connectedRepository {
            seed(
                RemoteEntry("small", "/small", isDirectory = false, size = 1),
                RemoteEntry("big", "/big", isDirectory = false, size = 1000),
                RemoteEntry("mid", "/mid", isDirectory = false, size = 500),
            )
        }
        val bySize = repo.list(remote("/"), sort = SortOrder(field = SortField.SIZE))
        assertEquals(listOf("small", "mid", "big"), bySize.valueOrNull!!.map { it.name })

        val bySizeDesc = repo.list(
            remote("/"),
            sort = SortOrder(field = SortField.SIZE, direction = com.cufiles.data.SortDirection.DESC),
        )
        assertEquals(listOf("big", "mid", "small"), bySizeDesc.valueOrNull!!.map { it.name })
    }

    @Test
    fun `remote list always shows dotfiles regardless of showHidden`() = runBlocking {
        // ⚠️ 0.1.24 t7：这条断言**被用户需求替换**，不是"放宽到能过"。
        //
        // | 版本 | 语义 |
        // |---|---|
        // | 上一轮 | 远端跟随 `showHidden`（默认不显示点文件） |
        // | **t7** | **远端永久显示隐藏文件，与本地设置彻底独立** |
        //
        // 用户要求两栏并存：左栏本地跟随开关、右栏远端永久显示，
        // 切本地开关时**右栏不变**。所以"默认不显示"这条直接与新要求冲突。
        //
        // 旧断言（`assertEquals(listOf("visible"), default...)`）保留在下面被注释的
        // 那一行里，让下一个人看得出这里曾经是另一种语义、以及它为什么改。
        // 旧：assertEquals(listOf("visible"), default.valueOrNull!!.map { it.name })
        val repo = connectedRepository {
            seed(
                RemoteEntry(".hidden", "/.hidden", isDirectory = false),
                RemoteEntry("visible", "/visible", isDirectory = false),
            )
        }

        val hiddenOff = repo.list(remote("/"), filter = ListFilter(showHidden = false))
        assertEquals(
            "远端永久显示：本地开关关着也要出现 .hidden",
            listOf(".hidden", "visible"),
            hiddenOff.valueOrNull!!.map { it.name },
        )

        val hiddenOn = repo.list(remote("/"), filter = ListFilter(showHidden = true))
        assertEquals(
            "本地开关切换**不能**改变远端列表",
            hiddenOff.valueOrNull!!.map { it.name },
            hiddenOn.valueOrNull!!.map { it.name },
        )
    }

    @Test
    fun `list filters by keyword`() = runBlocking {
        val repo = connectedRepository {
            seed(
                RemoteEntry("holiday.jpg", "/holiday.jpg", isDirectory = false),
                RemoteEntry("work.pdf", "/work.pdf", isDirectory = false),
            )
        }
        val result = repo.list(remote("/"), filter = ListFilter(keyword = "holi"))
        assertEquals(listOf("holiday.jpg"), result.valueOrNull!!.map { it.name })
    }

    @Test
    fun `list filters directories only`() = runBlocking {
        val repo = connectedRepository {
            seed(
                RemoteEntry("dir", "/dir", isDirectory = true),
                RemoteEntry("file", "/file", isDirectory = false),
            )
        }
        val result = repo.list(remote("/"), filter = ListFilter(directoriesOnly = true))
        assertEquals(listOf("dir"), result.valueOrNull!!.map { it.name })
    }

    // ---------------- FileEntry 映射 ----------------

    @Test
    fun `list maps remote entries to file entries with stable ids`() = runBlocking {
        val config = FakeRemoteClient.testConfig(id = "cfg-x")
        val repo = connectedRepository(config) {
            seed(RemoteEntry("f.txt", "/f.txt", isDirectory = false, size = 42, lastModified = 1234))
        }
        val entry = repo.list(remote("/")).valueOrNull!!.single()
        assertEquals("remote://cfg-x/f.txt", entry.id)
        assertEquals("/f.txt", entry.path)
        assertEquals("f.txt", entry.name)
        assertEquals(42L, entry.size)
        assertEquals(1234L, entry.lastModified)
        assertFalse(entry.isDirectory)
        assertNull("网络条目没有本地绝对路径", repo.localPathOf(remote("/f.txt")))
    }

    @Test
    fun `directory entries report size minus one`() = runBlocking {
        val repo = connectedRepository {
            seed(RemoteEntry("dir", "/dir", isDirectory = true, size = 9999))
        }
        val entry = repo.list(remote("/")).valueOrNull!!.single()
        assertEquals("目录的 size 约定是 -1", -1L, entry.size)
    }

    @Test
    fun `two stores with same path produce different ids`() = runBlocking {
        // 这是 id 必须带 configId 的原因：两条网络存储都有 /photos 时，
        // 界面的选中状态不能互相污染。
        val repoA = connectedRepository(FakeRemoteClient.testConfig(id = "a")) {
            seed(RemoteEntry("photos", "/photos", isDirectory = true))
        }
        val idA = repoA.list(remote("/")).valueOrNull!!.single().id
        RemoteConnectionManager.resetForTest()
        val repoB = connectedRepository(FakeRemoteClient.testConfig(id = "b")) {
            seed(RemoteEntry("photos", "/photos", isDirectory = true))
        }
        val idB = repoB.list(remote("/")).valueOrNull!!.single().id
        assertTrue("不同存储的同名路径 id 必须不同", idA != idB)
    }

    // ---------------- 位置类型校验 ----------------

    @Test
    fun `list rejects local path location with explicit error`() = runBlocking {
        // 网络仓库收到 LocalPath 是编程错误；必须给出可展示的错误，而不是崩。
        val repo = connectedRepository()
        val result = repo.list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertTrue(result.isFailure)
        val message = result.errorOrNull!!.userMessage()
        assertTrue("错误文案要说明这是位置类型问题：$message", message.contains("RemotePath"))
    }

    @Test
    fun `parentOf returns null at configured root`() {
        val config = FakeRemoteClient.testConfig(rootDir = "/sdcard")
        val repo = RemoteFileRepository(config, clientProvider = { null })
        assertNull("到根了就不能再往上", repo.parentOf(remote("/sdcard")))
        assertEquals(
            remote("/sdcard"),
            repo.parentOf(remote("/sdcard/sub")),
        )
    }

    @Test
    fun `parentOf refuses to climb above actual server root`() {
        // vsftpd 的 chroot：配置里写 /sdcard，服务器实际把用户关在 /。
        val config = FakeRemoteClient.testConfig(rootDir = "/")
        val repo = RemoteFileRepository(
            config = config,
            clientProvider = { null },
            resolvedRootProvider = { "/" },
        )
        assertNull(repo.parentOf(remote("/")))
        assertEquals(remote("/"), repo.parentOf(remote("/sub")))
    }

    @Test
    fun `parentOf uses resolved root not configured root`() {
        // 配置 /sdcard，但服务器 chroot 到 /data。此时 /data 才是不可再上的边界。
        val config = FakeRemoteClient.testConfig(rootDir = "/sdcard")
        val repo = RemoteFileRepository(
            config = config,
            clientProvider = { null },
            resolvedRootProvider = { "/data" },
        )
        assertNull(repo.parentOf(remote("/data")))
        assertEquals(remote("/data"), repo.parentOf(remote("/data/x")))
    }

    @Test
    fun `localPathOf is always null for remote`() {
        val repo = RemoteFileRepository(FakeRemoteClient.testConfig(), clientProvider = { null })
        assertNull(repo.localPathOf(remote("/x")))
        assertNull(repo.localPathOf(FileLocation.LocalPath.of("/x")))
    }

    // ---------------- 未连接 ----------------

    @Test
    fun `list without connection returns explicit not connected error`() = runBlocking {
        val repo = RemoteFileRepository(FakeRemoteClient.testConfig(), clientProvider = { null })
        val result = repo.list(remote("/"))
        assertTrue(result.isFailure)
        assertTrue(
            "未连接要说清楚：${result.errorOrNull!!.userMessage()}",
            result.errorOrNull!!.userMessage().contains("尚未连接"),
        )
    }

    // ---------------- 创建 ----------------

    @Test
    fun `create directory returns the new entry`() = runBlocking {
        val repo = connectedRepository()
        val result = repo.create(remote("/"), "新建文件夹", directory = true)
        assertTrue(result.isOk)
        val entry = result.valueOrNull!!
        assertEquals("新建文件夹", entry.name)
        assertTrue(entry.isDirectory)
        assertEquals("remote://test-config/新建文件夹", entry.id)
    }

    @Test
    fun `create rejects invalid names`() = runBlocking {
        val repo = connectedRepository()
        listOf("", "   ", ".", "..", "a/b").forEach { name ->
            val result = repo.create(remote("/"), name, directory = true)
            assertEquals(
                "「$name」必须被拦成 InvalidName",
                FileOperationError.InvalidName,
                result.errorOrNull,
            )
        }
    }

    @Test
    fun `create surfaces already exists`() = runBlocking {
        val repo = connectedRepository {
            seed(RemoteEntry("dup", "/dup", isDirectory = true))
        }
        val result = repo.create(remote("/"), "dup", directory = true)
        assertTrue(result.isFailure)
        assertTrue(
            "已存在要说清楚：${result.errorOrNull!!.userMessage()}",
            result.errorOrNull!!.userMessage().contains("已存在"),
        )
    }

    // ---------------- 错误翻译 ----------------

    @Test
    fun `remote auth error is translated to file error with user message`() = runBlocking {
        val repo = connectedRepository(failures = mapOf(
            FakeRemoteClient.OP_LIST to RemoteError.Auth("认证失败：用户名或密码不正确"),
        ))
        val result = repo.list(remote("/"))
        assertTrue(result.isFailure)
        // IoFailure 的统一形态是「读取目录失败：<cause 文案>」，
        // 与本地通道完全一致（界面不该为网络存储写第二套前缀）。
        assertEquals(
            "读取目录失败：认证失败：用户名或密码不正确",
            result.errorOrNull!!.userMessage(),
        )
        // 原始分类仍然可查（UI 若要给「编辑凭证」按钮需要它）。
        val cause = (result.errorOrNull as FileOperationError.IoFailure).cause
        assertTrue(cause is RemoteCause)
        assertTrue((cause as RemoteCause).error is RemoteError.Auth)
    }

    @Test
    fun `remote errors never become PermissionDenied`() = runBlocking {
        // PermissionDenied 在浏览器里会挂「去授权」按钮，而网络存储的认证问题
        // 要去改这条配置的凭证 —— 给一个通往系统设置页的按钮是误导。
        val repo = connectedRepository(failures = mapOf(
            FakeRemoteClient.OP_LIST to RemoteError.Denied("没有权限：/x"),
        ))
        val result = repo.list(remote("/"))
        assertTrue(result.errorOrNull is FileOperationError.IoFailure)
    }

    @Test
    fun `unsupported error carries protocol and operation`() {
        val error = RemoteError.Unsupported("重命名", RemoteProtocol.S3)
        assertEquals("S3 不支持「重命名」", error.userMessage)
    }

    // ---------------- 不可读路径 ----------------

    @Test
    fun `list of missing path fails with not found`() = runBlocking {
        val repo = connectedRepository()
        val result = repo.list(remote("/nope"))
        assertTrue(result.isFailure)
        assertTrue(
            "不存在的路径要报 not found：${result.errorOrNull!!.userMessage()}",
            result.errorOrNull!!.userMessage().contains("不存在"),
        )
    }

    @Test
    fun `list of a file path fails`() = runBlocking {
        val repo = connectedRepository {
            seed(RemoteEntry("f.txt", "/f.txt", isDirectory = false))
        }
        val result = repo.list(remote("/f.txt"))
        assertTrue(result.isFailure)
    }

    @Test
    fun `existsAsDirectory true for dir false for file`() = runBlocking {
        val repo = connectedRepository {
            seed(
                RemoteEntry("dir", "/dir", isDirectory = true),
                RemoteEntry("f.txt", "/f.txt", isDirectory = false),
            )
        }
        assertTrue(repo.existsAsDirectory(remote("/dir")))
        assertFalse(repo.existsAsDirectory(remote("/f.txt")))
        assertFalse(repo.existsAsDirectory(remote("/nope")))
    }

    // ---------------- 连接复用 ----------------

    @Test
    fun `repository reuses the connection created by manager`() = runBlocking {
        val config = FakeRemoteClient.testConfig()
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(config)
        val repo = RemoteFileRepository(config)
        // clientProvider 默认从 manager 取；连接已建立，list 应当直接用。
        assertTrue(repo.list(remote("/")).isOk)
        assertEquals(1, RemoteConnectionManager.count)
    }

    @Test
    fun `result type helper`() {
        // 顺带钉死 FileResult 的语义（仓库层全靠它）。
        val ok: FileResult<Int> = FileResult.ok(1)
        val fail: FileResult<Int> = FileResult.fail(FileOperationError.NotFound)
        assertTrue(ok.isOk)
        assertTrue(fail.isFailure)
        assertEquals(1, ok.valueOrNull)
        assertNull(fail.valueOrNull)
    }
}
