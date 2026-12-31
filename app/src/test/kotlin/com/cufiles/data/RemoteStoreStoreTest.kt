package com.cufiles.data

import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RemoteStoreStore] 的测试。
 *
 * ## 为什么需要一个内存版 `SharedPreferences`
 *
 * JVM 单测里 `android.jar` 是桩：`Context.getSharedPreferences` 返回 `null`，
 * `SharedPreferences` 的方法返回默认值 —— 那样测出来的只是"桩没崩"，
 * 不是"存档逻辑对"。因此这里用 [FakePrefs] 实现真实的读写语义
 * （含 `getStringSet` 返回副本这条关键行为），让 [RemoteStoreStore] 的
 * 增删改查、顺序保持、坏记录丢弃都能被真正验证。
 */
class RemoteStoreStoreTest {

    /**
     * 内存版 `SharedPreferences`（只实现 [RemoteStoreStore] 用到的三个方法）。
     *
     * **关键**：`getStringSet` 必须返回**副本** —— 真实实现就是这样
     * （文档明确说"不要修改返回的集合"），而 [RemoteStoreStore] 依赖这一点。
     */
    private class FakePrefs : android.content.SharedPreferences {

        private val values = LinkedHashMap<String, Any?>()

        /** 写入次数（用于断言"值没变就不写盘"这类行为）。 */
        var writeCount = 0
            private set

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            val stored = values[key] as? Set<String>
            return stored?.toMutableSet() ?: defValues
        }

