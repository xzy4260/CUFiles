package com.cufiles.data.remote

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * 一条 `PROPFIND` 结果（WebDAV 客户端的中间表示）。
 *
 * 保留原始 `href` 而不是直接给协议层路径：href 的形态（绝对 URL / 绝对路径 /
 * 百分号编码）要由客户端按自己的基路径去剥，剥的规则集中在
 * `WebDavRemoteClient.DavEntry.toRemoteEntry()` 一处。
 */
internal data class DavEntry(
    val href: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val displayName: String? = null,
)

/**
 * `WWW-Authenticate: Digest …` 挑战参数（RFC 7616 / RFC 2617）。
 *
 * ## 为什么这值得单独实现
 *
 * 很多 NAS（群晖、部分 Apache 配置、企业内网的 IIS）**只接受 Digest**，
 * Basic 一律 401。而用户在界面上没法从"Basic / Digest"两个词里判断该选哪个 ——
 * 所以表单默认是"自动嗅探"，嗅探的结果就是本类解析出来的。
 *
 * ## 支持的参数
 *
 * `realm` / `nonce` / `qop` / `algorithm` / `opaque` / `charset` / `stale`。
 * 未实现的：`userhash`（RFC 7616 的可选扩展，极少见）—— 解析出来但忽略。
 */
internal data class DigestChallenge(
    val realm: String,
    val nonce: String,
    val qop: String?,
    val algorithm: String,
    val opaque: String?,
    val charset: String?,
) {

    val supportsQop: Boolean get() = !qop.isNullOrBlank()

    /** 从 `qop="auth,auth-int"` 里挑一个我们支持的（只实现 `auth`）。 */
    val chosenQop: String? get() = qop?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }

    companion object {
        /**
         * 解析 `WWW-Authenticate` 头。
         *
         * 手写而不是用正则库：参数值是**带引号的字符串**，里面可以有逗号与转义引号
         * （`realm="My \"DAV\" server"`），正则在这上面必然出错。这里用一个小状态机。
         *
         * @return 解析成功返回挑战；头不是 Digest 或缺少 `realm`/`nonce` 时返回 `null`。
         */
        fun parse(header: String?): DigestChallenge? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("Digest", ignoreCase = true)) return null
            val body = trimmed.substring("Digest".length).trim()
            val params = parseParams(body)
            val realm = params["realm"] ?: return null
            val nonce = params["nonce"] ?: return null
            return DigestChallenge(
                realm = realm,
                nonce = nonce,
                qop = params["qop"],
                algorithm = params["algorithm"] ?: "MD5",
                opaque = params["opaque"],
                charset = params["charset"],
            )
        }

        /**
         * 把 `key=value, key="quoted value"` 拆成 Map。
         *
         * 状态机处理三件事：引号内的逗号不算分隔符、`\"` 转义、空白容错。
         * 一个参数解析失败不影响其余参数（服务器实现差异很大）。
         */
        internal fun parseParams(raw: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            var index = 0
            while (index < raw.length) {
                // 跳过分隔符与空白。
                while (index < raw.length && (raw[index] == ',' || raw[index].isWhitespace())) index++
                val keyStart = index
                while (index < raw.length && raw[index] != '=' && raw[index] != ',') index++
                if (index >= raw.length || raw[index] != '=') {
                    // 没有 `=` 的段（例如 `stale`）：跳过。
                    if (index < raw.length && raw[index] == ',') index++
                    continue
                }
                val key = raw.substring(keyStart, index).trim().lowercase()
                index++ // 跳过 '='
                while (index < raw.length && raw[index] == ' ') index++
                val value = StringBuilder()
                if (index < raw.length && raw[index] == '"') {
                    index++
                    var closed = false
                    while (index < raw.length) {
                        val ch = raw[index]
                        if (ch == '\\' && index + 1 < raw.length) {
                            value.append(raw[index + 1])
                            index += 2
                            continue
                        }
                        if (ch == '"') {
                            closed = true
                            index++
                            break
                        }
                        value.append(ch)
                        index++
                    }
                    if (!closed) {
                        // 引号没闭合：当作"到行尾为止"，不丢弃这个参数。
                    }
                } else {
                    while (index < raw.length && raw[index] != ',') {
                        value.append(raw[index])
                        index++
                    }
                }
                if (key.isNotEmpty()) result[key] = value.toString().trim()
            }
            return result
        }
    }
}

