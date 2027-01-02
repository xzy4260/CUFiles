package com.cufiles.data.remote

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.cufiles.data.PrivilegeLog
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 凭证的加密存储（**1.6.0 还掉"明文存密码"这笔技术债**）。
 *
 * ## 用户规格表要求
 *
 * *「用户名/密码 —— **保存到 Keychain/Keystore，别放明文 config**」*
 * 1.5.0 是把 `password` / `privateKey` / `secretKey` 直接写进
 * `SharedPreferences`（`RemoteStoreStore` 的注释里如实标了这笔债）。
 *
 * ## 为什么不用 `EncryptedSharedPreferences`
 *
 * `androidx.security:security-crypto` 已被弃用，直接使用 Android Keystore 和 JCA。
 *
 * 因此这里自己封装 —— 但**不是**"自己发明密码学"：
 *
 * | 层 | 用什么 | 谁保证强度 |
 * |---|---|---|
 * | 密钥 | `AndroidKeyStore` 里的 AES-256 密钥（`setUserAuthenticationRequired(false)`、`setRandomizedEncryptionRequired(true)`） | 系统 keystore 守护进程（硬件级 TEE / StrongBox 可用时自动用） |
 * | 模式 | AES/GCM/NoPadding，96-bit 随机 IV，128-bit tag | JCA 实现 |
 * | 落盘 | Base64(IV ‖ ciphertext‖tag)，按 credentialRef 作为键存进独立 prefs 文件 | 我们自己 |
 *
 * 密钥**不可导出**（`KeyStore.getKey` 在 AndroidKeyStore 里返回的是不透明句柄），
 * 所以即使有人拿到 prefs 文件与数据库，解密也必须在这台设备、以本应用 uid 运行。
 *
 * ## 密钥失效的可恢复性（这是自己封装最容易漏的一条）
 *
 * Android 的坑：**用户改锁屏密码 / 恢复出厂 / 系统升级 KeyStore 损坏**都会让
 * keystore 条目不可用（`KeyPermanentlyInvalidatedException` 或 `UnrecoverableKeyException`）。
 * 若直接抛，用户会看到"所有网络存储都打不开"且没有任何解释。
 *
 * 本实现的处理：**读失败一律当作"这条凭证没了"**，返回 `null` + 打一条 WARN，
 * 界面据此显示"凭证已失效，请重新输入密码"。绝不静默把空密码拿去登录
 * （那会变成"认证失败"，用户会去怀疑密码本身）。
 *
 * ## 单测怎么办（JVM 里没有 AndroidKeyStore）
 *
 * 加解密逻辑抽在 [CipherCore] 里，它的密钥来源是一个 `SecretKey` ——
 * 单测用 `SecretKeySpec` 直接给一把固定密钥，于是**AES-GCM 的往返、
 * IV 随机性、篡改检测、损坏密文的容错**全部能在 JVM 里真实跑。
 * Provider 层（[AndroidKeystoreProvider]）是薄薄一层，只在真机上执行。
 */
object SecureCredentialStore {

    /** 凭证存档文件名（与配置存档分开：配置可以备份，凭证不该跟着走）。 */
    const val PREFS_NAME = "cufiles_remote_credentials"

    /** 键前缀（后接 credentialRef）。 */
    const val KEY_PREFIX = "cred_"

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var core: CipherCore? = null