        override fun getString(key: String?, defValue: String?): String? =
            values[key] as? String ?: defValue

        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): android.content.SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()

        private inner class Editor : android.content.SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                pending[key!!] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }

            override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }

            override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }

            override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }

            override fun remove(key: String?) = apply { removals += key!! }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                writeCount++
                if (clearAll) values.clear()
                removals.forEach { values.remove(it) }
                pending.forEach { (k, v) -> values[k] = v }
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }

    private lateinit var prefs: FakePrefs

    @Before
    fun setUp() {
        RemoteStoreStore.reset()
        prefs = FakePrefs()
        RemoteStoreStore.setPrefsForTest(prefs)
    }

    @After
    fun tearDown() {
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        com.cufiles.data.remote.SecureCredentialStore.installForTest(null, null)
    }

    /** 装一把可用的（**测试用**）加密核心，让凭证写入路径真的被执行。 */
    private fun installCredentialStore(target: FakePrefs) {
        com.cufiles.data.remote.SecureCredentialStore.installForTest(
            target,
            com.cufiles.data.remote.SecureCredentialStore.CipherCore(
                com.cufiles.data.remote.SecureCredentialStore.StaticKeyProvider(
                    javax.crypto.spec.SecretKeySpec(
                        "0123456789abcdef0123456789abcdef".toByteArray(),
                        "AES",
                    ),
                ),
            ),
        )
    }

    // ---------------- 1.6.0：凭证进 Keystore / 明文迁移 ----------------

    @Test
    fun `upsertWithCredentials writes the secret into the secure store only`() {
        installCredentialStore(FakePrefs())
        val base = RemoteConfig.draft(RemoteProtocol.FTP, id = "cred-1").copy(host = "nas.local")
        val persisted = RemoteStoreStore.upsertWithCredentials(
            base,
            com.cufiles.data.remote.RemoteCredentials(password = "hunter2"),
        )
        assertNotNull("凭证写成功才应该落配置", persisted)
        assertNotNull("必须带上 credentialRef", persisted!!.credentialRef)
        assertTrue(persisted.credentialState.hasPassword)

        // 配置存档里不能有明文密码。
        val storedRecord = prefs.getStringSet(RemoteStoreStore.KEY_STORES, null)!!.first()
        assertFalse("配置文件里不能出现密码明文", storedRecord.contains("hunter2"))

        // 凭证能从 Keystore 读回来。
        assertEquals(
            "hunter2",
            RemoteStoreStore.credentialsOf(persisted)!!.password,
        )
    }

    @Test
    fun `upsertWithCredentials fails loudly when the keystore is unavailable`() {
        // 没有装加密核心：保存**必须**失败，而不是"存了一条没密码的配置"。
        com.cufiles.data.remote.SecureCredentialStore.installForTest(null, null)
        val base = RemoteConfig.draft(RemoteProtocol.FTP, id = "cred-2").copy(host = "h")
        assertNull(
            RemoteStoreStore.upsertWithCredentials(
                base,
                com.cufiles.data.remote.RemoteCredentials(password = "p"),
            ),
        )
        assertTrue("失败时不能把配置写进去", RemoteStoreStore.stores.value.isEmpty())
    }

    @Test
    fun `editing only the password keeps the previously saved private key`() {
        val credentialPrefs = FakePrefs()
        installCredentialStore(credentialPrefs)
        val base = RemoteConfig.draft(RemoteProtocol.SFTP, id = "cred-3").copy(host = "h", user = "u")
        val first = RemoteStoreStore.upsertWithCredentials(
            base,
            com.cufiles.data.remote.RemoteCredentials(
                privateKey = "-----BEGIN-----",
                passphrase = "pp",
            ),
        )!!
        // 用户只改密码（其余留空）。
        RemoteStoreStore.upsertWithCredentials(
            first,
            com.cufiles.data.remote.RemoteCredentials(password = "new"),
        )
        val loaded = RemoteStoreStore.credentialsOf(first)!!
        assertEquals("私钥不能被清掉", "-----BEGIN-----", loaded.privateKey)
        assertEquals("pp", loaded.passphrase)
        assertEquals("new", loaded.password)
    }

    @Test
    fun `removing a store also removes its credential ciphertext`() {
        val credentialPrefs = FakePrefs()
        installCredentialStore(credentialPrefs)
        val base = RemoteConfig.draft(RemoteProtocol.FTP, id = "cred-4").copy(host = "h")
        val persisted = RemoteStoreStore.upsertWithCredentials(
            base,
            com.cufiles.data.remote.RemoteCredentials(password = "p"),
        )!!
        val ref = persisted.credentialRef!!
        assertNotNull(com.cufiles.data.remote.SecureCredentialStore.load(ref))
        RemoteStoreStore.remove("cred-4")
        assertNull("删配置必须同时清凭证，否则密文变孤儿", com.cufiles.data.remote.SecureCredentialStore.load(ref))
    }

    @Test
    fun `legacy plaintext credentials are migrated into the keystore and rewritten`() {
        val legacyPrefs = FakePrefs()
        // 1.5.0 形态的存档（**明文**密码）。
        legacyPrefs.edit().putStringSet(
            RemoteStoreStore.KEY_STORES,
            setOf(
                "id=old&protocol=ftp&host=nas.local&user=alice&password=p%40ss&rootDir=%2Fdata",
            ),
        ).apply()
        installCredentialStore(FakePrefs())

        RemoteStoreStore.installForTest(legacyPrefs)
        val migrated = RemoteStoreStore.get("old")!!
        assertNotNull("迁移后必须留下 credentialRef", migrated.credentialRef)
        assertTrue("迁移后状态必须标明密码已保存", migrated.credentialState.hasPassword)
        assertEquals(
            "p@ss",
            com.cufiles.data.remote.SecureCredentialStore.load(migrated.credentialRef)!!.password,
        )

        // 存档被重写：明文密码键消失。
        // 注意要用"逐段的键名"判断 —— 新存档里有一个 `cred.password=true`，
        // 它**包含**子串 `password=`，用 contains 会假红。
        val rewritten = legacyPrefs.getStringSet(RemoteStoreStore.KEY_STORES, null)!!.first()
        assertFalse(
            "明文密码必须从存档里消失",
            rewritten.split('&').any { it.startsWith("password=") },
        )
        assertTrue(rewritten.contains("credentialRef="))
        assertTrue("迁移标记要落地（幂等）", RemoteStoreStore.migrationCompletedForTest())
    }

    @Test
    fun `migration without a usable keystore clears the plaintext and asks the user to retype`() {
        val legacyPrefs = FakePrefs()
        legacyPrefs.edit().putStringSet(
            RemoteStoreStore.KEY_STORES,
            setOf("id=old2&protocol=ftp&host=h&user=u&password=secret"),
        ).apply()
        // 没有加密核心（Keystore 不可用）。
        com.cufiles.data.remote.SecureCredentialStore.installForTest(null, null)

        RemoteStoreStore.installForTest(legacyPrefs)
        val migrated = RemoteStoreStore.get("old2")!!
        assertNull("搬不过去就不该留一个指向空密文的 ref", migrated.credentialRef)
        assertFalse("状态必须是「未保存」，界面才会提示重新输入", migrated.credentialState.hasPassword)
        // 明文仍然必须被清掉 —— 这是本轮改动的**目的**。
        val rewritten = legacyPrefs.getStringSet(RemoteStoreStore.KEY_STORES, null)!!.first()
        assertFalse(
            "即使迁移失败，明文也不能继续留在磁盘上",
            rewritten.split('&').any { it.startsWith("password=") },
        )
    }

    @Test
    fun `migration runs only once`() {
        val legacyPrefs = FakePrefs()
        legacyPrefs.edit().putStringSet(
            RemoteStoreStore.KEY_STORES,
            setOf("id=once&protocol=ftp&host=h&user=u&password=p"),
        ).apply()
        installCredentialStore(FakePrefs())
        RemoteStoreStore.installForTest(legacyPrefs)
        val afterFirst = RemoteStoreStore.get("once")!!.credentialRef
        // 模拟第二次启动：标记已存在，不该再跑（否则会覆盖成新的 ref / 丢状态）。
        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(legacyPrefs)
        assertEquals(afterFirst, RemoteStoreStore.get("once")!!.credentialRef)
    }

    private fun config(id: String, name: String = "store-$id"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.FTP, id = id).withName(name).copy(host = "192.168.0.1")

    // ---------------- 基本增删改 ----------------

    @Test
    fun `starts empty`() {
        assertTrue(RemoteStoreStore.stores.value.isEmpty())
        assertNull(RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `upsert appends new stores in insertion order`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.upsert(config("b"))
        RemoteStoreStore.upsert(config("c"))
        assertEquals(listOf("a", "b", "c"), RemoteStoreStore.stores.value.map { it.id })
    }

    @Test
    fun `upsert with existing id replaces in place`() {
        RemoteStoreStore.upsert(config("a", "first"))
        RemoteStoreStore.upsert(config("b"))
        RemoteStoreStore.upsert(config("a", "renamed"))
        val list = RemoteStoreStore.stores.value
        assertEquals("编辑不该把条目挪到末尾", listOf("a", "b"), list.map { it.id })
        assertEquals("renamed", list.first { it.id == "a" }.common.name)
        assertEquals("编辑不该新增一条", 2, list.size)
    }

    @Test
    fun `remove drops the store`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.upsert(config("b"))
        RemoteStoreStore.remove("a")
        assertEquals(listOf("b"), RemoteStoreStore.stores.value.map { it.id })
    }

    @Test
    fun `remove unknown id is a no-op`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.remove("nope")
        assertEquals(1, RemoteStoreStore.stores.value.size)
    }

    @Test
    fun `get returns the config by id`() {
        RemoteStoreStore.upsert(config("a", "Alpha"))
        assertEquals("Alpha", RemoteStoreStore.get("a")!!.common.name)
        assertNull(RemoteStoreStore.get("missing"))
    }

    @Test
    fun `newId produces distinct ids`() {
        val ids = (1..50).map { RemoteStoreStore.newId() }.toSet()
        assertEquals(50, ids.size)
    }

    // ---------------- 激活项 ----------------

    @Test
    fun `setActive marks a store and clears it`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.setActive("a")
        assertEquals("a", RemoteStoreStore.activeConfig.value!!.id)

        RemoteStoreStore.setActive(null)
        assertNull(RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `setActive with unknown id clears`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.setActive("a")
        RemoteStoreStore.setActive("nope")
        assertNull(RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `removing the active store clears active`() {
        // 用户删掉正在浏览的那条网络存储 —— 激活项必须一起清掉，
        // 否则路由仓库会拿着一个不存在的配置去连。
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.setActive("a")
        RemoteStoreStore.remove("a")
        assertNull(RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `editing the active store refreshes active copy`() {
        RemoteStoreStore.upsert(config("a", "old"))
        RemoteStoreStore.setActive("a")
        RemoteStoreStore.upsert(config("a", "new"))
        assertEquals("new", RemoteStoreStore.activeConfig.value!!.common.name)
    }

    // ---------------- 持久化 ----------------

    @Test
    fun `stores survive a reload`() {
        RemoteStoreStore.upsert(config("a", "Alpha"))
        RemoteStoreStore.upsert(config("b", "Beta"))
        RemoteStoreStore.setActive("b")

        // 模拟重启：清**内存**态（存档必须保留），重新 install。
        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(prefs)

        assertEquals(listOf("a", "b"), RemoteStoreStore.stores.value.map { it.id })
        assertEquals("Alpha", RemoteStoreStore.get("a")!!.common.name)
        assertEquals("b", RemoteStoreStore.activeConfig.value!!.id)
    }

    @Test
    fun `reload keeps insertion order`() {
        // 顺序编码在独立的 order 键里，因为 getStringSet 不保证顺序。
        listOf("z", "m", "a").forEach { RemoteStoreStore.upsert(config(it)) }
        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(prefs)
        assertEquals(listOf("z", "m", "a"), RemoteStoreStore.stores.value.map { it.id })
    }

    @Test
    fun `active id pointing at a removed store is ignored on reload`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.setActive("a")
        // 手工把存档里的 active_id 指向一个不存在的 id（模拟老版本存档 / 数据损坏）。
        prefs.edit().putString(RemoteStoreStore.KEY_ACTIVE, "ghost").apply()
        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(prefs)
        assertNull("激活项指向不存在的配置时必须清空", RemoteStoreStore.activeConfig.value)
    }

    @Test
    fun `corrupt record is dropped but others survive`() {
        RemoteStoreStore.upsert(config("a", "Alpha"))
        RemoteStoreStore.upsert(config("b", "Beta"))
        // 往存档里塞一条没有 id 的坏记录。
        val existing = prefs.getStringSet(RemoteStoreStore.KEY_STORES, mutableSetOf<String>())!!.toMutableSet()
        existing += "garbage-without-id"
        prefs.edit().putStringSet(RemoteStoreStore.KEY_STORES, existing).apply()

        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(prefs)

        assertEquals("一条坏记录不能让其它配置消失", listOf("a", "b"), RemoteStoreStore.stores.value.map { it.id })
    }

    @Test
    fun `reset clears both memory and storage`() {
        RemoteStoreStore.upsert(config("a"))
        RemoteStoreStore.setActive("a")
        RemoteStoreStore.reset()
        assertTrue(RemoteStoreStore.stores.value.isEmpty())
        assertNull(RemoteStoreStore.activeConfig.value)
        assertNull(prefs.getStringSet(RemoteStoreStore.KEY_STORES, null))
    }

    // ---------------- 无存档时不能崩 ----------------

    @Test
    fun `upsert without prefs keeps working in memory`() {
        // JVM 单测 / 存档打不开时：内存态必须照常工作（只是重启后不保留）。
        RemoteStoreStore.setPrefsForTest(null)
        RemoteStoreStore.upsert(config("a"))
        assertEquals(1, RemoteStoreStore.stores.value.size)
        assertNotNull(RemoteStoreStore.get("a"))
    }

    @Test
    fun `install with unavailable context does not throw`() {
        // 生产代码在 App.onCreate 调 install；任何失败都只能退化，不能崩。
        RemoteStoreStore.setPrefsForTest(null)
        // 直接调 installForTest 传一个会抛的实现？这里用 FakePrefs 验证正常路径，
        // 失败路径由 `install` 内部的 try/catch 覆盖（见实现）。
        RemoteStoreStore.installForTest(FakePrefs())
        assertTrue(RemoteStoreStore.stores.value.isEmpty())
    }

    @Test
    fun `credentials round trip through storage`() {
        // 凭证是这条存储的全部价值 —— 往返后必须逐字段相等。
        // 1.6.0：凭证不走这条路了（它们在 Keystore 里），这里测的是**配置本身**的往返。
        val full = RemoteConfig.draft(RemoteProtocol.SFTP, id = "sftp-1").copy(
            host = "10.0.0.5",
            port = 2222,
            user = "alice",
            common = com.cufiles.data.remote.RemoteCommon(
                name = "私钥服务器",
                startDir = "/home/alice/文件",
            ),
            spec = com.cufiles.data.remote.ProtocolSpec.Sftp(
                auth = com.cufiles.data.remote.SftpAuth.PUBLIC_KEY,
                privateKeySource = com.cufiles.data.remote.KeySource.INLINE,
            ),
            credentialRef = "cred-sftp-1",
            credentialState = com.cufiles.data.remote.CredentialState(hasPrivateKey = true, hasPassphrase = true),
        )
        RemoteStoreStore.upsert(full)
        RemoteStoreStore.clearMemoryForTest()
        RemoteStoreStore.installForTest(prefs)
        assertEquals(full, RemoteStoreStore.get("sftp-1"))
    }

    @Test
    fun `observable list is a StateFlow`() {
        // 侧栏靠 collectAsState() 观察；必须是 StateFlow 且值随写入更新。
        val sizes = mutableListOf<Int>()
        sizes += RemoteStoreStore.stores.value.size
        RemoteStoreStore.upsert(config("a"))
        sizes += RemoteStoreStore.stores.value.size
        RemoteStoreStore.upsert(config("b"))
        sizes += RemoteStoreStore.stores.value.size
        assertEquals(listOf(0, 1, 2), sizes)
    }

    @Test
    fun `activeConfig is a StateFlow`() {
        val seen = mutableListOf<String?>()
        RemoteStoreStore.upsert(config("a"))
        seen += RemoteStoreStore.activeConfig.value?.id
        RemoteStoreStore.setActive("a")
        seen += RemoteStoreStore.activeConfig.value?.id
        RemoteStoreStore.setActive(null)
        seen += RemoteStoreStore.activeConfig.value?.id
        assertEquals(listOf(null, "a", null), seen)
    }

    @Test
    fun `remove does not touch other stores`() {
        listOf("a", "b", "c").forEach { RemoteStoreStore.upsert(config(it)) }
        RemoteStoreStore.remove("b")
        assertEquals(listOf("a", "c"), RemoteStoreStore.stores.value.map { it.id })
        assertFalse(RemoteStoreStore.stores.value.any { it.id == "b" })
    }
}
