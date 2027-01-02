package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

/**
 * [SecureCredentialStore] 的加密核心测试（用户规格表：*「保存到 Keychain/Keystore，
 * **别放明文 config**」*）。
 *
 * ## JVM 单测怎么测 AndroidKeyStore
 *
 * 测不了 —— `AndroidKeyStore` 是系统 provider，JVM 里没有。因此实现被拆成
 * **加解密核心**（`CipherCore`，只依赖 `javax.crypto`）与 **密钥来源**
 * （`KeyProvider`：真机走 AndroidKeyStore，单测走固定密钥）。
 * 于是 AES-GCM 的往返、IV 随机性、篡改检测、密文损坏的容错**全部能真实跑**。
 *
 * 这些不是"形式上的覆盖率"：GCM 的实现错误会**静默**发生 ——
 * 密文看起来是 base64、解密也不报错，但拿到的是错的内容（或者更糟：
 * IV 重用，那在 GCM 下等于泄漏明文异或）。所以这几条断言必须存在。
 */
class SecureCredentialStoreTest {

    private fun core() = SecureCredentialStore.CipherCore(
        SecureCredentialStore.StaticKeyProvider(
            // AES 只接受 16/24/32 字节的密钥，所以这里刻意写成恰好 32 字节。
            SecretKeySpec("0123456789abcdef0123456789abcdef".toByteArray(), "AES"),
        ),
    )

    // ─────────────────────── 往返 ───────────────────────

    @Test
    fun `round trip preserves every credential field`() {
        val credentials = RemoteCredentials(
            password = "p@ss&word=1",
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----",
            passphrase = "pass phrase",
            secretKey = "secret/with+chars",
            sessionToken = "FwoGZXIvYXdzE...",
            bearerToken = "eyJhbGciOi...",
            jumpPassword = "jump-pass",
        )
        val core = core()
        val payload = core.encrypt(credentials.encode())
        val decoded = RemoteCredentials.decode(core.decrypt(payload))
        assertEquals(credentials, decoded)
    }

    @Test
    fun `payload contains no plaintext`() {
        val core = core()
        val payload = core.encrypt(RemoteCredentials(password = "SUPER-SECRET-PASSWORD").encode())
        assertFalse("密文里不能出现明文密码", payload.contains("SUPER-SECRET-PASSWORD"))
        assertFalse("也不能出现百分号编码后的形态", payload.contains("SUPER%2DSECRET"))
        // base64 里能出现任意字母，所以只断言"能解回来"。
        assertTrue(RemoteCredentials.decode(core.decrypt(payload)).password == "SUPER-SECRET-PASSWORD")
    }

    @Test
    fun `same plaintext encrypts to different ciphertext every time`() {
        // GCM 的 IV 必须每次唯一。如果两条密文相同，说明 IV 被固定了 ——
        // 那在 GCM 下是灾难性的（能恢复明文异或）。
        val core = core()
        val first = core.encrypt(RemoteCredentials(password = "same").encode())
        val second = core.encrypt(RemoteCredentials(password = "same").encode())
        assertNotEquals(first, second)
        // 但都能正确解出来。
        assertEquals("same", RemoteCredentials.decode(core.decrypt(first)).password)
        assertEquals("same", RemoteCredentials.decode(core.decrypt(second)).password)
    }

    @Test
    fun `iv length is included in the payload`() {
        val core = core()
        val payload = core.encrypt("x")
        val raw = Base64.getDecoder().decode(payload)
        assertTrue(
            "IV(12) + 密文 + tag(16) 至少 12+16+1 字节，实际 ${raw.size}",
            raw.size >= SecureCredentialStore.CipherCore.IV_LENGTH + 16 + 1,
        )
    }

    // ─────────────────────── 篡改 / 损坏 ───────────────────────

