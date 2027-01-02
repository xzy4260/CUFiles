package com.cufiles.ui.remote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.RemoteProbe
import com.cufiles.data.remote.RemoteProbeRunner
import com.cufiles.data.remote.SecureCredentialStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 表单状态的**可组合持有者**。
 *
 * ## 为什么需要这一层（而不是让外壳直接持有 [RemoteFormState]）
 *
 * 1. [RemoteFormState] 是纯 Kotlin 类，**不带 Compose 快照状态** —— 直接持有它，
 *    字段改动不会触发重组。因此这里用一个 `revision` 计数器把它桥接成可观察的；
 * 2. "保存"要把凭证先写进 Keystore 再把 ref 写回配置，这条流程只在 UI 层调
 *    （`SecureCredentialStore` 需要 Context 之外的顺序保证），外壳不该重复实现。
 *
 * ## 为什么不把 40 个字段各镜像成一个 `mutableStateOf`
 *
 * 那样极易漏一个（漏了的表现是"这个框输入没反应"，而且极难定位）。
 * 计数器方案只有一个真值源：`revision` 变了 ⇒ 整个表单重组 ⇒ 所有 `get()` 读到新值。
 * 代价是"改一个字段触发整表单重组"，但本表单字段数以十计、每帧只渲染可见项
 * （`LazyColumn`），实测无感。
 */
@Stable
class RemoteFormHandle internal constructor(
    initial: RemoteConfig,
    val isNew: Boolean,
    initialCredentials: RemoteCredentials,
    lastVisitedPath: String?,
    private val onPersist: (RemoteConfig, RemoteCredentials) -> RemoteConfig?,
) {
    /** 纯逻辑状态机（所有"改一个字段连带改什么"的规则）。 */
    internal val state = RemoteFormState(
        initial = initial,
        initialCredentials = initialCredentials,
        isNew = isNew,
        lastVisitedPath = lastVisitedPath,
    )

    /**
     * 快照版本号（见类注释：这是唯一驱动重组的信号）。
     */
    var revision by mutableStateOf(0)
        private set

    /** 当前配置（读它之前先读 [revision]，重组才会被触发）。 */
    val config: RemoteConfig
        get() {
            @Suppress("UNUSED_EXPRESSION")
            revision
            return state.config
        }

    val title: String get() = state.title

    // Miuix renders the dialog in its own composition. Let it subscribe to the actual report.
    var probeReport by mutableStateOf<RemoteProbe.Report?>(null)
        private set

    private var probeJob: Job? = null

    fun testConnection(scope: CoroutineScope, context: android.content.Context, onResult: ((RemoteProbe.Report) -> Unit)?) {
        if (probeJob?.isActive == true) return
        val snapshot = config
        val login = credentials
        edit { startProbe(snapshot.urlFor()) }
        probeJob = scope.launch {
            val report = RemoteProbeRunner.run(context, snapshot, login, onUpdate = { index, status, detail ->
                // The runner calls this from IO. Return to the form's scope and ignore late steps.
                launch {
                    if (state.probeReport?.running == true) edit { updateProbeStep(index, status, detail) }
                }
            })
            edit { applyProbeFinished(report) }
            onResult?.invoke(report)
        }
    }

    fun dismissTest() {
        probeJob?.cancel()
        probeJob = null
        edit { dismissProbeReport() }
    }

    val canSave: Boolean
        get() {
            revision
            return state.canSave
        }

    val missingFields: List<String>
        get() {
            revision
            return state.missingFields
        }

    val unsupportedReason: String?
        get() {
            revision
            return state.unsupportedReason
        }

    val credentialSummary: String
        get() {
            revision
            return state.credentialSummary
        }

    /** 编辑时需要先读一次已保存的凭证（由 [rememberRemoteFormHandle] 完成）。 */
    val credentials: RemoteCredentials
        get() {
            revision
            return state.credentials
        }

    /** 任何 setter 之后都要调它（内部自动做，外部一般不用直接调）。 */
    internal fun bump() {
        probeReport = state.probeReport
        revision++
    }

    /**
     * 保存：**先凭证、后配置**。
     *
     * @param onSaved 成功后的回调（参数是真正落盘的配置）。
     */
    fun save(onSaved: (RemoteConfig) -> Unit) {
        val prepared = state.prepareSave() ?: run {
            bump()
            return
        }
        val persisted = onPersist(prepared, state.credentials)
        if (persisted == null) {
            // 凭证写不进 Keystore：必须让用户知道，不能静默保存一条"没密码"的配置。
            state.setSaveFailure("凭证未能写入安全存储，请重试")
            bump()
            return
        }
        state.onSaved(persisted.credentialRef ?: "")
        bump()
        onSaved(persisted)
    }

    /** 删除这条配置（同时清掉它的凭证）。 */
    fun delete(onDeleted: () -> Unit) {
        val target = state.config
        RemoteStoreStore.remove(target.id)
        onDeleted()
    }

    /** 所有 UI 交互的统一入口（改完自动 bump）。 */
    internal inline fun edit(block: RemoteFormState.() -> Unit) {
        state.block()
        bump()
    }
}

/**
 * 创建（并记住）一个表单持有者。
 *
 * - `initial` 变化时重建（编辑不同条目不能串状态）；
 * - 编辑态会**从 Keystore 读一次凭证**，让"密码已保存"的提示是真的；
 *   但读到的密码**不会**回填到输入框（那是安全反模式：一打开界面就把明文
 *   放进 TextField，输入法 / 剪贴板 / 截图都能拿到）。界面显示"已保存（留空不修改）"。
 */
@Composable
fun rememberRemoteFormHandle(
    initial: RemoteConfig,
    isNew: Boolean = true,
    lastVisitedPath: String? = null,
): RemoteFormHandle {
    val savedCredentials = remember(initial.credentialRef) {
        if (isNew) RemoteCredentials() else (SecureCredentialStore.load(initial.credentialRef) ?: RemoteCredentials())
    }
    return remember(initial.id, isNew) {
        RemoteFormHandle(
            initial = initial,
            isNew = isNew,
            initialCredentials = savedCredentials,
            lastVisitedPath = lastVisitedPath,
            onPersist = { config, credentials ->
                RemoteStoreStore.upsertWithCredentials(config, credentials, replace = true)
            },
        )
    }
}

/**
 * **临时连接**用的表单持有者（不落 [RemoteStoreStore]）。
 *
 * 与 [rememberRemoteFormHandle] 的区别只有一处：保存 / 连接时**不写存档**。
 * 用户原话是"连接就连过去，并也同步显示在侧拉栏的后台连接分组" ——
 * 那是"连一次"，不是"存成一条网络存储"。若走 [RemoteStoreStore]，下次启动时
 * 侧栏的「网络」分组里会凭空多出一条"临时连接"，与用户的心智模型不符。
 *
 * @param onConnect 表单点"连接"时调用：真正建立后台连接并导航。
 */
@Composable
fun rememberTemporaryFormHandle(
    initial: RemoteConfig,
    onConnect: (RemoteConfig, RemoteCredentials) -> Unit,
): RemoteFormHandle {
    val scope = rememberCoroutineScope()
    return remember(initial.id) {
        RemoteFormHandle(
            initial = initial,
            isNew = true,
            initialCredentials = RemoteCredentials(),
            lastVisitedPath = null,
            // 不落盘：把凭证合并进内存配置（`credentialState` 是布尔，给校验用），
            // 然后交给 onConnect 去真连。
            onPersist = { config, credentials ->
                onConnect(config, credentials)
                config.copy(credentialState = credentials.state())
            },
        )
    }
}