    /**
     * 安装（`App.onCreate` 与 `RemoteStoreStore.install` 一起调）。
     *
     * 任何失败都退化成"没有凭证存储"：读写都返回 `null` / 静默失败，
     * 而不是让应用起不来。用户会在界面上看到"凭证未保存"。
     */
    fun install(context: Context) {
        if (core != null) return
        val app = try {
            context.applicationContext
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "取 applicationContext 失败，本轮不启用凭证加密存储", t)
            return
        }
        val store = try {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "打开凭证存档失败", t)
            return
        }
        prefs = store
        core = try {
            CipherCore(AndroidKeystoreProvider())
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "初始化 Keystore 主密钥失败，凭证将无法保存", t)
            null
        }
    }

    /** 是否可用（安装成功且密钥可用）。 */
    val isAvailable: Boolean get() = prefs != null && core != null

    /**
     * 保存一份凭证。
     *
     * @param ref [CredentialRef.newRef] 或已有的 ref（编辑时覆盖）。
     * @param credentials 凭证。
     * @return 是否成功。失败时**不抛**（调用方据此提示"凭证未能保存"）。
     */
    @Synchronized
    internal fun replace(ref: String, expected: RemoteCredentials, updated: RemoteCredentials): Boolean =
        load(ref) == expected && save(ref, updated)

    @Synchronized
    fun save(ref: String, credentials: RemoteCredentials): Boolean {
        val store = prefs ?: return false
        val encryption = core ?: return false
        if (credentials.isEmpty) {
            // 全空 = 清掉，别留一条空密文（否则 UI 会显示"已保存：密码"）。
            return remove(ref)
        }
        val payload = try {
            encryption.encrypt(credentials.encode())
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "加密凭证失败（ref=$ref）", t)
            return false
        }
        return try {
            store.edit().putString(KEY_PREFIX + ref, payload).apply()
            true
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "写入凭证存档失败（ref=$ref）", t)
            false
        }
    }

    /**
     * 读取一份凭证。
     *
     * @return `null` 表示**没有**这条凭证（从未保存 / 密钥失效被清理 / 密文损坏）。
     *   调用方应据此提示用户重新输入，而不是拿空密码去登录。
     */
    fun load(ref: String?): RemoteCredentials? {
        if (ref.isNullOrBlank()) return null
        val store = prefs ?: return null
        val encryption = core ?: return null
        val payload = try {
            store.getString(KEY_PREFIX + ref, null)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "读取凭证存档失败（ref=$ref）", t)
            return null
        } ?: return null
        return try {
            RemoteCredentials.decode(encryption.decrypt(payload))
        } catch (t: Throwable) {
            // 密钥失效 / 密文被改坏：**清掉**这条，让用户可以重新输入。
            PrivilegeLog.warn(TAG, "解密凭证失败（ref=$ref，可能是 Keystore 密钥已失效）", t)
            remove(ref)
            null
        }
    }

    /** 删除一份凭证。 */
    @Synchronized
    fun remove(ref: String?): Boolean {
        if (ref.isNullOrBlank()) return true
        val store = prefs ?: return true
        return try {
            store.edit().remove(KEY_PREFIX + ref).apply()
            true
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "删除凭证失败（ref=$ref）", t)
            false
        }
    }

    /** 清空全部凭证（「清除全部网络存储」用）。 */
    fun clear() {
        try {
            prefs?.edit()?.clear()?.apply()
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "清空凭证存档失败", t)
        }
    }

    /** 测试用：注入一个假 prefs + 一把固定密钥（JVM 单测里 android.jar 是桩）。 */
    internal fun installForTest(store: SharedPreferences?, core: CipherCore?) {
        prefs = store
        this.core = core
    }

    /** 测试用：只看加密后落了什么（断言"存档里没有明文"）。 */
    internal fun rawForTest(ref: String): String? = try {
        prefs?.getString(KEY_PREFIX + ref, null)
    } catch (_: Throwable) {
        null
    }

    /**
     * 一份凭证的加密实现（与 Provider 无关，因此可单测）。
     *
     * 格式：`Base64(IV[12] ‖ ciphertext ‖ tag[16])`。
     *
     * 为什么把 IV 拼在密文前面而不是分开存：GCM 的 IV 必须**每次唯一**，
     * 而"存一个 IV 字段 + 存一个密文字段"的两处写法很容易在某个分支上漏更新
     * 其中之一，造成 IV 重用 —— 那对 GCM 是**灾难性**的（能恢复出明文异或）。
     * 拼在一起，IV 与密文天然同生共死。
     */
    internal class CipherCore(private val provider: KeyProvider) {

        fun encrypt(plaintext: String): String {
            val key = provider.key()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // 两条初始化路径，必须都在：
            // - **AndroidKeyStore** 在 `setRandomizedEncryptionRequired(true)` 时
            //   **禁止**调用方给 IV（给了就抛 InvalidAlgorithmParameterException），
            //   只能 `init(mode, key)` 让系统生成；
            // - **普通 JCA provider**（单测里的 SunJCE）虽然也接受无 IV 的 init，
            //   但部分实现（个别 OEM ROM）要求显式 IV，因此失败时退回自带随机 IV。
            val iv = try {
                cipher.init(Cipher.ENCRYPT_MODE, key)
                cipher.iv
            } catch (t: Throwable) {
                val generated = randomIv()
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, generated))
                generated
            }
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            return Base64.getEncoder().encodeToString(combined)
        }

        /**
         * 解密的**唯一**入口。
         *
         * `tagBits` 与 `ivLength` 可注入，只是为了单测能验证"非标准 IV 长度
         * 也要拒绝"这类边界；生产调用点一个参数都不传。
         */
        fun decrypt(payload: String, ivLength: Int = IV_LENGTH, tagBits: Int = TAG_BITS): String {
            require(ivLength in 8..IV_LENGTH) { "IV 长度必须 <= $IV_LENGTH" }
            val combined = Base64.getDecoder().decode(payload)
            if (combined.size <= ivLength) {
                throw IllegalArgumentException("密文长度不足（${combined.size} 字节）")
            }
            val iv = combined.copyOfRange(0, ivLength)
            val ciphertext = combined.copyOfRange(ivLength, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, provider.key(), GCMParameterSpec(tagBits, iv))
            return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }

        companion object {
            /** AES/GCM：JCA 标准名字，Android 与 JVM 都支持。 */
            const val TRANSFORMATION = "AES/GCM/NoPadding"

            /** GCM 标准 IV 长度 12 字节（96 bit）。 */
            const val IV_LENGTH = 12

            /** GCM tag 长度 128 bit。 */
            const val TAG_BITS = 128

            /** 单测用：一把固定的 256-bit 密钥（带默认 seed 方便直接调）。 */
            @Suppress("unused")
            internal fun testKey(seed: ByteArray = ByteArray(32) { (it + 1).toByte() }): SecretKey =
                SecretKeySpec(seed, "AES")
        }
    }

    /** 密钥来源的抽象（真机走 AndroidKeyStore，单测走 [StaticKeyProvider]）。 */
    internal interface KeyProvider {
        fun key(): SecretKey
    }

    /** 固定密钥（**只在单测里用**）。 */
    internal class StaticKeyProvider(private val secretKey: SecretKey) : KeyProvider {
        override fun key(): SecretKey = secretKey
    }

    /**
     * 真机实现：`AndroidKeyStore` 里的 AES-256 GCM 密钥。
     *
     * 几条刻意的参数：
     * - `setKeySize(256)`：AES-256。少许老设备不支持 256 时退回 128（见 [createKey]）。
     * - `setBlockModes(GCM)` + `setEncryptionPaddings(NONE)`：GCM 是 AEAD，不需要 padding。
     * - `setRandomizedEncryptionRequired(true)`：**默认值，显式写出来**。它保证
     *   任何一次加密都用新 IV —— 这是 GCM 的安全底线，不能让某次重构"顺手"关掉。
     * - `setUserAuthenticationRequired(false)`：不要求每次读凭证都过指纹。
     *   要求的话，后台连接（用户不在界面上）会直接失败 —— 那是可用性灾难。
     */
    internal class AndroidKeystoreProvider : KeyProvider {

        override fun key(): SecretKey {
            val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
            (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
            return createKey(keySize = 256).let { generated ->
                val reloaded = KeyStore.getInstance(PROVIDER).apply { load(null) }
                (reloaded.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                    ?: generated
            }
        }

        private fun createKey(keySize: Int): SecretKey = try {
            generate(keySize)
        } catch (t: Throwable) {
            // 少数老设备的 provider 不支持 256：退回 128（仍然是 GCM，强度足够家用）。
            if (keySize == 256) {
                PrivilegeLog.warn(TAG, "生成 AES-256 密钥失败，退回 AES-128", t)
                generate(128)
            } else {
                throw t
            }
        }

        private fun generate(keySize: Int): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(keySize)
                    .setRandomizedEncryptionRequired(true)
                    .setUserAuthenticationRequired(false)
                    .build(),
            )
            return generator.generateKey()
        }

        companion object {
            /** AndroidKeyStore 的 provider 名（`"AndroidKeyStore"`，不是文件系统 keystore）。 */
            const val PROVIDER = "AndroidKeyStore"

            /** 主密钥别名（固定：改了等于让所有已保存的凭证失效）。 */
            const val KEY_ALIAS = "cufiles_remote_credentials_master"
        }
    }

    /**
     * 生成一个随机 IV（只在**非** AndroidKeyStore 的 provider 下需要；
     * 保留它是为了单测能构造"IV 每次不同"的断言）。
     */
    internal fun randomIv(): ByteArray = ByteArray(CipherCore.IV_LENGTH).also { SecureRandom().nextBytes(it) }

    private const val TAG = "SecureCredential"
}
