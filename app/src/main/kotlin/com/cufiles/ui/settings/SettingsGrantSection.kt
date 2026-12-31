package com.cufiles.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cufiles.R
import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod
import com.cufiles.core.GrantResult
import com.cufiles.core.NativePermissionPolicy
import com.cufiles.data.AppSettings
import com.cufiles.data.GrantStateStore
import com.cufiles.data.ShizukuBinderBridge
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSwitchTrack
import com.cufiles.ui.components.CuSymbolWeights
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.grant.GrantActionButton
import com.cufiles.ui.grant.GrantMethodIcon
import com.cufiles.ui.grant.GrantProbe
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页的**「授权」分组**（1.5.0 用户第 ⑦ 条；1.6.1 用户两条 UI 修正）。
 *
 * ## 用户原话
 *
 * 1.5.0（这一节的存在理由）：
 *
 * > 「设置里新增**授权分组**在其他分组上面，里面第一个是**仅使用Root权限胶囊开关**
 * > （当Root权限授予时可操作，没有时此项置灰并且是关状态），然后是**系统原生，
 * > Shizuku，Root的授权卡片**，**每次进入设置时刷新检测一遍授权状态**，并采取
 * > 混合读取架构（开启仅Root除外），默认系统原生读取，读不到或未授权用Shizuku读，
 * > 读不到或未授权用Root读，都读取失败显示读取失败，请检查授权器设置，
 * > **注意不要重复授权（尤其是Shizuku）**」
 *
 * 1.6.1（本轮改的就是这四条，全部落在**卡片**上，不碰上面那个开关）：
 *
 * > 「设置的授权里的三个**不要显示说明**，就是比如 *不可用 · 检测到…那里*，去掉，
 * > **选项都不置灰**，点击授权后尝试弹出授权就行，弹不出就弹不出不用管，
 * > **授权成功的对勾加粗**，**勾和锁图标的位置没有垂直居中**，修复」
 *
 * ## 1.6.1 的四条改动落在哪
 *
 * | 用户要求 | 落点 | 一句话 |
 * |---|---|---|
 * | 删掉状态说明 | `GrantCard` 的 `summary = null` | 整行只剩"图标块 + 名称 + 状态图标 + 按钮" |
 * | 都不置灰 | 图标块恒 `primaryContainer`；`Button` 不再传 `enabled` | 状态改由右端一枚小图标表达 |
 * | 点击就试、弹不出就算了 | [attemptGrant] | 失败**静默**（不 toast、不弹框）；成功仍报一句 |
 * | 对勾加粗 | `CuSymbolWeights.Emphasis`（500） | 变量符号字重轴，不是换图标也不是描边 |
 * | 勾/锁垂直居中 | `endActions` 里补 `Row(verticalAlignment = CenterVertically)` | `BasicComponent` 的 Row 是 `Alignment.Top` |
 *
 * ## 这一节**不重造**授权流程
 *
 * 全部委托既有体系，本文件只有"排版 + 状态映射 + 一次刷新"：
 *
 * | 要做的事 | 谁负责 | 说明 |
 * |---|---|---|
 * | 探测四通道可用性 | [GrantProbe.refresh] | 与授权页**同一个**入口，`Dispatchers.IO` + 层层 try/catch |
 * | 发起授权 | [GrantProbe.requestGrant] | 内部走 `GrantStrategy.requestGrant`，Shizuku 那条已被 `ShizukuGrantPolicy.nextStep` 守住 |
 * | 通道自检 | [GrantProbe.verifyChannel] | 本页**不**做（那是授权页的"验证通道"按钮），避免两套 |
 * | 混合读取降级链 | `data/HybridFileRepository`（hybrid-engineer） | 本页只提供 `AppSettings.rootOnlyMode` + [com.cufiles.data.resolveRootOnlyMode] |
 *
 * ## 「绝不重复授权」是怎么落地的（1.6.1 换了**结构**，不变式不变）
 *
 * 用户点名了 Shizuku。**根因不是"少判一次"，而是把"问不出来"当成了"没授权"**
 * （`ShizukuGrantPolicy` 的长注释里有完整字节码证据：`Shizuku.requestPermission()`
 * 在客户端和服务端**都没有幂等短路**，只要调到就一定弹窗）。
 *
 * 1.6.1 把"只有 `NeedsRequest` 才发授权"改成了"**只有 `Available` 才不发授权**"：
 * 用户明确要求"点就试，弹不出就算了"，所以 `NeedsRequest` / `Connecting` /
 * `Unavailable` 三档都允许尝试一次。但 **`Available` 仍然是硬闸门**，而且从
 * `when` 的一个分支提升成了**前置返回**（见 [onGrantAction]）——
 * 已授权时无论后面代码怎么长，都到不了 `requestGrant`。
 *
 * | 卡片状态 | 按钮 | 点下去发生什么 |
 * |---|---|---|
 * | `Available` | 「重新授权」 | **不弹窗**，只提示「已授权，无需再次授权」+ 重新探测 |
 * | `NeedsRequest` | 「授权」 | 发起一次真实授权 |
 * | `Connecting` | 「正在连接…」 | 也**可以点**（1.6.1），点了就试一次；失败静默 |
 * | `Unavailable` | 「去授权」（原生）/「授权」（特权） | 原生跳系统页；特权通道试一次 `su` / `requestPermission` |
 *
 * `Connecting` 是"binder 还在投递（实测 ~4ms，宽限 3s）"，既不是已授权也不是未授权。
 * 1.5.0 把它做成禁用以避免"每次都要授权"的观感；1.6.1 用户要求"都不置灰"，
 * 于是改成"可点但一般不必要点"——防重复的那道闸门本来就在 `Available` 上，不在这里。
 *
 * ## 每次进入设置都刷新一遍
 *
 * 两条触发（**都必要**，缺一不可）：
 * - `LaunchedEffect(Unit)`：进入页面（含从关于页返回设置 —— 那时组合重建）；
 * - `LifecycleEventEffect(ON_RESUME)`：从系统设置 / 权限弹窗 / Shizuku App 回来。
 *
 * 另外 `DisposableEffect` 挂 `ShizukuBinderBridge` 的回调：binder 到达那一刻
 * **自动**复探一次，否则卡片会停在"正在连接"（宽限窗口 3 秒后它才落回"未授权"，
 * 而那 3 秒里服务其实早就好了）。
 *
 * @param onMessage 提示（Snackbar）。设置页有 `SnackbarHostState`，本文件不自己建一个 ——
 *   同一个页面里两套提示容器会互相遮挡。
 */
