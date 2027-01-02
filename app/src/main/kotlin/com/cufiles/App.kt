package com.cufiles

import android.app.Application
import androidx.compose.foundation.ComposeFoundationFlags
import com.cufiles.core.AccessModes
import com.cufiles.core.GrantMethod
import com.cufiles.core.NativePermission
import com.cufiles.data.AppSettings
import com.cufiles.data.GrantStateStore
import com.cufiles.data.NativePermissionProbe
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.SecureCredentialStore
import com.cufiles.data.ShizukuBinderBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 在首帧前载入偏好、当前存储权限和曾授权记录。进阶权限由后台探测确认。 */
class App : Application() {

    /** 启动期的后台工作作用域：只用于「要 binder」这类几毫秒的杂活。 */
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // `ComposeFoundationFlags.isNewContextMenuEnabled` 是 foundation 的 @ExperimentalFoundationApi。
    // 我们在下面**有意**置 false（让工具条全部由 `CuTextToolbar` 接管），所以这里显式 OptIn。
    // ⚠️ 不要因为看到 `@OptIn` 就把那个赋值删掉 —— 理由写在赋值处的注释里（含字节码依据）。
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    override fun onCreate() {
        super.onCreate()

        // ════════════════════════════════════════════════════════════════════
        // 0.1.24 t4：关掉 Compose 的「新 context menu」体系
        // ════════════════════════════════════════════════════════════════════
        //
        // ⚠️ **这不是误设，不要改回 true。** 改回去会让应用内选区浮层
        // （`ui/components/CuSelectionToolbar.kt`）**一个像素都不出现**，
        // 而界面上不会有任何报错 —— 它会退化成"系统工具条照旧弹出"，
        // 也就是用户明确不要的那个行为。
        //
        // ## 为什么必须关
        //
        // 用户要求：「为 CUFiles 自己的可选文字、文本输入框实现**统一的应用内选区浮层**，
        // **不使用系统弹出的剪切/复制/粘贴工具条**，**也不能让两套菜单同时出现**」。
        //
        // 本工程依赖 `androidx.compose.foundation 1.13.0`。在该版本里：
        //
        // 1. `ComposeFoundationFlags.isNewContextMenuEnabled` 的默认值由
        //    `ComposeFoundationFlags_androidKt.isNewContextMenuInitiallyEnabled()` 给出，
        //    字节码是 `iconst_1; ireturn` ⇒ **默认 true**。
        // 2. `TextFieldSelectionState.showTextToolbar()` 的**第一条指令**就是读它：
        //    ```
        //    getstatic  ComposeFoundationFlags.isNewContextMenuEnabled:Z
        //    ifeq       16                          ← false 才走旧路
        //    getfield   toolbarRequester            ← true 走这条（新体系）
        //    ...
        //    getfield   textToolbarHandler          ← false 走这条（LocalTextToolbar）
        //    ```
        //    `SelectionManager.updateSelectionToolbar()` 同构。
        // 3. 新体系（`LocalTextContextMenuToolbarProvider`）**无法从外部覆盖**：
        //    `CommonContextMenuArea(...)` 在该 flag 为 true 时**无条件**调用
        //    `ProvideDefaultPlatformTextContextMenuProviders(...)`，后者内部
        //    `CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides …)`
        //    把我们外层 provide 的值**盖掉**；而 `BasicTextField` / `SelectionContainer`
        //    都没有暴露"自定义 toolbar provider"的参数。
        //
        // ⇒ 结论：**`LocalTextToolbar` 在默认配置下是死代码**。
        //   只有把这个 flag 置 false，自定义的 `LocalTextToolbar` 才会真的被读到。
        //
        // ## 为什么要放在这里（而不是某个 Composable 里）
        //
        // 它是**进程级**的静态字段，必须在**任何**输入框 / 可选文字被组合**之前**设好。
        // `Application.onCreate` 早于 `MainActivity.onCreate` 与首帧，是最早的点；
        // 放在某个 Composable 里会漏掉"比它更早组合的输入框"，且顺序无法保证。
        //
        // ## 置 false 的连带影响（**有意为之**）
        //
        // - 右键 / 长按的 **context menu**（secondary click）回到旧体系；
        // - **smart selection**（按词 / 按链接智能扩展选区）不再生效；
        // - 工具条**全部**由我们的 `CuTextToolbar` 接管 —— 这正是"统一的应用内选区浮层"
        //   这句话的字面意思，不是副作用。
        //
        // 完整依据（含字节码行号）与真机验证结论见 `docs/VISUAL-SPEC-024.md` §2。
        ComposeFoundationFlags.isNewContextMenuEnabled = false

        AccessModes.sdkInt = android.os.Build.VERSION.SDK_INT
        // 纯读、毫秒级；失败已在 probe 内部吞掉并退化为 NONE，绝不抛。
        AccessModes.nativePermission = NativePermissionProbe.read(this, AccessModes.sdkInt)
        // 只赋值，不连接、不查询；真正连 binder 由 probe() 在需要时触发。
        AccessModes.appContext = applicationContext
        com.cufiles.data.FileNotices.install(this)

        // ── 1.2.0：设置项的首帧真值源
        //
        // 这里**同步**载入设置存档（`SharedPreferences`，文件极小、系统有缓存），
        // 理由和下面的 `GrantStateStore.restore` 一样：`MainActivity.setContent`
        // 的首帧就要读 `AppSettings.themeMode` 决定用哪套配色，异步载入会让
        // 「深色」用户先看到一帧浅色、再闪一下——那正是用户会报的那种"设置不生效"。
        //
        // `AppSettings` 在 `install` 之前的读值也是安全的（每个 Flow 初值都是默认值），
        // 所以即使某个入口忘了先 install，也只是回到默认设置，不会崩。
        AppSettings.install(this)

        // ── 1.6.0：凭证加密存储（还掉 1.5.0「明文存密码」这笔技术债）
        //
        // **必须**在 `RemoteStoreStore.install` **之前**：后者的旧凭证迁移会调
        // `SecureCredentialStore.save(legacy)`。如果反过来，迁移时凭证存储还没装好，
        // 保存会安全失败（返回 false，不抛），迁移代码就会把明文清掉却没能把凭证
        // 搬进 Keystore —— 用户升级一次，所有密码消失。
        //
        // `install` 内部任何失败（没有 AndroidKeyStore / prefs 打不开）都退化成
        // 「不可用」而不是抛：应用照常启动，只是新配置的凭证不会被保存，
        // 界面会显示"凭证未保存"。
        SecureCredentialStore.install(this)
        com.cufiles.data.mcp.McpPreferences.install(this)

        // ── 1.5.0：网络存储的已保存列表（用户第 10 条）
        //
        // 与 `AppSettings.install` 同一口径：**同步**读，因为侧栏首帧就要渲染
        // 「网络」分组 —— 异步载入会让分组先空着再"长"出几条，视觉上是闪一下。
        // 存档极小（每条约 300 字节），且 `install` 内部对任何失败都静默退化，
        // 绝不会因为一条坏记录拖慢或打断启动。
        //
        // 1.6.0 起它还负责把 1.5.0 的明文凭证迁进 Keystore 并重写存档（幂等）。
        RemoteStoreStore.install(this)

        GrantStateStore.installHealth(this)
        if (AccessModes.nativePermission != NativePermission.NONE) {
            GrantStateStore.markAuthorized(this, GrantMethod.NATIVE)
        }

        // ── 0.9.0 #5：Shizuku binder 的到达时序治理
        //
        // installListeners 廉价（一次静态 List.add），可以在主线程；但它内部会
        // 记录「armed 时刻」，那是 [ShizukuBinderBridge.isPending] 的判据来源 ——
        // 必须尽早打点，否则冷启动最初几毫秒的探测会误判成「服务没跑」。
        ShizukuBinderBridge.installListeners()
        // 主动要一次 binder（MP-Manager 的 requestBinderForNonProviderProcess）：
        // 这是一次 provider 往返，**必须后台**。
        startupScope.launch {
            ShizukuBinderBridge.requestBinder(this@App)
        }
        startupScope.launch {
            val cutoff = System.currentTimeMillis() - 60L * 60 * 1000
            java.io.File(cacheDir, "open_staging").listFiles()?.filter {
                it.name.startsWith("apk-preview-") && it.extension == "apk" && it.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
    }
}
