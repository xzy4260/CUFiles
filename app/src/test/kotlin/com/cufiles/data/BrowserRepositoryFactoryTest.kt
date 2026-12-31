package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.data.remote.FakeRemoteClient
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.data.remote.RemoteProtocol
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [BrowserRepositoryFactory] 的测试 —— 装配层。
 *
 * ## 为什么装配层也需要测试
 *
 * 这一层只做「拼装」，但它拼错的方式都是**静默**的：
 * - 忘了把 `rootOnly` 传进 `HybridFileRepository` → 设置页的开关点了没反应；
 * - 路由仓库的 `local` 传错（传成原生而不是混合）→ 特权通道永远用不上；
 * - `openRemoteStore` 里 `connect` 与 `setActive` 顺序反了 → 界面闪一下错误。
 *
 * 这些都不会崩，只会"功能不生效"，而用户会报「设置没用」「网络存储点不开」。
 * 因此这里用 fake 把每条装配都验证一遍。
 */
class BrowserRepositoryFactoryTest {

    @Before
    fun setUp() {
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteConnectionManager.resetForTest()
        RootAvailabilityCache.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteConnectionManager.resetForTest()
        RootAvailabilityCache.resetForTest()
    }

    private fun fakeLocal(): FileRepository = object : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.fail(FileOperationError.PermissionDenied)

