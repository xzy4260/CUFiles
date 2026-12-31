package com.cufiles.data

import android.content.Context
import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 已完成的引导与各项授权历史独立存储。当前权限必须向系统或相应服务核实。 */
object GrantStateStore {

    /** 存档文件名（独立于 UI 偏好，清理时互不影响）。 */
    const val PREFS_NAME: String = "cufiles_grant_state"

    private const val SETUP_UID = "setup_uid"

    /** 0.1.107 及更早版本的单通道记录，仅用于升级迁移。 */
    const val KEY_METHOD: String = "active_method"

    /** 写入存档时本应用的 uid。 */
    const val KEY_UID: String = "active_method_uid"

    /** 写入时间（毫秒），仅用于诊断，不参与判定。 */
    const val KEY_AT: String = "active_method_at"

    // ── 0.1.65：授权健康度（曾授权 / 失效）──────────────────────────────────
    //
    // 用户要求：「每次进入 app 尝试一次已授权的授权器，若失效则提示；设置页授权
    // 对应区域显示『授权失效』，重新给授权按钮。」
    //
    // - `authorized_methods`：曾经明确授权成功的通道（下次进入 app 要尝试验证）；
    // - `invalid_methods`：曾授权但最近一次明确探测失效的通道（设置页显示「授权失效」）；
    // - `health_uid`：与 active_method 同口径的 uid 校验（重装后旧授权失效）。
    //
    // 只跟踪 UI 展示的三条通道（NATIVE / SHIZUKU / ROOT）；Dhizuku 不在 UI 里，
    // 不参与提示，避免对它弹一条用户无法处理的失效提示。
    const val KEY_AUTHORIZED: String = "authorized_methods"
    const val KEY_INVALID: String = "invalid_methods"
    const val KEY_HEALTH_UID: String = "health_uid"

    /** 参与启动健康检查与「授权失效」提示的通道（与设置页/授权页清单一致）。 */
    val TRACKED_METHODS: Set<GrantMethod> = setOf(
        GrantMethod.NATIVE,
        GrantMethod.SHIZUKU,
        GrantMethod.ROOT,
    )

    private val _authorized = MutableStateFlow<Set<GrantMethod>>(emptySet())

    /** 曾授权通道（进程内响应式镜像；真值在 SharedPreferences）。 */
    val authorizedMethods: StateFlow<Set<GrantMethod>> get() = _authorized

    private val _invalid = MutableStateFlow<Set<GrantMethod>>(emptySet())

    /** 当前处于「授权失效」的通道（设置页订阅它显示失效文案与重新授权按钮）。 */
    val invalidMethods: StateFlow<Set<GrantMethod>> get() = _invalid

    /** 一次健康度对账的结果。 */
    data class HealthUpdate(
        val authorized: Set<GrantMethod>,
        val invalid: Set<GrantMethod>,
        val newlyInvalid: Set<GrantMethod>,
    )

    /** 把存档里的名字集合解析成合法枚举（忽略损坏 / 未知名字）。 */
    fun parseMethodNames(raw: Set<String>?): Set<GrantMethod> =
        raw.orEmpty().mapNotNull { name ->
            GrantMethod.entries.firstOrNull { it.name == name }
        }.toSet()

    /**
     * 纯函数：按 uid 校验读取「曾授权 / 失效」集合。
     *
     * 与 [selectMethod] 同一条口径 —— 重装（uid 变）后旧授权对服务端已对不上，
     * 两个集合一并作废；失效集合必须是曾授权集合的子集。
     */
    fun selectHealth(
        authorizedNames: Set<String>?,
        invalidNames: Set<String>?,
        savedUid: Int,
        currentUid: Int,
    ): Pair<Set<GrantMethod>, Set<GrantMethod>> {
        if (savedUid <= 0 || savedUid != currentUid) {
            return emptySet<GrantMethod>() to emptySet()
        }
        val authorized = parseMethodNames(authorizedNames).intersect(TRACKED_METHODS)
        val invalid = parseMethodNames(invalidNames).intersect(authorized)
        return authorized to invalid
    }

    /**
     * 纯函数：把一次探测结果对账进健康度。
     *
     * 规则（对应 0.1.65 用户第 2 条）：
     * - `Available` → 记为曾授权，并清除失效标记（重新授权成功 / 权限恢复）；
     * - `NeedsRequest` / `Unavailable` → 若这条通道**曾授权过**，标记为失效
     *   （首次从未授权过不算失效）；`newlyInvalid` 只记录本次从有效转为失效的；
     * - `Connecting`（binder 尚在投递）→ 不是明确失效，保持原状态不变。
     */
    fun reconcileHealth(
        authorized: Set<GrantMethod>,
        invalid: Set<GrantMethod>,
        results: Map<GrantMethod, GrantAvailability>,
        tracked: Set<GrantMethod> = TRACKED_METHODS,
    ): HealthUpdate {
        var nextAuthorized = authorized.intersect(tracked)
        var nextInvalid = invalid.intersect(nextAuthorized)
        var newlyInvalid = emptySet<GrantMethod>()
        for ((method, availability) in results) {
            if (method !in tracked) continue
            when (availability) {
                is GrantAvailability.Available -> {
                    nextAuthorized = nextAuthorized + method
                    nextInvalid = nextInvalid - method
                }
                is GrantAvailability.NeedsRequest,
                is GrantAvailability.Unavailable -> {
                    if (method in nextAuthorized) {
                        if (method !in nextInvalid) newlyInvalid = newlyInvalid + method
                        nextInvalid = nextInvalid + method
                    }
                }
                is GrantAvailability.Connecting -> Unit
            }
        }
        return HealthUpdate(nextAuthorized, nextInvalid, newlyInvalid)
    }

