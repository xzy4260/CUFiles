package com.cufiles.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.cufiles.data.PrivilegeLog

/**
 * 发起网络连接前的**快速预检**：设备当前有没有可用的网络。
 *
 * ## 为什么值得单独一个对象
 *
 * 网络存储最常见的失败是「地址 / 端口 / 密码填错了」—— 但同样常见、而且
 * **用户完全无法自查**的一类是「手机现在根本没有网络」或「连的是访客 Wi-Fi，
 * 不允许访问局域网」。没有预检时，这两种情况都会表现成「连接超时（10 秒）」，
 * 用户于是去改密码、改端口，全都无效。
 *
 * 有了它，我们能在**发起连接之前**给出准确结论，省掉那 10 秒，也省掉用户
 * 一轮错误的排查。这正是 `AndroidManifest.xml` 里申请 `ACCESS_NETWORK_STATE`
 * 的唯一理由（见那里的注释）。
 *
 * ## 它**只**做一件事：报告"有没有网"
 *
 * 它**不**判断：
 * - 目标主机可达性（那要真连，正是 `connect()` 的事）；
 * - 是不是同一局域网（Android 没有可靠的 API 判断"这台设备能不能访问 192.168.x.x"，
 *   猜错的代价是误报"不能连接"，比不判断更糟）；
 * - 计费网络 / VPN 状态（对文件管理器的用户没有可行动的含义）。
 *
 * ## 失败时**放行**（fail-open）
 *
 * 预检拿不到结论（`ConnectivityManager` 为 null、权限被拒、API 差异）时返回
 * [NetworkStatus.Unknown]，调用方**继续尝试连接**。
 * 理由：预检是个优化，不是安全边界 —— 误报"没有网络"会让用户在一个**能用**的
 * 网络下完全无法使用网络存储，那比省掉 10 秒超时糟得多。
 */
object NetworkAvailability {

    /** 一次预检的结论。 */
    enum class NetworkStatus {
        /** 有可用网络（Wi-Fi / 蜂窝 / 以太网 / VPN 任一）。 */
        Available,

        /** **明确**没有可用网络。 */
        Unavailable,

        /** 拿不到结论（无 Context / 无权限 / API 不支持）。**调用方应继续尝试**。 */
        Unknown,
        ;

        /** 是否应当**阻止**发起连接（只有明确不可用才阻止）。 */
        val blocksConnection: Boolean get() = this == Unavailable
    }

    /**
     * 读取当前网络状态。
     *
     * 走 `ConnectivityManager.getNetworkCapabilities(activeNetwork)`（API 23+），
     * 而不是已废弃的 `getActiveNetworkInfo()`：后者在 API 29 起被标记 deprecated，
     * 且在多网络（Wi-Fi + 蜂窝同时在线）时给出的结论不可靠。
     *
     * @param context 任意 Context；`null` 返回 [NetworkStatus.Unknown]。
     */
    fun read(context: Context?): NetworkStatus {
        if (context == null) return NetworkStatus.Unknown
        return try {
            val manager = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return NetworkStatus.Unknown
            val network = manager.activeNetwork ?: return NetworkStatus.Unavailable
            val capabilities = manager.getNetworkCapabilities(network)
                ?: return NetworkStatus.Unavailable
            val usable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            if (usable) NetworkStatus.Available else NetworkStatus.Unavailable
        } catch (t: Throwable) {
            // 权限缺失 / 服务不可用 / ROM 差异：一律 fail-open。
            PrivilegeLog.warn(TAG, "网络状态预检失败（将照常尝试连接）", t)
            NetworkStatus.Unknown
        }
    }

    /**
     * 预检失败时给用户的文案；[NetworkStatus.Available] / [Unknown] 返回 `null`
     * （= 没有理由阻止连接）。
     */
    fun blockingMessage(status: NetworkStatus): String? = when (status) {
        NetworkStatus.Unavailable -> "当前没有可用的网络连接，请先连接 Wi-Fi 或移动网络"
        else -> null
    }

    private const val TAG = "NetworkAvail"
}