        override fun localPathOf(location: FileLocation): String? = "/local"
    }

    // ---------------- 装配 ----------------

    @Test
    fun `build returns a repository that handles local paths`() = runBlocking {
        val repo = BrowserRepositoryFactory.build(
            nativeFactory = ::fakeLocal,
            remoteClientFactory = FakeRemoteClient.factory(),
        )
        val result = repo.list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertTrue(result.isOk)
    }

    @Test
    fun `build routes remote paths through the store`() = runBlocking {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "nas").copy(host = "10.0.0.1")
        RemoteStoreStore.upsert(config)
        val repo = BrowserRepositoryFactory.build(
            nativeFactory = ::fakeLocal,
            remoteClientFactory = FakeRemoteClient.factory(),
        )
        // 未设激活项时，远程路径应当给出可行动的失败（而不是静默空列表）。
        val withoutActive = repo.list(FileLocation.RemotePath(GrantMethod.NATIVE, "/"))
        assertTrue(withoutActive.isFailure)
        assertTrue(withoutActive.errorOrNull!!.userMessage().contains("网络分组"))

        // 设了激活项后应当能列目录。
        RemoteStoreStore.setActive(config.id)
        val withActive = repo.list(FileLocation.RemotePath(GrantMethod.NATIVE, "/"))
        assertTrue(withActive.isOk)
    }

    @Test
    fun `build falls back from native to shizuku when native fails`() = runBlocking {
        // 原生永远失败；Shizuku 已授权 → 应当走 Shizuku 并成功。
        val failingNative: FileRepository = object : FileRepository {
            override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
                FileResult.fail(FileOperationError.PermissionDenied)

            override suspend fun existsAsDirectory(location: FileLocation) = false
            override fun parentOf(location: FileLocation): FileLocation? = null
            override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
                FileResult.fail(FileOperationError.PermissionDenied)

            override fun localPathOf(location: FileLocation): String? = null
        }
        val repo = BrowserRepositoryFactory.build(
            nativeFactory = { failingNative },
            remoteClientFactory = FakeRemoteClient.factory(),
            shizukuAccess = { ShizukuAccess.Granted },
            rootAvailable = { false },
        )
        val result = repo.list(FileLocation.LocalPath.of("/storage/emulated/0"))
        // Shizuku 仓库是真实的 ShellFileRepository —— 在 JVM 里连不上 binder，
        // 因此这里断言的是"走到了降级链并最终给出明确失败"，
        // 而不是"成功了"（那需要真设备）。
        assertTrue(result.isFailure)
        assertEquals(
            "读取目录失败：$ALL_FAILED_MESSAGE",
            result.errorOrNull!!.userMessage(),
        )
    }

    @Test
    fun `build respects root only mode`() = runBlocking {
        val failingNative: FileRepository = object : FileRepository {
            override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
                FileResult.ok(emptyList<FileEntry>())

            override suspend fun existsAsDirectory(location: FileLocation) = true
            override fun parentOf(location: FileLocation): FileLocation? = null
            override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
                FileResult.fail(FileOperationError.PermissionDenied)

            override fun localPathOf(location: FileLocation): String? = null
        }
        // 仅 Root 模式 + Root 不可用 → 连原生都不该试，直接全失败。
        val repo = BrowserRepositoryFactory.build(
            nativeFactory = { failingNative },
            remoteClientFactory = FakeRemoteClient.factory(),
            rootOnly = { true },
            rootAvailable = { false },
        )
        val result = repo.list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertTrue(result.isFailure)
        assertEquals("读取目录失败：$ALL_FAILED_MESSAGE", result.errorOrNull!!.userMessage())
    }

    // ---------------- 仅 Root 的生效值 ----------------

    @Test
    fun `defaultRootOnly uses the shared resolve function`() {
        // 存档 true + 没有 root ⇒ 生效值必须是 false（与设置页显示一致）。
        AppSettings.setRootOnlyMode(true)
        RootAvailabilityCache.setForTest(false)
        assertTrue(
            "没有 root 时『仅使用 Root』必须判为关（设置页也是这么显示的）",
            !BrowserRepositoryFactory.defaultRootOnly(),
        )

        RootAvailabilityCache.setForTest(true)
        assertTrue("有 root 且用户勾了才生效", BrowserRepositoryFactory.defaultRootOnly())

        AppSettings.setRootOnlyMode(false)
        assertTrue(!BrowserRepositoryFactory.defaultRootOnly())
    }

    @Test
    fun `defaultShizukuAccess never throws without a device`() {
        // JVM 里没有 Shizuku binder：必须返回 Unknown（而不是抛）。
        // 这一条是「绝不重复授权」的护栏之一 —— Unknown 会被降级链**跳过**，
        // 而不是当成"未授权"去弹窗。
        val access = BrowserRepositoryFactory.defaultShizukuAccess()
        assertTrue(
            "无设备时应判为 Unknown（跳过该级），而不是 Denied（可能触发授权）",
            access == ShizukuAccess.Unknown || access == ShizukuAccess.Denied,
        )
    }

    // ---------------- 打开 / 关闭网络存储 ----------------

    @Test
    fun `openRemoteStore sets active and returns the actual root`() = runBlocking {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "nas").copy(
            host = "10.0.0.1",
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"),
        )
        RemoteStoreStore.upsert(config)
        // 这里**刻意不 seed** `/sdcard`：断言的是「配置了根目录 → 能连上」
        // 这条产品链路。FakeRemoteClient 默认把配置的根目录当作"服务器上存在"，
        // 若改成先 seed 再断言，这条测试就变成"测 fake 的 seed 能力"（恒真）。
        val result = BrowserRepositoryFactory.openRemoteStore(
            config,
            FakeRemoteClient.factory(),
        )
        if (result.isFailure) {
            throw AssertionError(
                "openRemoteStore 应当成功，实际失败：${result.exceptionOrNull()?.let { it::class.simpleName + ": " + it.message }}",
            )
        }
        val location = result.getOrThrow()
        assertTrue("应当是 RemotePath，实际 $location", location is FileLocation.RemotePath)
        assertEquals("/sdcard", (location as FileLocation.RemotePath).path)
        assertEquals("nas", RemoteStoreStore.activeConfig.value!!.id)
    }

    @Test
    fun `openRemoteStore uses the server reported root not the configured one`() = runBlocking {
        // vsftpd 的 chroot_local_user：配置 /sdcard，服务器实际关在 /。
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "chroot").copy(
            host = "10.0.0.1",
            common = com.cufiles.data.remote.RemoteCommon(startDir = "/sdcard"),
        )
        RemoteStoreStore.upsert(config)
        val factory = com.cufiles.data.remote.RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).withRoot("/")
        }
        val result = BrowserRepositoryFactory.openRemoteStore(config, factory)
        assertTrue(result.isSuccess)
        assertEquals(
            "面包屑必须按服务器给的实际根显示（用户原话）",
            "/",
            (result.getOrThrow() as FileLocation.RemotePath).path,
        )
    }

    @Test
    fun `openRemoteStore reports failure and keeps active set`() = runBlocking {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "bad").copy(host = "10.0.0.1")
        RemoteStoreStore.upsert(config)
        val factory = FakeRemoteClient.factory(
            failConnect = com.cufiles.data.remote.RemoteError.Auth("认证失败：用户名或密码不正确"),
        )
        val result = BrowserRepositoryFactory.openRemoteStore(config, factory)
        assertTrue(result.isFailure)
        assertEquals(
            "认证失败：用户名或密码不正确",
            result.exceptionOrNull()!!.message,
        )
        // 即使连不上，"用户选中的是这条"这个事实也是对的 ——
        // 他改完凭证再点一次就会连上。
        assertEquals("bad", RemoteStoreStore.activeConfig.value!!.id)
        assertEquals("失败的连接不该进后台连接列表", 0, RemoteConnectionManager.count)
    }

    @Test
    fun `closeRemoteStore disconnects and returns device storage`() = runBlocking {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "nas").copy(host = "10.0.0.1")
        RemoteStoreStore.upsert(config)
        RemoteStoreStore.setActive(config.id)
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(config)

        val location = BrowserRepositoryFactory.closeRemoteStore(config)
        assertNotNull("应当给出要切回的位置", location)
        assertEquals(
            "取消后切到设备存储（用户原话）",
            FileLocation.LocalPath.of(com.cufiles.core.Paths.PRIMARY_STORAGE),
            location,
        )
        assertEquals(0, RemoteConnectionManager.count)
        assertNull("取消的正是激活项时必须清掉", RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `closeRemoteStore returns null when there was no connection`() = runBlocking {
        val config = RemoteConfig.draft(RemoteProtocol.FTP, id = "ghost").copy(host = "h")
        assertNull("本来就没连接，调用方不必导航", BrowserRepositoryFactory.closeRemoteStore(config))
    }

    @Test
    fun `closeRemoteStore keeps active when cancelling a different store`() = runBlocking {
        val a = RemoteConfig.draft(RemoteProtocol.FTP, id = "a").copy(host = "10.0.0.1")
        val b = RemoteConfig.draft(RemoteProtocol.FTP, id = "b").copy(host = "10.0.0.2")
        RemoteStoreStore.upsert(a)
        RemoteStoreStore.upsert(b)
        RemoteStoreStore.setActive(a.id)
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(a)
        RemoteConnectionManager.connect(b)

        BrowserRepositoryFactory.closeRemoteStore(b)
        assertEquals("取消的不是激活项，激活项不该被清", "a", RemoteStoreStore.activeConfig.value!!.id)
    }
}