    internal fun legacyMethod(
        methodName: String?,
        savedUid: Int,
        currentUid: Int,
        atMillis: Long = 0L,
    ): GrantMethod? {
        if (methodName.isNullOrBlank()) return null
        // uid 不一致 ⇒ 应用被重装（或换了用户 / 工作资料），旧授权在服务端已对不上。
        if (savedUid <= 0 || savedUid != currentUid) return null
        if (atMillis < 0L) return null
        return TRACKED_METHODS.firstOrNull { it.name == methodName }
    }

    fun hasCompletedSetup(context: Context): Boolean = runCatching {
        healthPrefs(context).getInt(SETUP_UID, -1) == android.os.Process.myUid()
    }.getOrDefault(false)

    fun completeSetup(context: Context) {
        healthPrefs(context).edit().putInt(SETUP_UID, android.os.Process.myUid()).apply()
    }
    // ── 0.1.65：健康度读写（Context 版本）──────────────────────────────────

    private fun healthPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 从存档载入健康度到进程内 StateFlow（[com.cufiles.App] 启动时调用一次）。 */
    fun installHealth(context: Context, currentUid: Int = android.os.Process.myUid()) {
        try {
            val prefs = healthPrefs(context)
            val uid = prefs.getInt(KEY_HEALTH_UID, -1)
            val (authorized, invalid) = selectHealth(
                prefs.getStringSet(KEY_AUTHORIZED, emptySet()),
                prefs.getStringSet(KEY_INVALID, emptySet()),
                uid,
                currentUid,
            )
            val legacy = legacyMethod(prefs.getString(KEY_METHOD, null), prefs.getInt(KEY_UID, -1), currentUid,
                prefs.getLong(KEY_AT, 0L))
            val history = if (legacy != null) authorized + legacy else authorized
            if (prefs.contains(KEY_METHOD)) {
                val edit = prefs.edit().remove(KEY_METHOD).remove(KEY_UID).remove(KEY_AT)
                if (legacy != null) edit.putInt(SETUP_UID, currentUid).putInt(KEY_HEALTH_UID, currentUid)
                    .putStringSet(KEY_AUTHORIZED, history.mapTo(HashSet()) { it.name })
                    .putStringSet(KEY_INVALID, invalid.mapTo(HashSet()) { it.name })
                edit.apply()
            }
            _authorized.value = history
            _invalid.value = invalid
        } catch (e: Throwable) {
            PrivilegeLog.warn("GrantState", "读取授权健康度存档失败", e)
            _authorized.value = emptySet()
            _invalid.value = emptySet()
        }
    }

    /** 记录一条通道已授权（清除它的失效标记）。 */
    @Synchronized
    fun markAuthorized(
        context: Context,
        method: GrantMethod,
        currentUid: Int = android.os.Process.myUid(),
    ) {
        if (method !in TRACKED_METHODS) return
        try {
            val prefs = healthPrefs(context)
            val uid = prefs.getInt(KEY_HEALTH_UID, -1)
            val (authorized, invalid) = if (uid == currentUid) {
                selectHealth(
                    prefs.getStringSet(KEY_AUTHORIZED, emptySet()),
                    prefs.getStringSet(KEY_INVALID, emptySet()),
                    uid,
                    currentUid,
                )
            } else {
                emptySet<GrantMethod>() to emptySet()
            }
            val nextAuthorized = authorized + method
            val nextInvalid = invalid - method
            prefs.edit()
                .putStringSet(KEY_AUTHORIZED, nextAuthorized.mapTo(HashSet()) { it.name })
                .putStringSet(KEY_INVALID, nextInvalid.mapTo(HashSet()) { it.name })
                .putInt(KEY_HEALTH_UID, currentUid)
                .apply()
            _authorized.value = nextAuthorized
            _invalid.value = nextInvalid
        } catch (e: Throwable) {
            PrivilegeLog.warn("GrantState", "写入授权健康度失败", e)
        }
    }

    /**
     * 把一次探测结果写回健康度存档并更新响应式状态。
     *
     * 在 [com.cufiles.ui.grant.GrantProbe.refresh] 与启动检查里调用。
     */
    @Synchronized
    fun recordHealth(
        context: Context,
        results: Map<GrantMethod, GrantAvailability>,
        currentUid: Int = android.os.Process.myUid(),
    ): HealthUpdate {
        try {
            val prefs = healthPrefs(context)
            val uid = prefs.getInt(KEY_HEALTH_UID, -1)
            val (authorized, invalid) = if (uid == currentUid) {
                selectHealth(
                    prefs.getStringSet(KEY_AUTHORIZED, emptySet()),
                    prefs.getStringSet(KEY_INVALID, emptySet()),
                    uid,
                    currentUid,
                )
            } else {
                emptySet<GrantMethod>() to emptySet()
            }
            val update = reconcileHealth(authorized, invalid, results)
            if (update.authorized != authorized || update.invalid != invalid || uid != currentUid) {
                prefs.edit()
                    .putStringSet(KEY_AUTHORIZED, update.authorized.mapTo(HashSet()) { it.name })
                    .putStringSet(KEY_INVALID, update.invalid.mapTo(HashSet()) { it.name })
                    .putInt(KEY_HEALTH_UID, currentUid)
                    .apply()
            }
            _authorized.value = update.authorized
            _invalid.value = update.invalid
            return update
        } catch (e: Throwable) {
            PrivilegeLog.warn("GrantState", "对账授权健康度失败", e)
            val fallback = reconcileHealth(_authorized.value, _invalid.value, results)
            _authorized.value = fallback.authorized
            _invalid.value = fallback.invalid
            return fallback
        }
    }
}
