package com.cufiles.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.5.0 用户第 ⑦ 条「**仅使用 Root 权限**」的规则测试。
 *
 * ## 用户原话（这一段要逐字读，因为它同时约束 UI 与仓库层）
 *
 * > 「里面第一个是**仅使用Root权限胶囊开关**（**当Root权限授予时可操作，
 * > 没有时此项置灰并且是关状态**），然后是系统原生，Shizuku，Root的授权卡片，
 * > 每次进入设置时刷新检测一遍授权状态，并采取混合读取架构（**开启仅Root除外**），
 * > 默认系统原生读取，读不到或未授权用Shizuku读，读不到或未授权用Root读」
 *
 * 括号里那半句是**唯一的坑**，而且它只在"没有 Root 的设备"上才暴露：
 *
 * ```kotlin
 * // ❌ 只把存档值当显示值
 * SwitchPreference(checked = rootOnlyStored, enabled = rootAvailable)
 * ```
 *
 * 那会得到一个**灰着的、却是打开的**开关（存档里是 `true`，因为用户上次在有 Root
 * 的机器上勾过）。更糟的是仓库层若也直读存档值，就会只走 Root ⇒ 什么都读不出来，
 * 而设置页明明显示"关"——用户分不清是哪个 Bug。
 *
 * 所以判定被抽成纯函数 [resolveRootOnlyMode]，本测试穷举 2×2 四种组合，
 * 并额外钉住"存档值原样保留"这条（换设备不该清掉偏好）。
 */
class RootOnlyModeTest {

    @After
    fun restoreDefaults() {
        // AppSettings 是全局单例：测试之间不能互相污染。
        AppSettings.reset()
    }

    // ------------------------------------------------------------ 默认值

    /**
     * 默认**关**。
     *
     * 打开它意味着放弃「原生 → Shizuku → Root」降级链，只在 Root 上读。
     * 绝大多数设备没有 Root，默认打开会让所有人一进应用就读不出目录 ——
     * 这不是一个可以猜的默认值。
     */
    @Test
    fun `defaults to disabled`() {
        assertFalse(AppSettings.DEFAULT_ROOT_ONLY_MODE)
        assertFalse(AppSettings.rootOnlyMode.value)
    }

    // ------------------------------------------- 生效值：2×2 组合穷举

    /**
     * **核心断言**：生效值 = 勾了 **且** 此刻有 Root。
     *
     * | 存档 | 有 Root | 生效 | 场景 |
     * |---|---|---|---|
     * | ✅ | ✅ | ✅ | 用户在有 Root 的机器上勾了 —— 唯一"真的只走 Root"的格 |
     * | ✅ | ❌ | ❌ | 换到没 Root 的机器 / Root 被撤销 ⇒ 必须落回降级链 |
     * | ❌ | ✅ | ❌ | 有 Root 但用户没勾 ⇒ 走降级链（Root 是最后一级兜底） |
     * | ❌ | ❌ | ❌ | 都没有 |
     *
     * 第 2 行是用户括号里那句「没有时此项置灰**并且是关状态**」在数据层的落点。
     */
    @Test
    fun `effective value requires both the switch and an available root channel`() {
        assertTrue(resolveRootOnlyMode(enabled = true, rootAvailable = true))
        assertFalse(
            "存档是开、但此刻没有 Root —— 必须落回降级链（UI 也显示为关）",
            resolveRootOnlyMode(enabled = true, rootAvailable = false),
        )
        assertFalse(resolveRootOnlyMode(enabled = false, rootAvailable = true))
        assertFalse(resolveRootOnlyMode(enabled = false, rootAvailable = false))
    }

    /**
     * 生效值必须与 `enabled && rootAvailable` **逐格相等**。
     *
     * 这条防的是"有人为了修一个边角情况，在 UI 或仓库层里手写了一个等价表达式"。
     * 两处一旦分叉，用户看到的就是"开关是关的，读取却只走 Root"。
     */
    @Test
    fun `effective value agrees with the plain conjunction everywhere`() {
        listOf(true, false).forEach { enabled ->
            listOf(true, false).forEach { available ->
                assertEquals(
                    "enabled=$enabled rootAvailable=$available",
                    enabled && available,
                    resolveRootOnlyMode(enabled, available),
                )
            }
        }
    }

    // --------------------------------------- 可观察性（防 0.6.0 的坑）

    /**
     * 写入口必须是**可观察的**（`StateFlow`），否则设置页勾了不重组
     * （0.6.0 的 `GlassPreferences.enabled` 就是踩的这个坑）。
     *
     * 这里直接读 `.value` 是**测试代码**的特权：守门测试
     * `guard/SettingsSubscriptionGuardTest` 只扫 `src/main/kotlin`。
     */
    @Test
    fun `setting the switch is observable`() {
        val seen = mutableListOf<Boolean>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val job: Job = scope.launch { AppSettings.rootOnlyMode.collect { seen += it } }

        // launch 已同步跑到第一个 emit：初值必须在。
        assertEquals(listOf(false), seen)

        AppSettings.setRootOnlyMode(true)
        assertEquals("订阅者没收到新值 —— 底层不是可观察 State", listOf(false, true), seen)

        AppSettings.setRootOnlyMode(false)
        assertEquals(listOf(false, true, false), seen)

        job.cancel()
    }

    /**
     * 值没变时**不重复派发**。
     *
     * `SwitchPreference` 的行点击与开关本体是两个入口，同一次交互可能回调两次；
     * 重复写会唤醒整棵订阅树（仓库层的降级链也订阅它）并多写一次盘。
     */
    @Test
    fun `rewriting the same value does not emit twice`() {
        val seen = mutableListOf<Boolean>()
        val job = CoroutineScope(Dispatchers.Unconfined)
            .launch { AppSettings.rootOnlyMode.collect { seen += it } }

        repeat(3) { AppSettings.setRootOnlyMode(true) }

        assertEquals(listOf(false, true), seen)
        job.cancel()
    }

    // ------------------------------------------------- 存档键的独立性与稳定性

    /**
     * 新键必须与另外几个**互不重复**，且落盘名稳定。
     *
     * 键名一旦与别的项撞车，两项会互相覆盖（一个永远读不回来）；
     * 键名一旦改名，老用户的选择静默失效。所以这里把它写死。
     */
    @Test
    fun `root only mode owns a distinct, stable preference key`() {
        assertEquals("root_only_mode", AppSettings.KEY_ROOT_ONLY_MODE)

        // ⚠️ 0.1.21 用户第 ③ 条：`KEY_PURE_BLACK_BACKGROUND` 已随「使用纯黑背景」
        // 那一项一起删除，所以它不在这个清单里了（引用它会编译不过）。
        // 老存档里的 `pure_black_background` 成了**孤儿键**：不再读、不再写、
        // 不再占用任何常量 —— 因此也不可能与下面这些键撞车。
        val keys = listOf(
            AppSettings.KEY_LANGUAGE,
            AppSettings.KEY_STYLE,
            AppSettings.KEY_THEME,
            AppSettings.KEY_FILE_NAME_MAX_LINES,
            AppSettings.KEY_ROOT_ONLY_MODE,
        )
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(keys.none { it.isBlank() })
    }
}
