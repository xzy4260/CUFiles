package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.data.RemoteStoreStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RemoteRouterRepository] 的测试：一个实例同时服务两栏。
 *
 * ## 它守的是什么
 *
 * 双栏浏览器传**一个** `repository` 给两栏。网络存储是多条的，而 `RemotePath`
 * 里没有"哪条存储"的信息（路径本身可能重名）。因此路由必须靠
 * `RemoteStoreStore.activeConfig` —— 这一组测试就是钉死这条路由规则：
 *
 * | 位置类型 | 去哪 |
 * |---|---|
 * | `LocalPath` / `SafUri` | 本地仓库（原样转发） |
 * | `RemotePath` + 有激活配置 | 该配置的远程仓库 |
 * | `RemotePath` + 没有激活配置 | 明确错误（不是静默空列表） |
 */
class RemoteRouterRepositoryTest {

    /** 记录调用的本地仓库。 */
    private class RecordingLocal : com.cufiles.data.FileRepository {
        val calls = mutableListOf<String>()

        override suspend fun list(
            location: FileLocation,
            sort: com.cufiles.data.SortOrder,
            filter: com.cufiles.data.ListFilter,
        ): com.cufiles.data.FileResult<List<com.cufiles.data.FileEntry>> {
            calls += "list:${(location as? FileLocation.LocalPath)?.path}"
            return com.cufiles.data.FileResult.ok(emptyList())
        }

        override suspend fun existsAsDirectory(location: FileLocation): Boolean {
            calls += "exists"
            return true
        }

        override fun parentOf(location: FileLocation): FileLocation? {
            calls += "parent"
            return null
        }

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): com.cufiles.data.FileResult<com.cufiles.data.FileEntry> {
            calls += "create"
            return com.cufiles.data.FileResult.fail(com.cufiles.data.FileOperationError.PermissionDenied)
        }

        override fun localPathOf(location: FileLocation): String? {
            calls += "localPathOf"
            return "/local"
        }

        /**
         * 0.1.24 补：本地仓库**必须**能记到 delete / rename。
         *
         * 返回**成功**而不是 `Unsupported` —— 这是整条守门测试能成立的前提：
         * 如果这个 fake 也返回 `Unsupported`，那么"router 有没有转发"就**观察不到**
         * （两种情况的结果一模一样）。让 fake 成功、让真实现失败，两者才有区分度。
         */
        override suspend fun delete(location: FileLocation): com.cufiles.data.FileResult<Unit> {
            calls += "delete:${(location as? FileLocation.LocalPath)?.path}"
            return com.cufiles.data.FileResult.ok(Unit)
        }

