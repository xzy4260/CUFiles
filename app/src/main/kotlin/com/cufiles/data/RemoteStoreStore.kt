package com.cufiles.data

import android.content.Context
import android.content.SharedPreferences
import com.cufiles.data.remote.CredentialRef
import com.cufiles.data.remote.CredentialState
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.SecureCredentialStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * 已保存的网络存储列表（用户第 10 条的持久化层，1.6.0 把凭证从明文改成 Keystore）。
 *
 * ## 存档格式：**字符串集合**，每条是一行 `key=value&…`
 *
 * 三个候选方案：
 *
 * | 方案 | 问题 |
 * |---|---|
 * | 一条 JSON 数组 | 任一条损坏就整组解析失败，用户的**所有**网络存储一起消失 |
 * | 多个键（`store_<id>`） | 要额外维护一个 id 索引，索引与数据不同步时会出现"幽灵条目" |
 * | **字符串集合，每条一行记录**（本方案） | 单条损坏只丢那一条；`getStringSet` 天然是列表 |
 *
 * `SharedPreferences.getStringSet` 返回的集合**不能直接改**，因此每次写都是
 * 「复制 → 改 → `putStringSet`」。
 *
 * ## 1.6.0：凭证**不再**落在这里
 *
 * 1.5.0 的注释写着"凭证是明文，这是本轮明确的技术债"。1.6.0 用户规格表把这条
 * 单独点出来（*「保存到 Keychain/Keystore，别放明文 config」*），所以：
 *
 * - 新存档**只**写 `credentialRef`（一个随机 ref）+ `cred.xxx=true/false`（只有布尔）；
 * - 真正的密文在 [SecureCredentialStore]（AES-GCM，密钥在 AndroidKeyStore）；
 * - **老存档迁移**：`install()` 会把 1.5.0 记录里的
 *   `password` / `privateKey` / `privateKeyPassphrase` / `secretKey` 读出来
 *   写进 Keystore，然后把整条记录**重写**成新格式（明文随之消失）。
 *   迁移失败也不会丢配置：配置照常加载，只是那一条会显示"凭证需重新输入"。
 *
 * ## 排序：按插入顺序
 *
 * 网络分组的显示顺序 = 用户添加的顺序。顺序单独存一个 `order` 键
 * （`getStringSet` 不保证顺序）。
 */
object RemoteStoreStore {

    /** 存档文件名（与设置 / 授权存档分开）。 */
    const val PREFS_NAME = "cufiles_remote_stores"

    /** 已保存配置的键（`StringSet`，每条一行记录）。 */
    const val KEY_STORES = "stores"

    /** 显示顺序（`String`，逗号分隔的 id 列表）。 */
    const val KEY_ORDER = "order"

    /** 当前激活的网络存储 id（`String`）。 */
    const val KEY_ACTIVE = "active_id"

    /**
     * 迁移标记（`Boolean`）。
     *
     * 为什么需要它：迁移的判据是"记录里是否还有明文凭证键"。如果某次迁移**部分**
     * 成功（配置写回了、但 Keystore 那一步失败），下一条记录再迁移时我们仍要
     * 知道"整体迁移跑过没有"。有这个标记就能保证迁移**只尝试一遍**，
     * 不会在每次启动时反复重试一个注定失败的 Keystore 写。
     */
    const val KEY_CREDENTIAL_MIGRATED = "credentials_migrated_v2"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _stores = MutableStateFlow<List<RemoteConfig>>(emptyList())

    private val _activeConfig = MutableStateFlow<RemoteConfig?>(null)

    /** 已保存的网络存储（按添加顺序）。侧栏的「网络」分组直接收集它。 */
    val stores: StateFlow<List<RemoteConfig>> = _stores.asStateFlow()

    /** 当前激活的网络存储；`null` 表示两栏都在本地通道上。 */
    val activeConfig: StateFlow<RemoteConfig?> = _activeConfig.asStateFlow()