    @Test
    fun `tampered ciphertext is rejected instead of silently returning garbage`() {
        // GCM 是 AEAD：改一个字节就必须解密失败，而不是"解出来一堆乱码"。
        val core = core()
        val payload = core.encrypt(RemoteCredentials(password = "real").encode())
        val raw = Base64.getDecoder().decode(payload)
        // 翻转密文中间的一个 bit（跳过 IV）。
        raw[SecureCredentialStore.CipherCore.IV_LENGTH + 2] =
            (raw[SecureCredentialStore.CipherCore.IV_LENGTH + 2].toInt() xor 0x01).toByte()
        val tampered = Base64.getEncoder().encodeToString(raw)
        assertThrows(Exception::class.java) { core.decrypt(tampered) }
    }

    @Test
    fun `truncated payload is rejected`() {
        val core = core()
        assertThrows(Exception::class.java) { core.decrypt(Base64.getEncoder().encodeToString(ByteArray(4))) }
    }

    @Test
    fun `non base64 payload is rejected`() {
        assertThrows(Exception::class.java) { core().decrypt("not-base64!!!") }
    }

    @Test
    fun `wrong key fails to decrypt`() {
        val first = core()
        val payload = first.encrypt(RemoteCredentials(password = "x").encode())
        val other = SecureCredentialStore.CipherCore(
            SecureCredentialStore.StaticKeyProvider(
                SecretKeySpec("fedcba9876543210fedcba9876543210".toByteArray(), "AES"),
            ),
        )
        assertThrows(Exception::class.java) { other.decrypt(payload) }
    }

    // ─────────────────────── 存储层（假 prefs） ───────────────────────

    @Test
    fun `store round trips through a fake prefs and never writes plaintext`() {
        val prefs = FakePrefs()
        SecureCredentialStore.installForTest(prefs, core())

        val credentials = RemoteCredentials(password = "hunter2", secretKey = "sk")
        assertTrue(SecureCredentialStore.save("cred-1", credentials))
        // 存档里不能有明文。
        val raw = SecureCredentialStore.rawForTest("cred-1")
        assertTrue("必须有密文", raw != null && raw.isNotEmpty())
        assertFalse("存档里不能出现明文密码", raw!!.contains("hunter2"))
        // ⚠️ 这里**不能**用 `secretKey = "sk"` 那个两字母的值去断言"不含明文"：
        // Base64 密文里出现任意两字母组合是**必然事件**（同一文件 55 行那条
        // `payload contains no plaintext` 已经写明"base64 里能出现任意字母"）。
        // 1.7.2 曾因此误报过一次"凭证明文泄漏"，实际是判据过窄：
        // 两字母子串在 ~100 字符的 Base64 里出现的概率约为 1-(1-1/4096)^99 ≈ 2.4%。
        // 于是这条测试**每跑 40 次会随机红一次**，而且红的时候看起来像严重安全漏洞。
        //
        // 正确判据：用一个**足够长、可识别**的 secret 值去查（长度 >= 8 时随机命中率
        // 可忽略），并且加密的是同一个字段。
        val identifiable = "SECRET-KEY-9f3a"
        SecureCredentialStore.save("cred-2", RemoteCredentials(secretKey = identifiable))
        val raw2 = SecureCredentialStore.rawForTest("cred-2")
        assertTrue("必须有密文", raw2 != null && raw2.isNotEmpty())
        assertFalse("存档里不能出现明文 secretKey", raw2!!.contains(identifiable))
        assertEquals(identifiable, SecureCredentialStore.load("cred-2")!!.secretKey)

        assertEquals(credentials, SecureCredentialStore.load("cred-1"))
    }

    @Test
    fun `saving an empty credential removes the entry`() {
        val prefs = FakePrefs()
        SecureCredentialStore.installForTest(prefs, core())
        SecureCredentialStore.save("cred-1", RemoteCredentials(password = "x"))
        assertTrue(SecureCredentialStore.save("cred-1", RemoteCredentials()))
        assertNull("全空 = 删除，不能留一条空密文", SecureCredentialStore.load("cred-1"))
    }

    @Test
    fun `load of missing ref returns null`() {
        SecureCredentialStore.installForTest(FakePrefs(), core())
        assertNull(SecureCredentialStore.load("nope"))
        assertNull(SecureCredentialStore.load(null))
        assertNull(SecureCredentialStore.load(""))
    }