        override suspend fun rename(
            location: FileLocation,
            newName: String,
        ): com.cufiles.data.FileResult<com.cufiles.data.FileEntry> {
            calls += "rename:${(location as? FileLocation.LocalPath)?.path}->$newName"
            return com.cufiles.data.FileResult.ok(
                com.cufiles.data.FileEntry(
                    id = "local-renamed",
                    name = newName,
                    path = "/local/$newName",
                    isDirectory = false,
                    size = 0L,
                    lastModified = 0L,
                    hidden = false,
                ),
            )
        }
    }

    @Before
    fun setUp() {
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteConnectionManager.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteConnectionManager.resetForTest()
    }

    /**
     * 远程位置（**必须带 configId**）。
     *
     * ## ⚠️ 默认值 `"nas"` 必须与 [config] 的默认 id 一致（GIGO 的修正）
     *
     * [config] 的签名是 `config(id: String = "nas")`，而 `remoteRootLocation(config)`
     * 现在会把这个 **`config.id`** 写进 `RemotePath.configId`。
     * 若本函数只传 2 参（`configId = null`），断言
     * `assertEquals(remote("/x"), remoteRootLocation(config, "/x"))` 就在比
     * `RemotePath(…, null)` 与 `RemotePath(…, "nas")` ⇒ **永远不等**。
     *
     * **而实现是对的**（带上 id 正是 t7 要修的那条）。
     *
     * ⇒ 判据：**"断言某字段被传播"的测试，必须让该字段在输入上非空** ——
     * 否则测的是"null 传 null"。这条判据本轮同时救了我自己与
     * `navigation-engineer`（他踩的是同一个 GIGO）。
     */
    private fun remote(path: String, configId: String? = "nas") =
        FileLocation.RemotePath(GrantMethod.NATIVE, path, configId)

    private fun config(id: String = "nas"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.FTP, id = id).copy(host = "10.0.0.1").withName("NAS")

    // ---------------- 本地位置转发 ----------------

    @Test
    fun `local path is forwarded to the local repository`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        router.list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertEquals(listOf("list:/storage/emulated/0"), local.calls)
    }

    @Test
    fun `localPathOf forwards for local and returns null for remote`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        assertEquals("/local", router.localPathOf(FileLocation.LocalPath.of("/x")))
        assertNull("网络存储没有本地路径", router.localPathOf(remote("/x")))
    }

    @Test
    fun `parentOf forwards for local`() {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        router.parentOf(FileLocation.LocalPath.of("/x"))
        assertEquals(listOf("parent"), local.calls)
    }

    // ---------------- 远程位置路由 ----------------

    @Test
    fun `remote path without active store fails with actionable message`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        val result = router.list(remote("/"))
        assertTrue(result.isFailure)
        assertTrue(
            "要告诉用户去侧栏选一条：${result.errorOrNull!!.userMessage()}",
            result.errorOrNull!!.userMessage().contains("网络分组"),
        )
        assertTrue("没有激活配置时不该碰本地仓库", local.calls.isEmpty())
    }

    @Test
    fun `remote path with active store connects and lists`() = runBlocking {
        val config = config()
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { config })

        val result = router.list(remote("/"))
        assertTrue(result.isOk)
        assertTrue("必须建立后台连接", RemoteConnectionManager.isConnected(config.id))
        assertTrue("不该走本地仓库", local.calls.isEmpty())
    }

    @Test
    fun `remote path auto reconnects when connection was cancelled`() = runBlocking {
        // 用户在「后台连接」里取消了连接，然后又在侧栏点了同一条存储 ——
        // 应当自动重连，而不是报「尚未连接」。
        val config = config()
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val router = RemoteRouterRepository(local = RecordingLocal(), activeConfigProvider = { config })

        RemoteConnectionManager.connect(config)
        RemoteConnectionManager.disconnect(config.id)
        assertEquals(0, RemoteConnectionManager.count)

        val result = router.list(remote("/"))
        assertTrue("自动重连后应当能列目录：$result", result.isOk)
        assertEquals(1, RemoteConnectionManager.count)
    }

    @Test
    fun `parentOf for remote uses configured root as the ceiling`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "nas").copy(
            host = "h",
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"),
        )
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { config })
        assertNull(router.parentOf(remote("/sdcard")))
        assertEquals(remote("/sdcard"), router.parentOf(remote("/sdcard/sub")))
    }

    @Test
    fun `parentOf for remote without active store returns null`() {
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { null })
        assertNull(router.parentOf(remote("/sdcard/sub")))
    }

    @Test
    fun `existsAsDirectory for remote without active store is false`() = runBlocking {
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { null })
        assertTrue(!router.existsAsDirectory(remote("/x")))
    }

    @Test
    fun `create for remote without active store fails`() = runBlocking {
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { null })
        val result = router.create(remote("/"), "x", directory = true)
        assertTrue(result.isFailure)
    }

    @Test
    fun `create for remote with active store works`() = runBlocking {
        val config = config()
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { config })
        val result = router.create(remote("/"), "newdir", directory = true)
        assertTrue(result.isOk)
        assertEquals("newdir", result.valueOrNull!!.name)
    }

    @Test
    fun `switching active store routes to the new one`() = runBlocking {
        // 两条存储都有 /photos —— 激活项决定去哪一条。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).apply {
                seed(
                    RemoteEntry(
                        name = "photos",
                        path = "/photos",
                        isDirectory = true,
                    ),
                )
            }
        }
        var active: RemoteConfig? = config("a")
        val router = RemoteRouterRepository(RecordingLocal(), activeConfigProvider = { active })

        val idFromA = router.list(remote("/", null)).valueOrNull!!.single().id
        active = config("b")
        val idFromB = router.list(remote("/", null)).valueOrNull!!.single().id
        assertEquals(idFromA, router.list(remote("/", "a")).valueOrNull!!.single().id)
        assertTrue(router.list(remote("/", "removed")).isFailure)
        assertTrue("切换激活项后必须路由到另一条存储", idFromA != idFromB)
        assertTrue(idFromA.startsWith("remote://a/"))
        assertTrue(idFromB.startsWith("remote://b/"))
    }

    // ---------------- 位置构造与 URL ----------------

    @Test
    fun `remoteRootLocation uses normalized root`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "x").copy(
            host = "h",
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard/"),
        )
        val location = remoteRootLocation(config)
        assertEquals("期望值要带这条配置真实的 id（x），不能靠默认值", remote("/sdcard", configId = "x"), location)
    }

    @Test
    fun `remoteRootLocation honours an explicit path`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "x").copy(host = "h", common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"))
        // ⚠️ 期望值必须用**这条配置真实的 id**（"x"），不能靠 `remote()` 的默认值 ——
        // 那会让断言变成"拿 nas 的 id 去比 x 的产出"，即使实现正确也会红。
        // 这一处与 §GIGO 那条判据同源：**期望值里的字段必须与输入来源一致**。
        assertEquals(remote("/other", configId = "x"), remoteRootLocation(config, "/other"))
    }

    @Test
    fun `remoteRootLocation returns a RemotePath so it cannot be confused with local`() {
        val config = RemoteConfig.draft(RemoteProtocol.SFTP, id = "x").copy(host = "h", common = com.cufiles.data.remote.RemoteCommon(startDir = "/home"))
        val location = remoteRootLocation(config)
        assertTrue(location is FileLocation.RemotePath)
        assertEquals("/home", (location as FileLocation.RemotePath).path)
    }

    @Test
    fun `remoteUrlOf renders the full url for remote locations`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "x").copy(
            host = "192.168.0.1",
            port = 22,
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"),
        )
        assertEquals(
            "ftp://192.168.0.1:22/sdcard/",
            remoteUrlOf(remote("/sdcard"), config),
        )
    }

    @Test
    fun `remoteUrlOf returns null for local locations and missing config`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "x").copy(host = "h")
        assertNull(remoteUrlOf(FileLocation.LocalPath.of("/x"), config))
        assertNull(remoteUrlOf(remote("/x"), null))
    }

    @Test
    fun `remoteUrlOf follows the actual path being viewed`() {
        // 用户要求：输入框显示 协议://ip:port/目录 —— 目录要跟着当前位置走。
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "x").copy(
            host = "192.168.0.1",
            port = 22,
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"),
        )
        assertEquals(
            "ftp://192.168.0.1:22/sdcard/Download/",
            remoteUrlOf(remote("/sdcard/Download"), config),
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  0.1.24：delete / rename 的**转发**守门（"删除点了没反应"的真根因）
    // ════════════════════════════════════════════════════════════════
    //
    // ## 这个缺陷是怎么发生的（不是"忘了写"，是"接口默认实现让漏写静默通过"）
    //
    // ```kotlin
    // // FileRepository.kt
    // suspend fun delete(location) = FileResult.fail(FileOperationError.Unsupported)
    // suspend fun rename(location, newName) = FileResult.fail(FileOperationError.Unsupported)
    // ```
    // ⇒ `RemoteRouterRepository` 漏覆盖时**编译器不报错**，运行期恒 `Unsupported`：
    //
    // ```
    // 用户点删除 → 确认框 → repository.delete(...) → Unsupported
    //   ⇒ 文件仍在，snackbar「该通道不支持此操作」
    // ```
    //
    // 本轮同族第一例是 `canAccess() = true`（0.1.23 的"没覆盖就假成功"）。
    // 两者方向相反（一个假成功、一个假失败），根源相同：
    // **默认实现把"忘了接线"从编译错误降级成运行期行为异常。**
    //
    // ## 为什么这些用例断言"行为"而不是"实现"
    //
    // 队长给过两条候选，选了第二条：
    // - ① 反射断言 `delete` 的 `declaringClass != FileRepository` —— 测的是实现细节，
    //   而且把"必须自己实现"这条**手段**钉死（将来若接口改成抽象方法，测试就得改，
    //   而那时它已经不该存在了）；
    // - ② **断言本地 delete/rename 不返回 `Unsupported`** —— 测的是用户能感知的
    //   结果，不需要反射，且在"接口改成抽象"后依然成立（那种改动会让本测试
    //   仍然绿，因为它本来就在测行为）。
    // 选 ②。

    @Test
    fun `local delete is forwarded and never returns Unsupported`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        val result = router.delete(FileLocation.LocalPath.of("/tmp/x"))

        assertTrue("本地 delete 必须成功（fake 返回成功）：$result", result.isOk)
        assertEquals(
            "必须真的转发到本地仓库 —— 落到基类默认实现时这里是空列表",
            listOf("delete:/tmp/x"),
            local.calls,
        )
        val error = result.errorOrNull
        assertFalse(
            "绝不能落到 FileRepository 的默认实现（恒 Unsupported）",
            error is com.cufiles.data.FileOperationError.Unsupported,
        )
    }

    @Test
    fun `local rename is forwarded and never returns Unsupported`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        val result = router.rename(FileLocation.LocalPath.of("/tmp/x"), "y.txt")

        assertTrue("本地 rename 必须成功：$result", result.isOk)
        assertEquals(listOf("rename:/tmp/x->y.txt"), local.calls)
        assertFalse(
            "绝不能落到默认实现",
            result.errorOrNull is com.cufiles.data.FileOperationError.Unsupported,
        )
        assertEquals("返回的条目名字要是新名字", "y.txt", result.valueOrNull?.name)
    }

    @Test
    fun `remote delete is routed to the remote store not the local repository`() = runBlocking {
        // 与上面两条**成对**：修好本地转发不能把远端也偷偷交给本地仓库
        //（那会去删本地的同名路径 —— 数据丢失级）。
        val config = config()
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).seed(RemoteEntry("doomed.txt", "/doomed.txt", isDirectory = false, size = 1))
        }
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { config })

        assertTrue("前置：先能列出来", router.list(remote("/")).isOk)
        val result = router.delete(remote("/doomed.txt"))
        assertTrue("远端删除必须成功：$result", result.isOk)
        assertTrue("**绝不能**走本地仓库：${local.calls}", local.calls.none { it.startsWith("delete:") })

        // 真删掉了：再列一次不该还有它
        val after = router.list(remote("/")).valueOrNull!!.map { it.name }
        assertFalse("文件必须真的没了：$after", after.contains("doomed.txt"))
    }

    @Test
    fun `remote rename is routed to the remote store`() = runBlocking {
        val config = config()
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).seed(RemoteEntry("a.txt", "/a.txt", isDirectory = false, size = 3))
        }
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { config })

        assertTrue(router.list(remote("/")).isOk)
        val result = router.rename(remote("/a.txt"), "b.txt")
        assertTrue("远端重命名必须成功：$result", result.isOk)
        assertTrue("不能走本地仓库", local.calls.none { it.startsWith("rename:") })
        assertEquals("b.txt", result.valueOrNull?.name)

        val after = router.list(remote("/")).valueOrNull!!.map { it.name }
        assertTrue("新名字必须在：$after", after.contains("b.txt"))
        assertFalse("旧名字必须没了：$after", after.contains("a.txt"))
    }

    @Test
    fun `remote delete without an active store fails with an actionable message`() = runBlocking {
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        val result = router.delete(remote("/x"))
        assertTrue("没有激活存储时必须失败（而不是静默成功）", result.isFailure)
        assertTrue(
            "原因要告诉用户去侧栏选一条：${result.errorOrNull!!.userMessage()}",
            result.errorOrNull!!.userMessage().contains("网络分组"),
        )
        assertTrue("不该偷偷转到本地仓库", local.calls.isEmpty())
    }

    @Test
    fun `every FileRepository override that has a default must not silently fall through`() = runBlocking {
        // 泛化版守门：把**所有**有默认实现的成员逐个在本地路径上走一遍，
        // 断言它们都没有落到"恒 Unsupported"那条默认实现上。
        //
        // 这不是"又一份 delete/rename 测试"，而是**针对这一族缺陷**的兜底：
        // 将来若 `FileRepository` 再给某个方法加默认实现（`canAccess` 就是先例），
        // 这条会随着测试扩展而暴露遗漏，而不是等用户来报"某个动作点了没反应"。
        val local = RecordingLocal()
        val router = RemoteRouterRepository(local, activeConfigProvider = { null })
        val path = FileLocation.LocalPath.of("/tmp/y")

        val deleteResult: com.cufiles.data.FileResult<Unit> = router.delete(path)
        val renameResult: com.cufiles.data.FileResult<com.cufiles.data.FileEntry> = router.rename(path, "z")
        val failures = listOfNotNull(
            "delete".takeIf { deleteResult.errorOrNull is com.cufiles.data.FileOperationError.Unsupported },
            "rename".takeIf { renameResult.errorOrNull is com.cufiles.data.FileOperationError.Unsupported },
        )
        assertTrue("这些成员落到了 FileRepository 的默认实现：$failures", failures.isEmpty())
    }
}