@Composable
internal fun SettingsGrantGroup(
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 探测结果。`null` = 还没探完（三张卡显示「正在检测…」）。
    var availability by remember { mutableStateOf<Map<GrantMethod, GrantAvailability>>(emptyMap()) }
    var probing by remember { mutableStateOf(true) }
    // 正在请求授权的通道（同一时刻只可能有一个，用户看得懂）。
    var busy by remember { mutableStateOf<GrantMethod?>(null) }

    // 探测的**去重闸门**（不是"正在探测"的展示态，那个是 `probing`）。
    //
    // ## 为什么必须有它（不是洁癖，是一次真实的浪费）
    //
    // 本页有**四条**触发路径（进入 / ON_RESUME / binder 回调 / 宽限窗口兜底），
    // 而前两条在**进页面的同一帧**里都会触发：
    // - `LaunchedEffect(Unit)` 立即跑一次；
    // - `LifecycleEventEffect(ON_RESUME)` 在注册观察者时，`LifecycleRegistry` 会把
    //   新观察者**同步推到当前状态**（已 RESUMED）⇒ 立刻又派发一次 ON_RESUME。
    //
    // 于是进一次设置会探**两遍**。而 `GrantProbe.refresh` 里的 Root 通道要
    // `su <style> id` —— 那是**真的 fork 一个子进程**（`PROBE_TIMEOUT_MS = 5s`）。
    // 在有 root 的机器上，MagiskSU 会为这两次并发请求弹**两个**提权确认框；
    // 在没有 root 的机器上，两次 `discoverInvocation` 也要各扫一遍候选路径。
    // 这既慢，又正好撞在用户那句「**注意不要重复授权**」的雷点上。
    //
    // 用一个布尔量把"同一次进入里的重复触发"合并成一次：先到的那次真正执行，
    // 后到的直接返回。探测本身只需几十毫秒（Root 除外），这个窗口足够覆盖
    // 同帧的两次触发，又不会挡住用户从系统设置回来后**真的需要**的那次复探
    // （那时至少隔了一次往返，早结束了）。
    var probeInFlight by remember { mutableStateOf(false) }

    // 「仅使用 Root 权限」：存档值 + 生效值。
    //
    // ⚠️ **必须 `collectAsState()`、不能 `.value` 直读**：
    // `guard/SettingsSubscriptionGuardTest` 会扫描全部 src/main 并把直读判为失败
    // （直读能拿到值但不驱动重组 —— 勾了开关界面不变，退出重进才生效）。
    val rootOnlyStored by AppSettings.rootOnlyMode.collectAsState()
    // 0.1.65：「授权失效」的真值源（启动检查 / GrantProbe.refresh 对账写入）。
    val invalidMethods by GrantStateStore.invalidMethods.collectAsState()
    val rootAvailable = availability[GrantMethod.ROOT] is GrantAvailability.Available
    // 生效值 = 勾了 **且** 此刻有 Root（判定在 `data/AppSettings.kt` 的纯函数里，
    // 与仓库层共用同一个函数 —— 两处各写一遍 `enabled && rootAvailable` 迟早漂移）。
    val rootOnlyEffective = com.cufiles.data.resolveRootOnlyMode(rootOnlyStored, rootAvailable)

    /**
     * 复探一次；失败也要落到"不可用"而不是让页面停在检测中。
     *
     * 并发触发会**合并成一次**（见 [probeInFlight]）：后到的那次直接返回，
     * 先到的那次跑完把结果写回，两者读到的是同一份状态 —— 对 UI 而言没有差别，
     * 但省掉一次 `su` fork（以及 MagiskSU 上那个**多余的提权弹窗**）。
     */
    suspend fun reprobe() {
        if (probeInFlight) return
        probeInFlight = true
        probing = true
        try {
            availability = try {
                GrantProbe.refresh(context)
            } catch (t: Throwable) {
                // 探测本身已层层 try/catch；这里是最后一道保险 ——
                // 宁可三张卡都显示"不可用"，也不让一个探测异常把设置页打崩。
                GrantMethod.entries.associateWith {
                    GrantAvailability.Unavailable(t.message ?: "探测失败")
                }
            }
        } finally {
            // `finally` 而不是顺序写：`refresh` 已被取消（页面离开、协程被取消）时
            // 也必须把闸门放开，否则回到设置页会永远跳过探测、停在"正在检测…"。
            probeInFlight = false
            probing = false
        }
    }

    // ① 进入页面探一次。
    LaunchedEffect(Unit) { reprobe() }
    // ② 每次回到前台再探一次（用户可能刚在系统设置 / Shizuku 里改过授权）。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { reprobe() } }

    // ③ binder 到达 / 断开时自动复探（"正在连接"必须能自己变回"已授权"）。
    //
    // 用 `rememberUpdatedState` 包一下 `reprobe` 是不必要的：它捕获的只有 `context`
    // 与两个 `MutableState` 的 setter，跨重组语义不变。真正要注意的是**回调在
    // 组合之外被调用** —— `scope.launch` 会把执行切回本页的协程上下文，
    // 页面销毁时随 `rememberCoroutineScope` 一起取消，不会写到已丢弃的状态上。
    DisposableEffect(Unit) {
        val onBinder: () -> Unit = { scope.launch { reprobe() } }
        ShizukuBinderBridge.addOnBinderReceived(onBinder)
        onDispose { ShizukuBinderBridge.removeOnBinderReceived(onBinder) }
    }
    // ④ 兜底：仍在 Connecting 时，宽限窗口末尾再补一次（回调可能因 provider 被裁而不到）。
    val connecting = availability.values.any { it is GrantAvailability.Connecting }
    LaunchedEffect(connecting) {
        if (connecting) {
            kotlinx.coroutines.delay(ShizukuBinderBridge.GRACE_WINDOW_MS)
            reprobe()
        }
    }

    // 原生通道在 API 24–29 的运行时权限申请器（30+ 走系统设置的"所有文件访问权限"）。
    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { scope.launch { reprobe() } }

    /** 按当前 SDK 走正确的原生授权通道（与授权页同一套判定，不另写分支）。 */
    fun openNativePermissionScreen() {
        if (NativePermissionPolicy.usesManageAllChannel(Build.VERSION.SDK_INT)) {
            val manageAll = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null),
            )
            val launched = runCatching { context.startActivity(manageAll) }.isSuccess
            if (!launched) {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                runCatching { context.startActivity(fallback) }.onFailure {
                    onMessage(context.getString(R.string.settings_grant_settings_unavailable))
                }
            }
        } else {
            legacyPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ),
            )
        }
    }

    /**
     * **唯一的授权发起入口**。
     *
     * 1.6.1 用户原话：
     * > 「选项都不置灰，**点击授权后尝试弹出授权就行，弹不出就弹不出不用管**」
     *
     * 所以这里**不判状态**：调用方已经把所有"不该发起"的档（已授权 / 还没探完）
     * 挡在外面了，剩下的每一档都真的试一次 —— 能弹就弹（Shizuku 弹授权框、
     * MagiskSU 弹提权框、原生跳系统页面），弹不出来**静默收场**：
     * 不 toast、不弹解释框、不显示失败原因。系统自己弹的提权框是系统行为。
     *
     * ## 为什么失败不提示（而不是"提示一下更友好"）
     *
     * 用户的原话是"弹不出就弹不出**不用管**"。而失败提示在这里恰恰是**有害**的：
     * 没有 root 的机器上点 Root 卡**必然**失败（`su` 就连不上），
     * 每次点都弹一句「su 提权失败」等于把一个预期内的结果反复砸到用户脸上。
     * 界面上的真实状态由状态图标（勾 / 锁）表达，那才是"到底行不行"的真值源。
     *
     * 成功仍然提示一次（`grant_granted`）：那是用户主动发起、并且**确实改变了
     * 系统状态**的一次动作，值得一句确认（随后 `reprobe()` 会把勾点亮并加粗）。
     */
    fun attemptGrant(method: GrantMethod) {
        if (method == GrantMethod.NATIVE) {
            // 原生通道的"授权"永远是跳系统页面 / 运行时权限框，而**不是** requestGrant
            // （后者的语义是"汇报申请发起前的事实"，点了什么都不会发生）。
            openNativePermissionScreen()
            return
        }
        scope.launch {
            busy = method
            val result = try {
                GrantProbe.requestGrant(context, method)
            } catch (t: Throwable) {
                // 策略层已层层 try/catch；这里是最后一道保险，仍然不作为提示输出。
                GrantResult.Denied(t.message ?: t::class.java.simpleName)
            }
            busy = null
            if (result is GrantResult.Granted) {
                onMessage(
                    context.getString(
                        R.string.grant_granted,
                        context.getString(method.displayNameRes()),
                    ),
                )
            }
            // 无论成败都复探一次：成功要让勾点亮，失败要让状态图标保持/回到真实档位
            // （例如 Root 刚在 root 管理器里被拒绝，锁图标就该还在）。
            reprobe()
        }
    }

    /**
     * 卡片点击 —— **「绝不重复授权」的唯一闸门**。
     *
     * 结构从"`when` 的四个分支"改成了**两条前置返回 + 一条默认尝试**（1.6.1）。
     * 这不是风格偏好，是让那条不变式**在结构上不可能被违反**：
     * 旧写法里"已授权不弹窗"依赖 `when` 分支互斥，将来**新增一档**
     * （比如把 `Connecting` 再拆开）时很容易漏掉一个 `return`，直接落到
     * `requestGrant` 上；现在 `Available` 是**前置返回**，之后的代码
     * 无论怎么长都到不了已授权的情况。
     *
     * | 状态 | 点卡片 |
     * |---|---|
     * | `Available` | **不弹窗**，只提示「已授权，无需再次授权」+ 复探 |
     * | `NeedsRequest` / `Connecting` / `Unavailable` | **尝试一次**（失败静默） |
     * | `null`（还没探完） | 什么都不做（此刻再 fork 一次 `su` 只会多弹一个提权框） |
     */
    fun onGrantAction(method: GrantMethod, state: GrantAvailability?) {
        if (busy != null) return

        // 还没探完：忽略（这是几十毫秒的瞬态，不是"不可用"）。
        if (state == null) return

        // ① 已授权：**不弹窗**。用户点名要求的那条（「注意不要重复授权」）。
        if (state is GrantAvailability.Available) {
            onMessage(
                context.getString(
                    R.string.settings_grant_no_repeat,
                    context.getString(method.displayNameRes()),
                ),
            )
            scope.launch { reprobe() }
            return
        }

        // ② 其余三种：都**真的试一次**，弹不出来就算了。
        attemptGrant(method)
    }

    SettingsCard(modifier = modifier) {
        // ── ① 仅使用 Root 权限 ────────────────────────────────────────────
        //
        // 用户原话：「当Root权限授予时可操作，**没有时此项置灰并且是关状态**」。
        //
        // 两个条件分开处理，都是**必须**的：
        // - `enabled = rootAvailable` ⇒ Miuix 自己算禁用色、拦截点击（置灰）；
        // - `checked = rootOnlyEffective` ⇒ 无 Root 时**显示**为关（不是"存档里是关"）。
        //
        // 为什么 `checked` 用生效值而不是存档值：存档里完全可能是 `true`
        // （上次在有 Root 的机器上勾的）。若直接显示 `true`，用户会看到"一个灰着的、
        // 却是打开的开关"，而仓库层此刻走的是降级链 —— 显示与行为对不上。
        SwitchPreference(
            checked = rootOnlyEffective,
            onCheckedChange = { AppSettings.setRootOnlyMode(it) },
            title = stringResource(R.string.settings_root_only),
            // ── 轨道配色（0.1.22）：**必须传** ───────────────────────────────
            //
            // 不传就走 miuix 默认的 `uncheckedTrackColor = colorScheme.secondary`，
            // 而我们的 `secondary` 是**中性填充**令牌（深色 `#222226`），
            // 与卡片 `#1F1F22` 的对比度只有 **1.037:1** —— 轨道等于看不见。
            //
            // ## 为什么现在才发现（这枚开关"看着没事"是假象）
            //
            // 本机没有 Root ⇒ `enabled = rootAvailable` 为 false ⇒ 开关是**禁用态**，
            // miuix 取的是 `disabledUncheckedTrackColor`（默认 `disabledSecondary`，
            // 我们从未覆盖过这个槽位）⇒ 实测 **3.78:1**，看着正常。
            //
            // **而一旦用户装上 Root、这枚开关变成启用态，它立刻掉到 1.037:1。**
            // 也就是说这条缺陷在 0.1.21 就已经在设置页存在了，只是没被触发。
            //
            // 详见 `ui/components/CuSwitchTrack.kt` 的推导与实测表。
            switchColors = CuSwitchTrack.colors(),
            // ── 1.7.0（用户第 ② 条）：**副标题整行删掉** ─────────────────────
            //
            // 用户原话：
            // > 「设置的授权分组去除**仅使用 root 下面的灰色小字**和 root 授权下面的
            // > 灰色小字」
            //
            // ## 删掉的是哪一句（实机 dump 确认）
            //
            // 这一行原来是三档文案（`settings_root_only_summary_unavailable` / `_on` /
            // `_off`）。用户点名要删的是**无 Root 时**那一档：
            //
            // > 「当前设备未获得 Root 权限，此项不可操作并保持关闭」
            //
            // ## 为什么三档一起删，而不是只删 unavailable 那一档
            //
            // 「副标题」在 Miuix 的 `SwitchPreference` 里是**一个行内区域**，不是三条
            // 独立文本：只要保留任何一档，这一行的高度就还是"标题 + 小字"两行。
            // 用户看到的"灰字"是那两行的**视觉形态**，只删一档会在有 Root 时
            // 又长出两行 —— 同一个位置换个时机复现，等于没改。
            //
            // 而且另外两档的文案本身是**说明混合读取策略**的
            // （「原生 → Shizuku → Root 逐级降级读取…」），那条信息 1.5.0 时在本分组
            // 底部还有一份（`settings_grant_footer`），同一句话在这个分组里说两遍。
            // ⚠️ 1.7.1 起**底部那份也删了**（用户第 ④ 条「还有个读取顺序灰色小字，
            // 去除」，见下方 ③ 的注释）：所以现在这条信息**不在设置页**
            // —— 它属于仓库层的行为，用户不需要在设置页读懂它才能用。
            //
            // ⚠️ **删掉之后的形态是一个"置灰、无说明的开关"** —— 这是两条用户要求
            // 叠加的结果，不是遗漏：
            // - 更早：「没有 Root 时此项置灰并且是关状态」⇒ `enabled = rootAvailable` 保留；
            // - 本轮：「去除仅使用 root 下面的灰色小字」⇒ 说明删掉。
            //
            // **将来若有人问"这个开关为什么点不动、也没说为什么"**：答案是这次按用户
            // 要求删掉了说明。字符串资源 `settings_root_only_summary_unavailable`
            // **保留在 strings.xml 里**（不删资源），就是为了这条问题有一个明确的答案
            // 可查 —— 同时保证有 Root 的机器上不会因为"没处解释"而返工。
            summary = null,
            enabled = rootAvailable,
        )

        HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)

        // ── ② 三张授权卡片 ────────────────────────────────────────────────
        //
        // 用**显式清单**而不是 `GrantMethod.entries`：与授权页 `GRANT_METHODS_IN_UI`
        // 同一条纪律 —— 枚举里还有 Dhizuku（代码保留给将来的安装器），
        // 往枚举里加一条通道不该自动出现在用户面前。
        GrantMethodsInSettings.forEachIndexed { index, method ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = SettingsGrantDividerInset),
                    color = MiuixTheme.colorScheme.dividerLine,
                )
            }
            GrantCard(
                method = method,
                availability = availability[method],
                busy = busy == method,
                expired = method in invalidMethods,
                // 1.6.1：只有**首次**探测才画「正在连接…」。
                //
                // ## 为什么需要这个参数（实机抓到的闪烁）
                //
                // `probing` 在**每一次**复探时为真，而复探在本页有四条触发路径
                // （进页面 / ON_RESUME / binder 回调 / 宽限窗口兜底），
                // 每次点卡片之后也会再探一次。于是点一次 Root 卡，
                // 三张卡的按钮**同时**闪一下「正在连接…」再跳回来 ——
                // 录屏逐帧（`docs/t2-grant-card-ui-evidence/05-*.png`）看得非常清楚：
                // `frame36 授权 → frame37 正在连接… → frame60 授权`。
                //
                // 这是"我自己点了一下"和"整页在重新探测"混在一起造成的假象：
                // 用户点的是 Root，另外两张已经授权、状态根本没变，却跟着闪。
                // 首次探测（还没有任何结果，`availability` 为空）确实该显示
                // "正在检测"，因为它真的在等第一次结论；后续复探不该动文案。
                firstProbe = probing && availability.isEmpty(),
                onAction = { onGrantAction(method, availability[method]) },
            )
        }

        // ── ③（1.7.1 用户第 ④ 条：**整段删掉**）────────────────────────────
        //
        // 用户原话：
        // > 「设置中授权分组还有个**读取顺序**灰色小字，去除」
        //
        // ## 删掉的是什么
        //
        // 1.5.0 在这里留了一句 `settings_grant_footer`：
        //
        // > 「读取顺序：原生 → Shizuku → Root。每一级在降级前都会先确认是否已授权，
        // >  已授权就直接使用，不会再次弹出授权窗。三级都失败时显示「读取失败，
        // >  请检查授权器设置」。」
        //
        // 1.7.0 已经把「仅使用 Root 权限」那一行的副标题删了（见上面那段注释），
        // 这一句是**同一批文案的最后一条**：删掉之后，授权的八条信息全部由
        // **界面本身**表达（开关 = 策略，三张卡 = 通道状态），分组里零说明文字。
        //
        // ## 为什么连分隔线一起删（不是"只是不显示文本"）
        //
        // 原结构是「卡片 → 分隔线 → 说明文字」。说明删了而分隔线留着，卡片
        // 底部会多出一条**悬空的线**（它的存在只为分隔那段已经不存在的文字），
        // 视觉上像是"卡片被切了一半"。用户要的结果是
        // `SmallTitle("授权") + 卡片（开关 + 三张卡）`，所以③整块一起走。
        //
        // ## 信息去哪了（没有丢，只是不在这一页）
        //
        // - 「降级链」：`data/HybridFileRepository` 的类文档 + 该文件顶部注释，
        //   行为本身在仓库层，**不需要用户在设置页读懂**才能用；
        // - 「读取失败，请检查授权器设置」：`ALL_FAILED_MESSAGE` 是**运行时**
        //   的错误文案（读失败时出现在文件列表里），不是设置页的静态说明。
        //
        // 字符串资源 `settings_grant_footer` 保留在 `strings.xml`（不删资源）：
        // 与 `settings_root_only_summary_unavailable` 同一处理 —— 将来若有人问
        // 「原来那句读取顺序去哪了」，答案在资源文件和这里都能查到。
    }
}