/**
 * HTTP Digest 认证的 `Authorization` 头生成器（RFC 7616 / RFC 2617）。
 *
 * ## 为什么需要它（不是"顺手实现一下"）
 *
 * Basic 在 WebDAV 世界里不是唯一选项：IIS 与不少 Apache 配置默认**只开 Digest**
 * （因为 Basic 明文传密码）。用户规格表的认证方式一栏里有 Digest，如果只写一个
 * 枚举而不实现，那就是"选项存在但选了就用不了"。
 *
 * ## 算法覆盖
 *
 * | `algorithm` | 支持 | 备注 |
 * |---|---|---|
 * | `MD5`（默认） | ✅ | 最常见的形态 |
 * | `MD5-sess` | ✅ | `HA1 = MD5(MD5(user:realm:pass):nonce:cnonce)` |
 * | `SHA-256` | ✅ | RFC 7616 |
 * | `SHA-256-sess` | ✅ | 同上，session 变体 |
 *
 * ## 纯函数的好处
 *
 * RFC 7616 的示例有**确定性向量**（`Mufasa:Circle Of Life` 那个），因此
 * 这段实现能被单测逐字节钉死 —— 不像网络行为那样只能靠"连一台真 NAS 试试"。
 * 签名错的 Digest 表现为一个 401，用户会以为是密码错了。
 */
internal object DigestAuth {

    /** 生成一次 `Authorization: Digest …` 的值（**不含**前缀）。 */
    internal fun authorization(
        challenge: DigestChallenge,
        username: String,
        password: String,
        method: String,
        uri: String,
        nonceCount: Int = 1,
        cnonce: String = randomCnonce(),
    ): String {
        val algorithm = challenge.algorithm.ifBlank { "MD5" }
        val hashName = hashNameFor(algorithm)
        val session = algorithm.endsWith("-sess", ignoreCase = true)
        val ha1Base = hash("$username:${challenge.realm}:$password", hashName)
        val ha1 = if (session) hash("$ha1Base:${challenge.nonce}:$cnonce", hashName) else ha1Base
        val ha2 = hash("$method:$uri", hashName)
        val qop = challenge.chosenQop
        val nc = "%08x".format(nonceCount)
        val response = if (qop != null) {
            hash("$ha1:${challenge.nonce}:$nc:$cnonce:$qop:$ha2", hashName)
        } else {
            hash("$ha1:${challenge.nonce}:$ha2", hashName)
        }
        return buildString {
            append("Digest ")
            append("username=\"").append(escape(username)).append("\", ")
            append("realm=\"").append(escape(challenge.realm)).append("\", ")
            append("nonce=\"").append(escape(challenge.nonce)).append("\", ")
            append("uri=\"").append(escape(uri)).append("\", ")
            append("algorithm=").append(algorithm).append(", ")
            if (qop != null) {
                append("qop=").append(qop).append(", ")
                append("nc=").append(nc).append(", ")
                append("cnonce=\"").append(cnonce).append("\", ")
            }
            append("response=\"").append(response).append("\"")
            challenge.opaque?.let { append(", opaque=\"").append(escape(it)).append("\"") }
        }
    }

    /** `algorithm` → JCA 的摘要名。 */
    internal fun hashNameFor(algorithm: String): String = when {
        algorithm.startsWith("SHA-256", ignoreCase = true) -> "SHA-256"
        algorithm.startsWith("SHA-512-256", ignoreCase = true) -> "SHA-512/256"
        else -> "MD5"
    }

    /** 摘要 → 小写十六进制。 */
    internal fun hash(value: String, algorithm: String = "MD5"): String {
        val digest = MessageDigest.getInstance(algorithm).digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 生成一个随机的 cnonce（16 字节 → base64）。 */
    internal fun randomCnonce(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    /** 引号内的转义（服务器要的是 `\"`）。 */
    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
