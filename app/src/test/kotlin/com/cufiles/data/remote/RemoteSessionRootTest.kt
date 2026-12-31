package com.cufiles.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `RemoteSessions`（会话的**实际开放根**边界）的判据测试（0.1.24 t7）。
 *
 * ## 它守的是什么
 *
 * 用户硬要求：*「从后台恢复到子目录时，也不能误把该子目录重新当成根」*。
 * 以及导航层的"到根了没有"必须有**唯一定义**（不能面包屑说能往上、按钮却灰着）。
 *
 * 判据分两类：
 *
 * | 类 | 用例 | 守的是 |
 * |---|---|---|
 * | **会话绑定** | `actualRoot never follows the current directory` | 用户那句"不能误把子目录当根" |
 * | **chroot** | `chrooted session reports the server root not the configured root` | vsftpd `chroot_local_user` 那种情形 |
 * | **保守方向** | `an unknown path is not reported as root` / `ambiguous root returns false` | 判错的代价不对称（宁可不禁用） |
 * | **生命周期** | `forget drops the session root` | 断开后重连要重新取根 |
 */
class RemoteSessionRootTest {

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteSessions.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteConnectionManager.resetForTest()
        RemoteSessions.resetForTest()
    }

    private fun config(id: String, rootDir: String = "/"): RemoteConfig =
        FakeRemoteClient.testConfig(id = id, rootDir = rootDir)

    /**
     * 连上一条，并让"服务器回的实际根"是 [serverRoot]（模拟 chroot / 家目录 / 共享根）。
     *
     * ⚠️ 必须 `seed` 出 [alsoSeed] 里的路径：`FakeRemoteClient.withRoot(...)` 表示
     * "服务器把我 chroot 到了别处"，此时它**不会**补目录（配置里的路径在服务器上
     * 根本不存在 —— 这正是 chroot 的语义）。所以凡是要对这些路径做 `list()` 的用例，
     * 都得显式把服务器上的真实目录 seed 出来，否则 `list` 会 NotFound。
     *
     * 第一版没 seed，两条用例红在 `repo.list(...).isOk` / `assertTrue` 上 ——
     * **那是脚手架的错**：真实服务器上 chroot 后那些目录当然存在。
     */
    private fun connectWithServerRoot(
        config: RemoteConfig,
        serverRoot: String,
        alsoSeed: List<String> = emptyList(),
    ): RemoteConfig {
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            val fake = FakeRemoteClient(cfg).withRoot(serverRoot)
            if (alsoSeed.isNotEmpty()) {
                fake.seed(*alsoSeed.map { RemoteEntry(it, it, isDirectory = true) }.toTypedArray())
            }
            fake
        }
        runBlocking { RemoteConnectionManager.connect(config) }
        return config
    }

    // ════════════════════════════════════════════════════════════════
    //  1. 未连接 ⇒ null（**不能**拿配置根冒充实际根）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `an unconnected store has no session root`() {
        assertNull("未连接 ⇒ null", RemoteSessions.of("never-connected"))
        assertNull("rootOf 同样 null", RemoteSessions.rootOf("never-connected"))
        assertFalse("不知道就不能说「是根」", RemoteSessions.isAtRoot("never-connected", "/"))
        assertFalse("也不知道是否在范围内", RemoteSessions.contains("never-connected", "/x"))
        assertTrue("all() 为空", RemoteSessions.all().isEmpty())
    }

    // ════════════════════════════════════════════════════════════════
    //  2. ⭐ 会话绑定：**实际根不跟随当前目录**
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `actualRoot never follows the current directory`() = runBlocking {
        // 这是**用户原话那条**的判据：*「从后台恢复到子目录时，也不能误把该子目录重新当成根」*
        val cfg = connectWithServerRoot(
            config("bound", "/docs"),
            serverRoot = "/docs",
            alsoSeed = listOf("/docs", "/docs/sub"),
        )

        val before = RemoteSessions.of(cfg.id)
        assertNotNull("连上之后有会话根", before)
        assertEquals("/docs", before!!.actualRoot)

        // 用户进子目录（列目录发生在子目录里）—— 会话根**不该变**
        val repo = RemoteFileRepository(config = cfg)
        assertTrue(repo.list(remoteRootLocation(cfg, "/docs/sub")).isOk)

        val after = RemoteSessions.of(cfg.id)
        assertEquals(
            "进子目录**不能**把根改成子目录（那会让用户退不出去）",
            "/docs",
            after!!.actualRoot,
        )
        assertEquals("会话身份不变", before.connectedAt, after.connectedAt)
        assertTrue("在根上 ⇒ isAtRoot true", RemoteSessions.isAtRoot(cfg.id, "/docs"))
        assertFalse(
            "子目录**不是**根 ⇒ isAtRoot false",
            RemoteSessions.isAtRoot(cfg.id, "/docs/sub"),
        )
    }

    @Test
    fun `chrooted session reports the server root not the configured root`() = runBlocking {
        // vsftpd `chroot_local_user`：配置写 /sdcard，服务器回的 pwd 是 `/`。
        val cfg = connectWithServerRoot(config("chroot", "/sdcard"), serverRoot = "/")

        val session = RemoteSessions.of(cfg.id)!!
        assertEquals("配置根是用户写的", "/sdcard", session.configuredRoot)
        assertEquals("**实际根**取服务器回的", "/", session.actualRoot)
        assertTrue("服务器改写了根 ⇒ 这个标志为 true", session.rootWasRewritten)

        assertTrue("实际根 `/` 才是边界", RemoteSessions.isAtRoot(cfg.id, "/"))
        assertFalse(
            "配置里那个 /sdcard 在 chroot 之后**不存在**，不该被当成根",
            RemoteSessions.isAtRoot(cfg.id, "/sdcard"),
        )
    }

    @Test
    fun `contains respects the actual root boundary`() = runBlocking {
        val cfg = connectWithServerRoot(config("scope", "/share"), serverRoot = "/share")
        assertTrue("根本身在内", RemoteSessions.contains(cfg.id, "/share"))
        assertTrue("子路径在内", RemoteSessions.contains(cfg.id, "/share/a/b"))
        assertFalse("根之外不在", RemoteSessions.contains(cfg.id, "/other"))
        assertFalse("前缀相似但不是子路径", RemoteSessions.contains(cfg.id, "/shared"))
    }

    // ════════════════════════════════════════════════════════════════
    //  3. 保守方向：判错的代价不对称（宁可"不认根"）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `an unknown path is not reported as root`() {
        // 没有会话开放 `/nothing` ⇒ 说"不是根"（最多多给一个动作、点下去失败并报原因）。
        assertFalse("没有任何会话时一律 false", RemoteSessions.isAtRoot("/nothing"))
        assertNull("ofPath 也 null", RemoteSessions.ofPath("/nothing"))
    }

    @Test
    fun `two sessions with the same literal root make the path-only judgement conservative`() = runBlocking {
        // ⚠️ 这是"多命中返回 false"的裁决判据（队长批准的不对称）：
        // 两条配置的根**字面相同**（都配了 /sdcard）⇒ 只给 path 时**无法区分**是哪个会话。
        //
        // 为什么返回 false 而不是"挑一个 true"：
        // - 说 false 的最坏后果 = 根没被识别 ⇒ 菜单多给一个动作、点下去失败并报原因（**可恢复**）；
        // - 说 true 的最坏后果 = **一个普通目录被当成根而禁删/禁改名**（用户想删删不掉，且不知原因）。
        val a = config("dup-a", "/sdcard")
        val b = config("dup-b", "/sdcard")
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        runBlocking {
            RemoteConnectionManager.connect(a)
            RemoteConnectionManager.connect(b)
        }
        assertEquals("两条会话都在", 2, RemoteConnectionManager.count)

        assertFalse(
            "两条会话的根字面相同 ⇒ 只给 path 无法区分 ⇒ **必须保守返回 false**",
            RemoteSessions.isAtRoot("/sdcard"),
        )
        assertNull("ofPath 同样返回 null", RemoteSessions.ofPath("/sdcard"))

        // 但**给了 configId 就能精确回答** —— 这正是两个重载存在的理由
        assertTrue("给 configId 就精确", RemoteSessions.isAtRoot(a.id, "/sdcard"))
        assertTrue("给 configId 就精确", RemoteSessions.isAtRoot(b.id, "/sdcard"))

        // ⚠️ 而在**单 activeConfig** 架构下这种"两条都开着"本身不会发生
        //（`RemoteStoreStore.activeConfig` 是单值 ⇒ 一次只有一条在被浏览），
        // 所以实际误判概率为零。这条用例守的是"将来若做多路复用，别顺手改成挑一个"。
    }

    // ════════════════════════════════════════════════════════════════
    //  4. 生命周期：断开 / 遗忘 / 重建会话
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `forget drops the session root so a reconnect re-reads it`() = runBlocking {
        // 队长加的第 6 条判据：断开后 `RemoteSessions.of(A) == null`。
        //
        // 为什么必须忘：chroot 配置改了、服务器换了、共享路径变了，重连后实际根都可能不同。
        // 忘了这一步，重连后还用旧会话的根做边界判断 ⇒ 用错边界。
        val cfg = connectWithServerRoot(config("forget-me", "/old"), serverRoot = "/old")
        assertEquals("/old", RemoteSessions.rootOf(cfg.id))

        assertNotNull("前置：有会话", RemoteConnectionManager.disconnect(cfg.id))
        RemoteSessions.forget(cfg.id)

        assertNull("断开 + forget 之后会话根必须为 null", RemoteSessions.of(cfg.id))

        // 重连到**新的实际根** ⇒ 取到的是新值，不是旧值
        RemoteConnectionManager.clientFactory = RemoteClientFactory { c -> FakeRemoteClient(c).withRoot("/new") }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertEquals("重连后取**新**实际根", "/new", RemoteSessions.rootOf(cfg.id))
        assertTrue(RemoteSessions.isAtRoot(cfg.id, "/new"))
        assertFalse("旧根不再是边界", RemoteSessions.isAtRoot(cfg.id, "/old"))
    }

    @Test
    fun `rebuilding a session updates the root and the identity`() = runBlocking {
        val cfg = config("rebuild", "/one")
        RemoteConnectionManager.clientFactory = RemoteClientFactory { c -> FakeRemoteClient(c).withRoot("/one") }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val first = RemoteSessions.of(cfg.id)!!
        assertEquals("/one", first.actualRoot)

        // 断开 → 重连到另一个实际根（模拟服务器改了 chroot）
        RemoteConnectionManager.disconnect(cfg.id)
        RemoteSessions.forget(cfg.id)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { c -> FakeRemoteClient(c).withRoot("/two") }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val second = RemoteSessions.of(cfg.id)!!
        assertEquals("实际根跟着新会话", "/two", second.actualRoot)
        assertTrue("身份（connectedAt）也变了", second.connectedAt >= first.connectedAt)
    }

    // ════════════════════════════════════════════════════════════════
    //  5. `firstListedPath`：**证据字段**，不参与根判定
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `recordFirstList remembers only the first listing and never overwrites`() = runBlocking {
        val cfg = connectWithServerRoot(config("first-list", "/"), serverRoot = "/")
        RemoteSessions.recordFirstList(cfg.id, "/")
        assertEquals("第一次记下", "/", RemoteSessions.of(cfg.id)!!.firstListedPath)

        // 后续进子目录**不该**改写它（改写后它就变成"当前目录"，丢了唯一用途）
        RemoteSessions.recordFirstList(cfg.id, "/sub")
        assertEquals(
            "只记第一次 —— 后续列目录不能改写它",
            "/",
            RemoteSessions.of(cfg.id)!!.firstListedPath,
        )
    }

    @Test
    fun `listing through the repository records the first listed path`() = runBlocking {
        // 端到端：`RemoteFileRepository.list` 成功时会记（它是唯一列目录入口）。
        val cfg = connectWithServerRoot(
            config("e2e-first", "/"),
            serverRoot = "/",
            alsoSeed = listOf("/sub"),
        )
        val repo = RemoteFileRepository(config = cfg)
        assertTrue(repo.list(remoteRootLocation(cfg)).isOk)
        assertEquals(
            "仓库列目录成功后要记下路径",
            "/",
            RemoteSessions.of(cfg.id)!!.firstListedPath,
        )

        // 进子目录：`firstListedPath` **不变**，`actualRoot` 也不变
        assertTrue(repo.list(remoteRootLocation(cfg, "/sub")).isOk)
        val after = RemoteSessions.of(cfg.id)!!
        assertEquals("firstListedPath 不变", "/", after.firstListedPath)
        assertEquals("actualRoot 不变", "/", after.actualRoot)
    }

    @Test
    fun `a failed listing does not record a first listed path`() = runBlocking {
        // 失败不是"列过了"：记下来会让 `firstListedPath` 变成一条假证据。
        val cfg = config("fail-first")
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(cfg)
        val repo = RemoteFileRepository(config = cfg)
        // 不存在的路径 ⇒ list 失败
        assertTrue(repo.list(remoteRootLocation(cfg, "/no-such-dir")).isFailure)
        assertNull("失败的 list 不该记 firstListedPath", RemoteSessions.of(cfg.id)!!.firstListedPath)
    }

    @Test
    fun `resetForTest clears recorded paths`() {
        RemoteSessions.resetForTest()
        assertTrue("清空后 all() 为空（无会话）", RemoteSessions.all().isEmpty())
    }
}