/**
 * 设置页授权分组里展示的三张卡片（**顺序即用户原话的顺序**）。
 *
 * 「系统原生，Shizuku，Root」—— 这个顺序同时是**混合读取的降级顺序**，
 * 所以不做任何排序/过滤：用户从上往下读，正好就是读取链的顺序。
 *
 * `internal` 而不是 `private`：单测要断言"清单里没有 Dhizuku"、
 * 且"顺序与降级链一致"（与 `GrantMethodsUiTest` 对授权页的断言同一套口径）。
 */
internal val GrantMethodsInSettings: List<GrantMethod> = listOf(
    GrantMethod.NATIVE,
    GrantMethod.SHIZUKU,
    GrantMethod.ROOT,
)

/**
 * 一张授权卡片：图标 + **名称** + 状态图标 + 操作按钮。
 *
 * 1.6.1 用户原话：
 * > 「设置的授权里的三个**不要显示说明**，就是比如 *不可用 · 检测到…那里*，去掉；
 * > **选项都不置灰**，点击授权后尝试弹出授权就行，弹不出就弹不出不用管；
 * > **授权成功的对勾加粗**，**勾和锁图标的位置没有垂直居中**，修复」
 *
 * 于是这一行只剩三样东西：左端图标块、名称、右端（状态图标 + 按钮）。
 * **没有副标题** —— `summary = null`，`BasicComponent` 只剩标题一行。
 *
 * ## 为什么不用 `Card` 包一层（与授权页 `GrantMethodCard` 的区别）
 *
 * 授权页里每张卡是**独立卡片**（`Card + BasicComponent`），因为那一页要在卡片之间
 * 表现"选哪个"的层级。设置页里三张卡是**同一张 `SettingsCard` 的三行** ——
 * 这是 MIUI 设置页的标准形态（分组一张卡、行间细分隔线），也与本页其余分组一致。
 * 再包一层 `Card` 会出现"卡中卡"的双层圆角。
 *
 * ## 为什么操作按钮是"行内右对齐的小按钮"而不是整行可点
 *
 * 整行可点会让"看一眼状态"和"发起授权"变成同一个动作 —— 用户滑到这一行想读状态，
 * 手一抖就弹出了 Shizuku 授权窗。这正好是用户说的"不要重复授权"最怕的形态。
 * 所以状态是**只读图标**，唯一可点的是右侧那个明确的按钮。
 *
 * ## 「不置灰」的具体落点（1.6.1）
 *
 * 旧实现在"不可用"时把图标底色换成 `surfaceContainerHigh`、图标 tint 换成
 * `disabledOnSecondaryVariant`，视觉上整行像被禁用 —— 用户看到的正是这个
 * （Root 卡：灰底 + 灰钥匙），于是说"选项都不置灰"。
 *
 * 现在三张卡的图标块**一律** `primaryContainer` + `primary`，按钮**一律 enabled**。
 * 状态只由右端那一枚小图标表达（勾 / 信息 / 刷新 / 锁）—— 单一真值源，
 * 也正好让"对勾加粗"这条改动有明确的作用面。
 */
