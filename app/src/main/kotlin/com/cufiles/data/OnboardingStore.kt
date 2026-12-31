package com.cufiles.data

import android.content.Context

/**
 * 引导流程（协议门禁 + 授权方式）的**持久化存档**。
 *
 * ## 为什么需要它（用户反馈 ①「Shizuku 每次都要授权」的**真正**原因）
 *
 * 实测（emulator-5554 / API 36，见 docs/t1-shizuku-persist/）：
 *
 * ```bash
 * $ adb shell "am force-stop com.cufiles"
 * $ adb shell "am start -n com.cufiles/.MainActivity"
 * $ adb shell uiautomator dump ...
 *   → 「CUFiles 用户协议与开源声明」
 *      「感谢你使用 CUFiles。请在继续之前完整阅读本协议。」
 *      「已读 20%」
 * ```
 *
 * 也就是说：**进程被回收一次（force-stop / 系统回收 / 用户在最近任务里划掉），
 * 下次启动就回到欢迎页 → 用户协议 → 授权页，用户必须重新滚完整篇协议、
 * 重新勾选、重新点一次「Shizuku 的授权」。**
 *
 * 而 Shizuku 自己的授权其实一直有效（`moe.shizuku.manager.permission.API_V23:
 * granted=true`、`shizuku.json` 里 uid 都在）。用户把这一整套重走体验
 * 概括成「**每次都要授权**」——他说的不是 Shizuku 忘了，是**应用忘了**。
 *
 * 根因是 `AppNavHost` 的路由状态用 `rememberSaveable` 存：
 * `rememberSaveable` 只跨 **Activity 重建 / 进程内配置变更**（`onSaveInstanceState`），
 * **不跨进程死亡**。`am force-stop` 之后 `savedInstanceState` 是空的，
 * 路由于是回到初始值 [Route.Welcome]。
 *
 * ## 存什么、不存什么
 *
 * 存：
 * - **协议是否已通过**（含它通过时的**协议版本号**）；
 * - 上次确认的**授权通道**（由 [GrantStateStore] 存，这里只读它做联动判断）。
 *
 * 不存：
 * - 「Shizuku 现在是否还有授权」—— 那必须每次问系统，缓存它一定会在用户
 *   于 Shizuku 里撤销授权后变成谎言（见 [GrantStateStore] 的说明）。
 *
 * ## 为什么协议门禁要带版本号
 *
 * 协议会随版本修订（应用自己的文案就写着「修订后的协议将在新版本首次启动时
 * 重新展示」）。若只存一个布尔值，协议改版后老用户永远不会再看到新版协议 ——
 * 那既违背应用自己的承诺，也是法律上站不住的做法。
 *
 * 因此存档记 [KEY_AGREEMENT_VERSION]，只有它与当前 `AgreementText.VERSION`
 * **完全一致**时才认为门禁通过；不一致就重新展示一遍协议。
 */
object OnboardingStore {

    /** 存档文件名。 */
    const val PREFS_NAME: String = "cufiles_onboarding"

    /** 已通过门禁的协议版本号。 */
    const val KEY_AGREEMENT_VERSION: String = "agreement_version"

    /** 通过时间（毫秒），仅用于诊断。 */
    const val KEY_AGREEMENT_AT: String = "agreement_at"

    // A checkpoint is a navigation hint only. Never infer consent or file access from it.
    private const val STEP = "pending_step"
    private const val STEP_VERSION = "step_version"

    fun pendingStep(context: Context, version: String): String? = runCatching {
        val saved = prefs(context)
        saved.getString(STEP, null)?.takeIf { saved.getString(STEP_VERSION, null) == version }
    }.getOrNull()

    fun checkpoint(context: Context, version: String, step: String?) {
        prefs(context).edit().putString(STEP_VERSION, version).putString(STEP, step).apply()
    }

    /**
     * 判定「协议门禁是否仍然有效」，**纯函数**（可被 JVM 单测钉死）。
     *
     * @param acceptedVersion 存档里用户同意过的协议版本；`null` 表示从没同意过。
     * @param currentVersion 当前 APK 内置的协议版本（`AgreementText.VERSION`）。
     * @return 门禁是否通过。**版本不一致必须返回 `false`** —— 协议改了要重新展示。
     */
    fun isAgreementAccepted(acceptedVersion: String?, currentVersion: String): Boolean {
        if (acceptedVersion.isNullOrBlank()) return false
        if (currentVersion.isBlank()) return false
        // 严格相等，不做前缀/大小写兼容：协议版本是我们自己写的字面量，
        // 任何"宽容匹配"都可能把旧版协议当成新版放行。
        return acceptedVersion == currentVersion
    }

    /** 读取已同意的协议版本；读不到返回 `null`。 */
    fun readAcceptedVersion(context: Context): String? = try {
        prefs(context).getString(KEY_AGREEMENT_VERSION, null)
    } catch (e: Throwable) {
        PrivilegeLog.warn("Onboarding", "读取协议存档失败", e)
        null
    }

    /**
     * 协议门禁是否已通过（按当前版本号校验）。
     *
     * @param currentVersion 当前协议版本；默认由调用方传 `AgreementText.VERSION`。
     */
    fun agreementAccepted(context: Context, currentVersion: String): Boolean =
        isAgreementAccepted(readAcceptedVersion(context), currentVersion)

    /** 记录「用户已同意某版本的协议」。 */
    fun markAgreementAccepted(context: Context, version: String) {
        try {
            prefs(context).edit()
                .putString(KEY_AGREEMENT_VERSION, version)
                .putLong(KEY_AGREEMENT_AT, System.currentTimeMillis())
                .apply()
        } catch (e: Throwable) {
            // 写失败只影响「下次启动是否要重读协议」，不影响本次使用。
            PrivilegeLog.warn("Onboarding", "写入协议存档失败", e)
        }
    }

    /** 清除协议存档（例如用户主动要求重新阅读）。 */
    fun clearAgreement(context: Context) {
        try {
            prefs(context).edit()
                .remove(KEY_AGREEMENT_VERSION)
                .remove(KEY_AGREEMENT_AT)
                .remove(STEP_VERSION)
                .remove(STEP)
                .apply()
        } catch (e: Throwable) {
            PrivilegeLog.warn("Onboarding", "清除协议存档失败", e)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
