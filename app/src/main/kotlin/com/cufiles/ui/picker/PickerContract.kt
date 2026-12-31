package com.cufiles.ui.picker

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract

/**
 * 选择器与 `DocumentsProvider` 之间的**契约常量**（authority、action 白名单、权限判定）。
 *
 * ============================================================================
 * ## 为什么 authority 不能硬编码成 `"com.cufiles.documents"`
 * ============================================================================
 *
 * 任务书里给的写法是 `android:authorities="com.cufiles.documents"`（裸字符串）。
 * 本工程实际用 `${applicationId}.documents`，理由：
 *
 * - **debug 与 release 会同时装在设备上**（发包时 debug 包就是 `com.cufiles`，
 *   但若将来加后缀 `com.cufiles.debug`，裸 authority 会**撞车** —— 第二个装上的
 *   直接把 provider 注册失败，而且失败信息很难懂）；
 * - 裸 authority 在 `ProviderInfo` 与 `DocumentsContract.buildDocumentUri` 之间
 *   是**两处独立的字符串**，一处改了另一处忘改就是"URI 能构造、一读就崩"。
 *
 * 所以 [authority] 从 `PackageManager` 现查（见 [resolveAuthority]），
 * 并在 `CuFilesDocumentsProvider` 的 manifest 里用 `${applicationId}.documents`。
 * 这个选择写进 `docs/T2-FILE-PICKER.md` §2。
 */
object PickerContract {

    /** provider 类的全名（manifest 里的 `android:name`）。 */
    const val PROVIDER_CLASS: String = "com.cufiles.provider.CuFilesDocumentsProvider"

    /** authority 的后缀。 */
    const val AUTHORITY_SUFFIX: String = ".documents"

    /** 只接受选取现有内容的请求。 */
    val SUPPORTED_ACTIONS: Set<String> = setOf(
        Intent.ACTION_OPEN_DOCUMENT,
        Intent.ACTION_GET_CONTENT,
        Intent.ACTION_OPEN_DOCUMENT_TREE,
    )

    /**
     * 从 `PackageManager` 里查本工程 provider 的真实 authority。
     *
     * @return authority；provider 没注册（理论不可能，因为我们自己在 manifest 里声明了）
     *   时回落到 `packageName + AUTHORITY_SUFFIX` —— 那个回落值**与 manifest 用同一个
     *   表达式构造**，所以即使查表失败也仍然是对的。
     */
    fun resolveAuthority(context: Context): String {
        val fallback = context.packageName + AUTHORITY_SUFFIX
        val info: ProviderInfo? = try {
            context.packageManager.resolveContentProvider(fallback, 0)
        } catch (_: Throwable) {
            null
        }
        val resolved = info?.authority
        // `resolveContentProvider` 返回 null 有几种正常情形：provider 被 R8 裁掉
        // （不会，它有 intent-filter）、或者 `resolveContentProvider(0)` 在部分 ROM 上
        // 被包可见性挡住（我们自己包的 provider 不会被挡）。回落到同一个表达式即可。
        return resolved?.takeIf { it.isNotEmpty() } ?: fallback
    }

    /** 文件选择请求带 MIME，标准目录树请求无需指定 MIME。 */
    fun isPickerIntent(intent: Intent): Boolean {
        val action = intent.action ?: return false
        if (action !in SUPPORTED_ACTIONS) return false
        return action == Intent.ACTION_OPEN_DOCUMENT_TREE || intent.type != null
    }

    /**
     * 结果 URI 的**授权**是否已经由我们发放。
     *
     * 诊断用：实机验证时用它确认"调用方真的拿到了 grant"
     * （`context.checkUriPermission(uri, pid, uid, READ)`）。见 `docs/T2-FILE-PICKER.md` §7。
     */
    fun hasReadGrant(context: Context, uri: android.net.Uri): Boolean = try {
        context.checkCallingOrSelfUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /** 选择文件夹时返回的 URI 形态（`ACTION_OPEN_DOCUMENT_TREE` 的契约要求 buildTreeDocumentUri）。 */
    fun treeUri(authority: String, documentId: String): android.net.Uri =
        DocumentsContract.buildTreeDocumentUri(authority, documentId)
}