    @Test
    fun `corrupted stored payload is cleared so the user can retype`() {
        val prefs = FakePrefs()
        SecureCredentialStore.installForTest(prefs, core())
        prefs.edit().putString(SecureCredentialStore.KEY_PREFIX + "cred-x", "garbage").apply()
        assertNull("解不开就当没有（并清掉）", SecureCredentialStore.load("cred-x"))
        assertTrue("坏条目必须被清掉，否则每次启动都重复失败", SecureCredentialStore.rawForTest("cred-x") == null)
    }

    @Test
    fun `store is unavailable without install`() {
        SecureCredentialStore.installForTest(null, null)
        assertFalse(SecureCredentialStore.isAvailable)
        assertFalse("没有 Keystore 时保存必须安全失败（返回 false，不抛）", SecureCredentialStore.save("x", RemoteCredentials(password = "y")))
        assertNull(SecureCredentialStore.load("x"))
    }

    // ─────────────────────── 凭证 enc/dec 本身 ───────────────────────

    @Test
    fun `credentials encode escapes separators`() {
        val credentials = RemoteCredentials(password = "a&b=c\nd", privateKey = "line1\nline2")
        val encoded = credentials.encode()
        assertTrue("值里的 & 必须编码", "a%26b%3Dc%0Ad" in encoded || !encoded.contains("a&b=c"))
        assertEquals(credentials, RemoteCredentials.decode(encoded))
    }

    @Test
    fun `credentials decode tolerates unknown and missing keys`() {
        val decoded = RemoteCredentials.decode("p=x&junk&future=y")
        assertEquals("x", decoded.password)
        assertEquals("", decoded.secretKey)
        assertEquals(RemoteCredentials(), RemoteCredentials.decode(""))
    }

    @Test
    fun `state reports which secrets exist and redacted hides them`() {
        val credentials = RemoteCredentials(password = "p", secretKey = "s")
        val state = credentials.state()
        assertTrue(state.hasPassword)
        assertTrue(state.hasSecretKey)
        assertFalse(state.hasPrivateKey)
        assertTrue(state.summary().contains("密码"))

        val redacted = credentials.redacted()
        assertEquals("***", redacted.password)
        assertEquals("***", redacted.secretKey)
        assertEquals("", redacted.privateKey)
    }

    @Test
    fun `merge keeps existing secrets when only one is edited`() {
        // 编辑时"只改密码"是最常见的路径：不能把已保存的私钥覆盖成空。
        val saved = RemoteCredentials(privateKey = "KEY", passphrase = "PP")
        val edited = RemoteCredentials(password = "new")
        val merged = saved.merge(edited)
        assertEquals("KEY", merged.privateKey)
        assertEquals("PP", merged.passphrase)
        assertEquals("new", merged.password)
    }

    @Test
    fun `credential ref is opaque and uuid based`() {
        val first = CredentialRef.newRef()
        val second = CredentialRef.newRef()
        assertTrue(first.startsWith("cred-"))
        assertNotEquals(first, second)
        assertTrue(CredentialRef.isValid(first))
        assertFalse(CredentialRef.isValid(""))
        assertFalse(CredentialRef.isValid(null))
    }
}

/**
 * 极简 `SharedPreferences` 假实现（只覆盖凭证存储用到的四个方法）。
 *
 * 为什么不复用 `RemoteStoreStoreTest` 里的那个：那是 `internal` 的、并且它的
 * 编辑语义（每次 `edit()` 返回新 editor）与凭证存储的用法不完全一致。
 * 这里要的是**最小可验证**实现，而不是再造一个 SharedPreferences。
 */
internal class FakePrefs : android.content.SharedPreferences {

    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String?, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? MutableSet<String>) ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = values.containsKey(key)

    override fun edit(): android.content.SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class Editor : android.content.SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }

        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
            pending[key!!] = values?.toMutableSet()
        }

        override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }

        override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }

        override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }

        override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }

        override fun remove(key: String?) = apply { removals += key!! }

        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) values.clear()
            removals.forEach { values.remove(it) }
            pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
        }
    }
}