    /**
     * 载入存档。**幂等**：重复调用只重新读一次盘。
     *
     * 顺序很重要：先读配置 → 迁移明文凭证 → 再暴露列表。反过来会让界面
     * 先看到"密码没保存"的一帧，然后再变。
     */
    fun install(context: Context) {
        val store = try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "打开网络存储存档失败，本次运行不加载已保存的存储", t)
            null
        }
        prefs = store ?: return
        migrateLegacyCredentials(store)
        val loaded = readRaw(store)
        _stores.value = loaded
        val savedActive = store.getString(KEY_ACTIVE, null)
        _activeConfig.value = loaded.firstOrNull { it.id == savedActive }
    }

    /** 按 id 取一条配置。 */
    fun get(id: String): RemoteConfig? = _stores.value.firstOrNull { it.id == id }

    /**
     * 新增或更新一条配置（**按 [RemoteConfig.id] 覆盖**）。
     *
     * 写路径唯一：新增与编辑都走它。注意它**不**碰凭证 —— 凭证由调用方
     * （表单 / 设置页）经 [SecureCredentialStore] 先写，再把 ref 放进 config。
     */
    fun upsert(config: RemoteConfig) {
        val current = _stores.value
        val index = current.indexOfFirst { it.id == config.id }
        val updated = if (index >= 0) {
            // 保持原位置（编辑不该把条目挪到列表末尾）。
            current.toMutableList().apply { this[index] = config }
        } else {
            current + config
        }
        _stores.value = updated
        persist(updated)
        if (_activeConfig.value?.id == config.id) {
            _activeConfig.value = config
        }
    }

    /** 删除一条配置，**同时清掉它的凭证**（否则密文会变成孤儿）。 */
    fun remove(id: String) {
        val target = get(id)
        val updated = _stores.value.filterNot { it.id == id }
        _stores.value = updated
        persist(updated)
        SecureCredentialStore.remove(target?.credentialRef)
        if (_activeConfig.value?.id == id) {
            _activeConfig.value = null
            prefs?.edit()?.remove(KEY_ACTIVE)?.apply()
        }
    }

    /** 设为当前激活的网络存储（`null` = 取消激活，回到本地）。 */
    fun setActive(id: String?) {
        val target = id?.let { get(it) }
        _activeConfig.value = target
        if (target == null) {
            prefs?.edit()?.remove(KEY_ACTIVE)?.apply()
        } else {
            prefs?.edit()?.putString(KEY_ACTIVE, target.id)?.apply()
        }
    }

    /** 生成一个新的配置 id。 */
    fun newId(): String = UUID.randomUUID().toString()

    /** 清空内存态与存档；**同时清空全部凭证**。 */
    fun reset() {
        _stores.value = emptyList()
        _activeConfig.value = null
        prefs?.edit()?.clear()?.apply()
        SecureCredentialStore.clear()
    }

    /** 该配置的凭证（从 Keystore 读；`null` = 没存过 / 密钥失效）。 */
    fun credentialsOf(config: RemoteConfig): RemoteCredentials? =
        SecureCredentialStore.load(config.credentialRef)

    /**
     * 保存一条配置的凭证，并把 ref / 状态写回配置本身。
     *
     * 这是表单"保存"按钮的**唯一**落盘路径，顺序刻意是：
     * 1. 加密写凭证（失败则整条保存失败 —— 半保存的配置比没保存更糟）；
     * 2. 写 config（带 ref + 状态）。
     *
     * @return 已写入 [stores] 的配置；凭证写失败时返回 `null`（调用方提示用户）。
     */
    fun upsertWithCredentials(config: RemoteConfig, credentials: RemoteCredentials, replace: Boolean = false): RemoteConfig? {
        val existing = get(config.id)
        val ref = config.credentialRef
            ?: existing?.credentialRef
            ?: CredentialRef.newRef()
        // 编辑时"只改密码"的场景：把已保存的其它凭证合并回来，
        // 否则用户只填了密码就会把私钥覆盖成空。
        val saved = SecureCredentialStore.load(ref) ?: RemoteCredentials()
        val merged = if (replace) credentials else saved.merge(credentials)
        val ok = if (merged.isEmpty) {
            SecureCredentialStore.remove(ref)
            true
        } else {
            SecureCredentialStore.save(ref, merged)
        }
        if (!ok) {
            PrivilegeLog.warn(TAG, "凭证未能写入安全存储，取消保存：${config.redacted().displayName}")
            return null
        }
        val persisted = config.withCredential(ref, merged.state())
        upsert(persisted)
        return persisted
    }

    /** 只清内存态，**不动存档**（单测模拟「进程重启」用）。 */
    internal fun clearMemoryForTest() {
        _stores.value = emptyList()
        _activeConfig.value = null
    }

    /** 仅供测试：注入一个假的 `SharedPreferences`（JVM 单测里 android.jar 是桩）。 */
    internal fun setPrefsForTest(replacement: SharedPreferences?) {
        prefs = replacement
    }

    /** 仅供测试：从注入的 prefs 重新载入。 */
    internal fun installForTest(store: SharedPreferences) {
        prefs = store
        migrateLegacyCredentials(store)
        val loaded = readRaw(store)
        _stores.value = loaded
        val savedActive = try {
            store.getString(KEY_ACTIVE, null)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "激活项存档类型不符，忽略", t)
            null
        }
        _activeConfig.value = loaded.firstOrNull { it.id == savedActive }
    }

    /** 仅供测试：迁移是否已跑过。 */
    internal fun migrationCompletedForTest(): Boolean =
        runCatching { prefs?.getBoolean(KEY_CREDENTIAL_MIGRATED, false) ?: false }.getOrDefault(false)

    // ---------------- 迁移 ----------------

    /**
     * 把 1.5.0 的**明文凭证**搬进 Keystore，并把记录重写成新格式。
     *
     * ## 为什么逐条搬、每条搬完就落盘
     *
     * 如果先收集全部再一次性写，中途进程被杀就会"部分记录已迁移、部分没有"，
     * 而**下一次启动时那些没迁移的记录仍然能被识别**（判据是明文键存在），
     * 所以逐条写是幂等的、可中断续跑的。
     *
     * ## 为什么失败也要重写记录
     *
     * Keystore 不可用（老设备 / 系统异常）时，凭证搬不过去。此时**仍然**
     * 把记录重写成新格式 —— 但 `credentialState` 全为 false，界面会显示
     * "凭证需重新输入"。这比"永远留着明文，并且每次启动都重试"好：
     * 后者意味着明文永久留在磁盘上，而本次改动的目的正是把它清掉。
     */
    private fun migrateLegacyCredentials(store: SharedPreferences) {
        val alreadyDone = runCatching { store.getBoolean(KEY_CREDENTIAL_MIGRATED, false) }.getOrDefault(false)
        if (alreadyDone) return
        val rawSet = try {
            store.getStringSet(KEY_STORES, null)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "迁移时读取存档失败，跳过凭证迁移", t)
            return
        } ?: run {
            runCatching { store.edit().putBoolean(KEY_CREDENTIAL_MIGRATED, true).apply() }
            return
        }
        var migratedCount = 0
        val rewritten = rawSet.map { line ->
            if (!RemoteConfig.hasLegacyCredentials(line)) return@map line
            val config = RemoteConfig.decode(line) ?: return@map line
            val legacy = RemoteConfig.legacyCredentialsFrom(line)
            if (legacy == null) return@map line
            val ref = config.credentialRef ?: CredentialRef.newRef()
            val ok = SecureCredentialStore.save(ref, legacy)
            if (!ok) {
                PrivilegeLog.warn(TAG, "旧凭证无法写入安全存储（Keystore 不可用？），明文将被清除")
            }
            migratedCount++
            val migrated = config.withCredential(
                if (ok) ref else null,
                if (ok) legacy.state() else CredentialState(),
            )
            migrated.encode()
        }
        runCatching {
            store.edit()
                .putStringSet(KEY_STORES, rewritten.toSet())
                .putBoolean(KEY_CREDENTIAL_MIGRATED, true)
                .apply()
        }
        if (migratedCount > 0) {
            PrivilegeLog.debug(TAG, "已把 $migratedCount 条旧配置的明文凭证迁入 Keystore 并重写存档")
        }
    }

    // ---------------- 内部 ----------------

    /**
     * 从存档读全部配置，**按 `order` 排序**。
     *
     * 坏记录（解析失败 / 没有 id）**静默丢弃**并留一条日志 ——
     * 一条坏记录绝不能让整个网络分组消失。
     */
    private fun readRaw(store: SharedPreferences): List<RemoteConfig> {
        val rawSet = try {
            store.getStringSet(KEY_STORES, null) ?: return emptyList()
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "网络存储存档类型不符，忽略", t)
            return emptyList()
        }
        val decoded = rawSet.toList().mapNotNull { line ->
            val config = RemoteConfig.decode(line)
            if (config == null) {
                PrivilegeLog.warn(TAG, "丢弃一条无法解析的网络存储记录（${line.take(40)}…）")
            }
            config
        }
        val order = try {
            store.getString(KEY_ORDER, null)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "网络存储顺序存档类型不符，按读取顺序显示", t)
            emptyList()
        }
        if (order.isEmpty()) return decoded
        val byId = decoded.associateBy { it.id }
        val ordered = order.mapNotNull { byId[it] }
        val rest = decoded.filterNot { it.id in order }
        return ordered + rest
    }

    /** 把整份列表写回存档（含顺序）。 */
    private fun persist(list: List<RemoteConfig>) {
        val store = prefs ?: return
        try {
            store.edit()
                .putStringSet(KEY_STORES, list.map { it.encode() }.toSet())
                .putString(KEY_ORDER, list.joinToString(",") { it.id })
                .apply()
        } catch (t: Throwable) {
            // 落盘失败只影响「重启后还在不在」，不影响本次使用。
            PrivilegeLog.warn(TAG, "写入网络存储存档失败", t)
        }
    }

    private const val TAG = "RemoteStore"
}
