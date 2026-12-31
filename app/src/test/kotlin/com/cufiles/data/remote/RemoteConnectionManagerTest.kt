package com.cufiles.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RemoteConnectionManager] 的测试（「后台连接」分组的数据源）。
 *
 * ## 覆盖的关键行为
 *
 * | 行为 | 用户原话 / 为什么重要 |
 * |---|---|
 * | 连接成功后出现在 `active` | *「连接上时侧栏动态新增分组「后台连接」」* |
 * | `disconnect` 后从 `active` 消失 | *「可以取消连接」* |
 * | 同一个 id 重复 connect **不**新建 socket | 用户连点两次不该泄漏连接 |
 * | 已死连接会被重建 | NAS 重启 / 切网络后点一下就能进去 |
 * | 连接失败时 `active` 不变、客户端被关闭 | 失败的连接不能留在列表里，也不能泄漏 fd |
 * | `disconnectAll` 清空 | 应用退出 / 测试隔离 |
 */
class RemoteConnectionManagerTest {

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
    }

    @Test
    fun `connect puts store into active list`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val config = FakeRemoteClient.testConfig(id = "nas")
        val result = RemoteConnectionManager.connect(config)
        assertTrue(result is RemoteConnectResult.Ok)
        assertEquals(1, RemoteConnectionManager.count)
        assertEquals("nas", RemoteConnectionManager.active.value.single().config.id)
        assertTrue(RemoteConnectionManager.isConnected("nas"))
    }

    @Test
    fun `connect reports the actual server root`() = runBlocking {
        // 用户要求「面包屑按实际获取到的远程根目录显示」。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).withRoot("/chrooted")
        }
        val config = FakeRemoteClient.testConfig(rootDir = "/sdcard")
        val result = RemoteConnectionManager.connect(config)
        assertEquals(RemoteConnectResult.Ok("/chrooted"), result)
        assertEquals("/chrooted", RemoteConnectionManager.connectionFor(config.id)!!.root)
    }

    @Test
    fun `connect is idempotent for same id`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val config = FakeRemoteClient.testConfig(id = "same")
        RemoteConnectionManager.connect(config)
        val first = RemoteConnectionManager.connectionFor("same")!!.client
        RemoteConnectionManager.connect(config)
        val second = RemoteConnectionManager.connectionFor("same")!!.client
        assertEquals("同一个 id 不该新建连接", 1, RemoteConnectionManager.count)
        assertTrue("必须复用同一个客户端实例", first === second)
    }

    @Test
    fun `two different stores both stay connected`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "a"))
        RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "b"))
        assertEquals(2, RemoteConnectionManager.count)
        assertEquals(listOf("a", "b"), RemoteConnectionManager.active.value.map { it.config.id })
    }

    @Test
    fun `disconnect removes and closes`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val config = FakeRemoteClient.testConfig(id = "x")
        RemoteConnectionManager.connect(config)
        val client = RemoteConnectionManager.connectionFor("x")!!.client
        val removed = RemoteConnectionManager.disconnect("x")
        assertNotNull(removed)
        assertFalse("取消后客户端必须被关闭", client.isAlive())
        assertEquals(0, RemoteConnectionManager.count)
        assertFalse(RemoteConnectionManager.isConnected("x"))
    }

    @Test
    fun `disconnect unknown id returns null`() = runBlocking {
        assertNull(RemoteConnectionManager.disconnect("nope"))
    }

    @Test
    fun `disconnectAll clears everything`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "a"))
        RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "b"))
        RemoteConnectionManager.disconnectAll()
        assertEquals(0, RemoteConnectionManager.count)
        assertTrue(RemoteConnectionManager.active.value.isEmpty())
    }

    @Test
    fun `failed connect does not add to active`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory(
            failConnect = RemoteError.Auth("认证失败：用户名或密码不正确"),
        )
        val result = RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "bad"))
        assertTrue(result is RemoteConnectResult.Failed)
        assertEquals(
            "认证失败：用户名或密码不正确",
            (result as RemoteConnectResult.Failed).message,
        )
        assertEquals("失败的连接绝不能留在列表里", 0, RemoteConnectionManager.count)
    }

    @Test
    fun `dead connection is rebuilt on reconnect`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val config = FakeRemoteClient.testConfig(id = "flaky")
        RemoteConnectionManager.connect(config)
        val first = RemoteConnectionManager.connectionFor("flaky")!!.client
        // 模拟 NAS 重启：连接死掉。
        first.close()
        assertFalse(first.isAlive())

        RemoteConnectionManager.connect(config)
        val second = RemoteConnectionManager.connectionFor("flaky")!!.client
        assertTrue("死连接必须被重建", first !== second)
        assertTrue(second.isAlive())
        assertEquals(1, RemoteConnectionManager.count)
    }

    @Test
    fun `active is observable state flow`() = runBlocking {
        // 侧栏的「后台连接」分组靠 collectAsState() 观察它 —— 必须是 StateFlow。
        val seen = ArrayList<Int>()
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        seen += RemoteConnectionManager.active.value.size
        RemoteConnectionManager.connect(FakeRemoteClient.testConfig(id = "a"))
        seen += RemoteConnectionManager.active.value.size
        RemoteConnectionManager.disconnect("a")
        seen += RemoteConnectionManager.active.value.size
        assertEquals(listOf(0, 1, 0), seen)
    }

    /**
     * 反向保护：「配置的根目录不存在 ⇒ 连接失败」这条**错误路径**必须仍然可测。
     *
     * `FakeRemoteClient` 默认把配置的根目录当作"服务器上存在"（为了让
     * 「配置根目录 → 连接成功」这条正向链路能被真实断言，而不是靠先 seed 再断言
     * 变成恒真）。代价是 NotFound 分支默认不可达 —— 因此保留了
     * [FakeRemoteClient.requireExistingRoot] 显式开关。
     *
     * 这条测试的作用是**钉住那个开关**：万一将来有人把 `requireExistingRoot`
     * 删掉（"反正没人用"），这条会立刻红，而不是让错误路径悄悄变成不可测。
     */
    @Test
    fun `connect fails when the configured root does not exist and the guard is on`() = runBlocking {
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).requireExistingRoot()
        }
        val config = FakeRemoteClient.testConfig(id = "missing-root", rootDir = "/no-such-dir")
        val result = RemoteConnectionManager.connect(config)
        assertTrue("根目录不存在时必须失败", result is RemoteConnectResult.Failed)
        assertTrue(
            "失败原因要说清楚是路径不存在：${(result as RemoteConnectResult.Failed).message}",
            result.message.contains("不存在"),
        )
        assertEquals("失败的连接不该进列表", 0, RemoteConnectionManager.count)
    }

    @Test
    fun `connect succeeds for a configured root that the server has`() = runBlocking {
        // 与上一条配对：默认（不带 guard）时，配置的根目录被当作"服务器上存在"。
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val config = FakeRemoteClient.testConfig(id = "has-root", rootDir = "/sdcard")
        val result = RemoteConnectionManager.connect(config)
        assertTrue("配置的根目录存在时应当连上：$result", result is RemoteConnectResult.Ok)
        assertEquals(1, RemoteConnectionManager.count)
    }

    @Test
    fun `resetForTest clears state and restores default factory`() {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        RemoteConnectionManager.resetForTest()
        assertEquals(0, RemoteConnectionManager.count)
        // 默认工厂必须是生产实现（否则真机会拿不到客户端）。
        assertTrue(RemoteConnectionManager.clientFactory === DefaultRemoteClientFactory)
    }
}