@Composable
private fun GrantCard(
    method: GrantMethod,
    availability: GrantAvailability?,
    busy: Boolean,
    /** 0.1.65：曾授权但当前探测失效 ⇒ 显示「授权失效」并给重新授权按钮。 */
    expired: Boolean,
    /**
     * 是否是**首次**探测（这一页还没拿到任何结论）。
     *
     * 与父级的 `probing` 分开是因为两者在界面上的含义完全不同：
     * - 本参数 = "还没探完，等一会儿"→ 状态位留空、按钮「正在连接…」；
     * - 后续复探（父级 `probing = true` 但已有结论）= "我在刷新，但你看到的
     *   结论仍然有效"→ **界面不动**。
     *
     * 合在一起就会在每次点卡片后让三张卡同时闪一下（见调用点的注释）。
     */
    firstProbe: Boolean,
    onAction: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val textStyles = MiuixTheme.textStyles

    // 只有 NeedsRequest（服务端**明确**说未授权）才点亮成主按钮。
    //
    // Available 时按钮仍可点，但走的是"已授权，无需再次授权"的提示分支
    // （见 `onGrantAction`）—— 这样它既不会消失（用户看不到任何操作入口会困惑），
    // 也不会真的弹窗。

    BasicComponent(
        title = stringResource(method.displayNameRes()),
        // 1.6.1：**整行副标题删掉**（用户「不要显示说明」）。
        //
        // `null` 而不是空串：Miuix 的 `BasicComponent` 对 `String?` 的 summary
        // 不做"空串也占一行"的处理，传 `null` 才是"这一行没有副标题"。
        summary = null,
        startAction = {
            Box(
                modifier = Modifier
                    .size(Dimens.grantIconBoxSize)
                    .clip(RoundedCornerShape(Dimens.grantIconCornerRadius))
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                GrantMethodIcon(
                    method = method,
                    contentDescription = null,
                    size = 22.dp,
                    tint = colors.primary,
                )
            }
            Spacer(Modifier.width(Dimens.sectionSpacing))
        },
        endActions = {
            // ## 垂直居中（1.6.1，用户「勾和锁图标的位置没有垂直居中」）
            //
            // 根因在**这里少了一层 `Row(verticalAlignment = CenterVertically)`**：
            // `BasicComponent` 的 `endActions` 是一个 `RowScope` 的内容槽，而它所在的
            // 那个 Row 用 `Alignment.Top`（已按 0.9.5-rc03 字节码核实：`ComponentKt`
            // 的 measure policy 里 `Alignment$Companion.getTop()` 直接喂给
            // `RowKt.rowMeasurePolicy`）。于是槽内的子项各自**顶对齐**：
            // 18dp 的状态图标贴着 30dp 按钮的上边缘，而外侧的 measure policy 又是
            // 按"整块 endActions 的水平中线"摆放的 —— 两套对齐叠加，
            // 图标看起来就比左边图标块的中心高出一截。
            //
            // 实机量到的正是这个（1080×2400 / 420dpi，改前 `before` 截图）：
            // ```text
            // 行1 图标块中心 y=1907.0   勾中心 y=1883.0   ← 偏上 24px
            // 行2 图标块中心 y=2062.0   勾中心 y=2037.0   ← 偏上 25px
            // ```
            // 加一层 `CenterVertically` 后两者同轴（改后 `after` 截图量到 Δ≤1px）。
            //
            // 授权页 `GrantScreen` 的 `endActions` 本来就写了这一层 —— 设置页当初漏了。
            Row(verticalAlignment = Alignment.CenterVertically) {
                // ── 1.7.0（用户第 ② 条）：状态图标与按钮**互斥** ──────────────
                //
                // 用户原话：
                // > 「三个授权方式**未授权时显示授权和锁图标**，**授权了只显示勾勾即可**，
                // > 勾勾进一步加粗」
                //
                // ## 改前：勾 + 「重新授权」按钮同时出现
                //
                // 实机 uiautomator dump（1.6.1）：
                // ```
                // '系统原生'  ✓  '重新授权'
                // 'Shizuku'   ✓  '重新授权'
                // 'Root'      🔒 '授权'
                // ```
                // 已授权的两行右边**同时**是"勾 + 按钮"。用户要的是互斥：有勾就不要再有按钮。
                //
                // ## 改后：两个分支，各自只出现一样东西
                //
                // | 状态 | 右端 |
                // |---|---|
                // | 已授权（`Available`） | **只有勾**（无锁、无按钮） |
                // | 其余（未授权 / 连接中 / 不可用） | **锁 + 「授权」按钮** |
                // | 首次探测中 / 请求中 | 留空（瞬态，避免闪） |
                //
                // ## 「已授权时不能重新授权」之后，万一授权被撤销了怎么办
                //
                // 这是本轮必须回答的问题（按钮消失 ≠ 通道没了），答案有**两层**：
                //
                // 1. **状态会自动回来**。撤销授权在 Android 上**不可能**在本应用前台时
                //    发生 —— 原生要在系统设置里关「所有文件访问权限」、Shizuku 要在
                //    Shizuku App 里关、Root 要在 MagiskSU 里撤回，三条都得先离开本应用。
                //    而本页有 `LifecycleEventEffect(ON_RESUME)`：回到前台就重新探测一次
                //    （见文件顶部「每次进入设置都刷新一遍」）。所以撤销后**回到设置页
                //    就已经是未授权**，锁和按钮自己回来。
                // 2. **勾本身可点，点了就复探**。给一条显式的逃生口：万一状态因为某种
                //    原因没刷新（例如 binder 回调被系统裁掉），点一下勾会走
                //    `onGrantAction` —— 而 `Available` 分支在那里是**前置返回**：
                //    只提示「已授权，无需再次授权」**并复探一次**，**绝不**弹授权窗。
                //    也就是说这个点击**永远**不会触发重复授权，正好绕开用户最怕的那件事
                //    （「注意不要重复授权（尤其是 Shizuku）」）。
                //
                // 注意点的是**勾这一枚 18dp 图标**，不是整行 —— 整行可点会回到
                // "想读状态却误触"的老问题（见 `GrantCard` 文档里那段）。
                val kind = settingsStatusKind(availability, firstProbe, busy)
                val granted = kind == SettingsStatusKind.Available
                val showExpired = expired && (
                    kind == SettingsStatusKind.NeedsRequest ||
                        kind == SettingsStatusKind.Unavailable
                    )

                if (granted) {
                    // 已授权：只有勾。可点 → 复探（见上面第 2 条的论证）。
                    CuIcon(
                        symbol = CuSymbols.check,
                        contentDescription = stringResource(R.string.settings_grant_status_available),
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = stringResource(R.string.settings_grant_status_available),
                            onClick = onAction,
                        ),
                        size = 18.dp,
                        tint = colors.primary,
                        weight = CuSymbolWeights.CheckStrong,
                    )
                } else {
                    // 未授权 / 连接中 / 不可用：锁 + 「授权」按钮。
                    //
                    // 0.1.65：曾授权但当前失效时，在状态区明确显示「授权失效」，
                    // 并把按钮文案切到「重新授权」（点击即重新发起授权）。
                    if (showExpired) {
                        Text(
                            text = stringResource(R.string.settings_grant_status_expired),
                            style = textStyles.footnote2,
                            color = colors.error,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    //
                    // 锁用「次级文字」墨色而不是 `disabledOnSecondaryVariant`：
                    // 「置灰」是**控件被禁用**的语义，而这一行是可点的（用户明确要求
                    // 全部可点）；锁在这里表达的是"这个通道当前没通"，属于状态描述。
                    AnimatedContent(
                        targetState = kind,
                        transitionSpec = {
                            fadeIn(animationSpec = Motion.standard(Motion.ContentFade)) togetherWith
                                fadeOut(animationSpec = Motion.standard(Motion.StateChange / 2))
                        },
                        label = "settingsGrantStatus-${method.name}",
                    ) { k ->
                        when (k) {
                            // 探测中 / 请求中：留空。这两种都是几十毫秒的瞬态，
                            // 画一个会消失的锁只会让三张卡一起闪。
                            SettingsStatusKind.Provisioning -> Spacer(Modifier.size(18.dp))

                            // 连接中：binder 还在路上（实测 ~4ms，宽限 3s）。
                            // 也画锁 —— 此刻**确实**还没拿到授权，锁是诚实的；
                            // 区别交给按钮（「正在连接…」）。
                            SettingsStatusKind.Connecting,
                            SettingsStatusKind.NeedsRequest,
                            SettingsStatusKind.Unavailable,
                            -> CuIcon(
                                symbol = CuSymbols.lock,
                                contentDescription = null,
                                size = 18.dp,
                                tint = colors.onSurfaceVariantSummary,
                            )

                            // `granted == true` 时走上面那个分支，到不了这里。
                            // 写出来是因为 Kotlin 的 `when` 要求穷尽 —— 而不是
                            // 一个"理论上可达"的死分支。
                            SettingsStatusKind.Available -> Spacer(Modifier.size(18.dp))
                        }
                    }
                    Spacer(Modifier.width(Dimens.tightSpacing))

                    // 操作按钮**就在这一行**（右端），而不是另起一行：
                    // 三张卡各占两行会把分组撑成 6 行高，与设置页其余分组的紧凑形态不一致。
                    //
                    // 但它**不是**整行点击的一部分（`BasicComponent` 的 `onClick = null`）——
                    // 用户滑到这一行想读状态时不会误触发授权弹窗，这正是"不要重复授权"最怕的形态。
                    //
                    // ## `enabled` 恒为 true（1.6.1「选项都不置灰」）
                    //
                    // 旧实现把"正在连接 / 正在探测 / 正在请求"三档都翻译成 disabled，
                    // Miuix 自己会算禁用色 ⇒ 灰按钮 = "置灰"。用户要的是**任何一档都能点**：
                    // 点了就试，试不出来就算了。
                    //
                    // 重入仍然被挡住 —— 但不靠视觉禁用，而是 `onGrantAction` 顶部的
                    // `if (busy != null) return`：连点两下不会并发两次 `su` fork。
                    // ## 按钮颜色：**三张卡一律 primary**（1.7.1 用户第 ④ 条）
                    //
                    // 用户原话：
                    // > 「还有**三个授权通道的授权按钮颜色统一**」
                    //
                    // ## 改前为什么会出现三种颜色
                    //
                    // 旧写法是 `if (needsRequest) buttonColorsPrimary() else buttonColors()`：
                    //
                    // - 原生通道在这里**永远**是 `NeedsRequest`（`NativePermissionPolicy`
                    //   只有 Available / NeedsRequest 两档）⇒ 主色蓝；
                    // - Shizuku 已授权 ⇒ 走 `if (granted)` 分支**没有按钮**；
                    //   但它一旦不是 Available（binder 未起 / 连接中）就落到 `else`
                    //   ⇒ `secondaryVariant`（中性灰底 + 深灰字）；
                    // - Root 不可用 ⇒ 同样落到 `else` ⇒ 灰底。
                    //
                    // 于是实机上看到的是「原生 = 蓝、Shizuku/Root = 灰」——用户说的
                    // "颜色不统一"就是这个。**而且灰底恰好是库的"次要按钮"色**，
                    // 在一列三个同构的行里读起来像"这两个是禁用的"，
                    // 与 1.6.1 已经定下来的「选项都不置灰」自相矛盾。
                    //
                    // ## 为什么统一到 `buttonColorsPrimary()` 而不是统一到次要色
                    //
                    // 三个按钮**语义相同**：都是"这个通道现在能做的下一步动作"。
                    // 本页其他主按钮（关于页的入口、授权页的确认按钮）也一律
                    // `buttonColorsPrimary()`，与它们同色才是一页之内的一致。
                    // 而且这三张卡的图标块本来就是 `primaryContainer` + `primary`，
                    // 主色按钮让"图标 → 动作"连成一条线。
                    //
                    // ## ⚠️ Root 卡不可用时**仍是可点的**（1.6.1 已定，别改回去）
                    //
                    // `Button` 不传 `enabled` ⇒ 恒 true ⇒ 永远拿 `color`（primary），
                    // **不会**掉到 `disabledColor`。也就是说：不可用的 Root 卡上
                    // 那个「授权」按钮是**实心主色、可点**的 —— 点了就真的试一次
                    // `su`，弹不出提权框就静默收场（见 `attemptGrant`）。
                    //
                    // 这条正是守门测试 `the grant cards are never rendered as disabled`
                    // 钉的东西：颜色统一**不能**靠"把不可用档画成禁用色"实现。
                    //
                    // 0.1.65：按钮改走与授权页共用的 [GrantActionButton]：
                    // 真正的按压缩放 / 透明度弹簧 + 标签切换淡换，替换旧实现里
                    // 那枚「非待授权状态恒缩到 0.97」的静态缩放。
                    GrantActionButton(
                        text = stringResource(method.actionLabel(firstProbe, busy, showExpired)),
                        onClick = onAction,
                        compact = true,
                    )
                }
            }
        },
        // 行本身**不可点**（见上面的说明）：状态只读，动作只走右侧按钮。
        onClick = null,
        enabled = true,
        insideMargin = PaddingValues(
            horizontal = Dimens.cardInsidePadding,
            vertical = Dimens.tightSpacing,
        ),
    )
}

/** 设置页卡片上的状态图标四态（比授权页少一档"已选中"）。 */
private enum class SettingsStatusKind {
    Provisioning,
    Available,
    NeedsRequest,
    Connecting,
    Unavailable,
}

/**
 * 状态图标四态的判定。
 *
 * @param firstProbe **首次**探测（还没有任何结论）。只有它会让状态位留空 ——
 *   后续复探（`probing == true` 但已有结论）必须保持原图标不动，
 *   否则点一下卡片的代价是三张卡同时闪一次（见 `GrantCard` 的调用点注释）。
 * @param busy 这一张卡正在发起授权：图标也留空（`AnimatedContent` 的空档期
 *   比"勾突然变刷新"更安静）。
 */
private fun settingsStatusKind(
    availability: GrantAvailability?,
    firstProbe: Boolean,
    busy: Boolean,
): SettingsStatusKind = when {
    firstProbe || busy || availability == null -> SettingsStatusKind.Provisioning
    availability is GrantAvailability.Available -> SettingsStatusKind.Available
    availability is GrantAvailability.NeedsRequest -> SettingsStatusKind.NeedsRequest
    availability is GrantAvailability.Connecting -> SettingsStatusKind.Connecting
    else -> SettingsStatusKind.Unavailable
}

/**
 * 卡片的副标题 —— **1.6.1 起不再使用**（用户「不要显示说明…去掉」）。
 *
 * 保留这个函数与它的四档映射仍然有意义：它是"状态 → 一句话"的**唯一真值映射**，
 * 而现在的界面只画图标不画文字。删掉它会让 `GrantAvailability.四档 → 图标四档`
 * 的对应关系只剩 `settingsStatusKind` 一处，看起来更干净 —— 但那两件事不是同一件：
 *
 * - `settingsStatusKind` 决定**画哪个图标**（勾 / 信息 / 刷新 / 锁）；
 * - 本函数决定**怎么用一句话说清**（例如「不可用 · 检测到 /system/xbin/su，但当前
 *   应用无权执行它」）。
 *
 * 用户这次要求的是"界面上不要有这行字"，不是"以后都不许把它说出来"。
 * 一句可读的原因仍然是排查问题的唯一线索（`Unavailable.reason` 里带着具体路径），
 * 而按钮点击已经改成静默 —— 如果连这个函数一起删掉，那些原因就再也没有任何
 * 出口能读到。所以这里把它**降级为 `internal` 并在文档里标注"当前无 UI 调用点"**，
 * 由单测钉住它仍然覆盖四档。
 *
 * 与授权页 `GrantMethod.summaryText` 同一口径 —— 用户最需要读的是"现在什么状态、
 * 为什么"，而不是"这个通道理论上能干什么"。所以：
 * - 已授权 → 只写「已授权」（能力说明在这里是噪音）；
 * - 待授权 → 「未授权 · 一句能力边界」（告诉他点了会发生什么）；
 * - 连接中 → 「正在连接服务 · 稍候即可，无需重新授权」（**这句是"不重复授权"的文案落点**）；
 * - 不可用 → 只写具体原因（"未安装 Shizuku" / "su 存在但当前应用无权执行"）。
 */
@Composable
internal fun GrantMethod.settingsSummary(
    availability: GrantAvailability?,
    probing: Boolean,
    busy: Boolean,
): String = when {
    busy -> stringResource(R.string.grant_requesting)
    probing || availability == null -> stringResource(R.string.settings_grant_status_probing)
    availability is GrantAvailability.Available ->
        stringResource(R.string.settings_grant_status_available)

    availability is GrantAvailability.NeedsRequest ->
        stringResource(R.string.settings_grant_status_needs_request) +
            " · " + stringResource(summaryRes())

    availability is GrantAvailability.Connecting ->
        stringResource(R.string.settings_grant_status_connecting) + " · 稍候即可，无需重新授权"

    availability is GrantAvailability.Unavailable ->
        stringResource(R.string.settings_grant_status_unavailable, availability.reason)

    else -> stringResource(summaryRes())
}

/**
 * 按钮文案。
 *
 * ## 1.7.0（用户第 ② 条）：已授权那一档**再也没有按钮**
 *
 * 用户原话：「授权了**只显示勾勾即可**」。所以 `Available` 档不再需要「重新授权」
 * 这个文案 —— 那个分支现在只剩一枚勾（见 `GrantCard` 的 endActions）。
 * 保留 `settings_grant_action_renew` 字符串资源（不删），理由见下。
 *
 * ## 其余四档（1.6.1「选项都不置灰」后的口径，未变）
 *
 * | 状态 | 文案 | 为什么 |
 * |---|---|---|
 * | 未探完 / 请求中 | 「正在连接…」 | 明确"在等"，不是"按钮坏了" |
 * | 待授权 | 「授权」 | 会真的发起授权 |
 * | 连接中 | 「正在连接…」 | 试一次没意义（binder 还在路上），但按钮**仍可点** |
 * | 不可用 · 原生 | 「去授权」 | 跳系统设置是唯一可行的下一步 |
 * | 不可用 · 特权 | 「授权」 | 1.6.1 起就是**再试一次**（弹不出静默） |
 *
 * 注意**没有** `availability` 参数了：自 1.7.0 起 `Available` 一档根本走不到这里
 * （调用点的 `if (granted)` 已经把它分走），留着参数会让人以为这里还要处理它。
 */
@Composable
private fun GrantMethod.actionLabel(
    firstProbe: Boolean,
    busy: Boolean,
    expired: Boolean = false,
): Int = when {
    busy -> R.string.settings_grant_action_waiting
    firstProbe -> R.string.settings_grant_action_waiting
    expired -> R.string.settings_grant_action_renew
    this == GrantMethod.NATIVE -> R.string.settings_grant_action_open_settings
    else -> R.string.settings_grant_action_request
}

/** 通道中文名（设置页文案；与授权页的 `displayName()` 同名同义，各自 `private`）。 */
private fun GrantMethod.displayNameRes(): Int = when (this) {
    GrantMethod.NATIVE -> R.string.settings_grant_native_name
    GrantMethod.SHIZUKU -> R.string.settings_grant_shizuku_name
    GrantMethod.DHIZUKU -> R.string.settings_grant_shizuku_name
    GrantMethod.ROOT -> R.string.settings_grant_root_name
}

/**
 * 通道的一句话能力边界。
 *
 * 只被 [settingsSummary] 用到（1.6.1 起界面上不再显示），理由见那个函数的注释。
 */
private fun GrantMethod.summaryRes(): Int = when (this) {
    GrantMethod.NATIVE -> R.string.settings_grant_native_summary
    GrantMethod.SHIZUKU -> R.string.settings_grant_shizuku_summary
    GrantMethod.DHIZUKU -> R.string.settings_grant_shizuku_summary
    GrantMethod.ROOT -> R.string.settings_grant_root_summary
}

// 0.1.65：通道图标统一改走 `ui/grant/GrantWidgets.kt` 的 [GrantMethodIcon]。

/** 卡片内分隔线距左沿的距离（与行内图标列对齐，不压到图标左边界）。 */
private val SettingsGrantDividerInset = Dimens.cardInsidePadding
