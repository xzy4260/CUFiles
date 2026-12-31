package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [S3Signer] 的测试 —— **用 AWS 官方文档的测试向量逐字节验证**。
 *
 * ## 为什么这组测试不可省
 *
 * 手写 SigV4 是本次改动里**唯一**一处"算错了也不会崩、只会连不上"的逻辑：
 * 签名不匹配时 AWS 返回 `SignatureDoesNotMatch`，且**不会告诉你差在哪一位**
 * （是规范化 header？query 排序？还是密钥派生？）。没有测试向量的话，
 * 这类 bug 只能靠"接一台真 S3 试出来"，而单测里根本连不上真 S3。
 *
 * 因此这里用 AWS 官方文档里公开的**确定性向量**：
 *
 * | 来源 | 用途 |
 * |---|---|
 * | [AWS 文档 "Signature Calculations for the Authorization Header" 的 GET Object 示例](https://docs.aws.amazon.com/AmazonS3/latest/API/sig-v4-header-based-auth.html) | 签名密钥派生 + 最终签名 |
 * | [AWS 文档 "Examples of the complete Signature Version 4 signing process (Python)"](https://docs.aws.amazon.com/general/latest/gr/sigv4-signed-request-examples.html) | 完整请求的 canonical request |
 *
 * 这些向量的好处是**不依赖网络**、且**不依赖我们的实现**（它们是第三方给出的
 * 期望值），因此是真正的"契约测试"而不是"把实现抄进断言"。
 *
 * ## 向量里的常量（来自 AWS 文档，不要改）
 *
 * ```
 * access key : AKIAIOSFODNN7EXAMPLE
 * secret key : wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY
 * region     : us-east-1
 * service    : s3
 * date       : 20130524T000000Z
 * ```
 */
class S3SignerTest {

    // AWS 官方示例凭证（公开文档里的，不是真实凭证）。
    private val accessKey = "AKIAIOSFODNN7EXAMPLE"
    private val secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
    private val region = "us-east-1"

    /**
     * **签名密钥派生**：AWS 文档 "Deriving the Signing Key" 一节给出的十六进制值。
     *
     * 这一步错了，后面所有签名全错，而且错误值看起来"像那么回事"（都是 64 位 hex），
     * 极难人工发现。
     */
    @Test
    fun `deriving signing key matches aws documented vector`() {
        val signingKey = S3Signer.deriveSigningKey(
            secretKey = secretKey,
            dateStamp = "20130524",
            region = region,
            service = "s3",
        )
        assertEquals(
            "AWS 文档给出的 signing key（hex）",
            "dbb893acc010964918f1fd433add87c70e8b0db6be30c1fbeafefa5ec6ba8378",
            S3Signer.hex(signingKey),
        )
    }

    /**
     * **完整的 GET Object 请求签名**（AWS 文档 "Example: GET Object"）。
     *
     * 这是端到端的一条向量：canonical request → string to sign → signature。
     * 这里复算其中最关键的两步（canonical request 的哈希、最终签名）。
     */
    @Test
    fun `get object signature matches aws documented example`() {
        val amzDate = "20130524T000000Z"
        val dateStamp = "20130524"
        val payloadHash = S3Signer.sha256Hex("".toByteArray())

        // AWS 文档里给出的 canonical request（逐字抄，包括换行）：
        val canonicalRequest = listOf(
            "GET",
            "/test.txt",
            "",
            "host:examplebucket.s3.amazonaws.com",
            "range:bytes=0-9",
            "x-amz-content-sha256:$payloadHash",
            "x-amz-date:$amzDate",
            "",
            "host;range;x-amz-content-sha256;x-amz-date",
            payloadHash,
        ).joinToString("\n")

        val canonicalRequestHash = S3Signer.sha256Hex(canonicalRequest.toByteArray())
        // AWS 文档给出的 canonical request 的 SHA256。
        assertEquals(
            "canonical request 的哈希（AWS 文档示例）",
            "7344ae5b7ee6c3e7e6b0fe0640412a37625d1fbfff95c48bbb2dc43964946972",
            canonicalRequestHash,
        )

        val scope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            canonicalRequestHash,
        ).joinToString("\n")

        val signingKey = S3Signer.deriveSigningKey(secretKey, dateStamp, region, "s3")
        val signature = S3Signer.hmacSha256Hex(signingKey, stringToSign.toByteArray())

        // AWS 文档给出的最终签名。
        assertEquals(
            "GET Object 的最终签名（AWS 文档示例）",
            "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            signature,
        )
    }

    /**
     * **完整的 PUT Object 请求签名**（AWS 文档 "Example: PUT Object"）。
     *
     * 与 GET 的区别是 payload 非空（`Welcome to Amazon S3.`），因此
     * `x-amz-content-sha256` 是那个 payload 的哈希 —— 这条向量能抓到
     * 「空 body 哈希写死」这类 bug。
     */
    @Test
    fun `put object signature matches aws documented example`() {
        val amzDate = "20130524T000000Z"
        val dateStamp = "20130524"
        val payload = "Welcome to Amazon S3."
        val payloadHash = S3Signer.sha256Hex(payload.toByteArray())

        assertEquals(
            "payload 的 SHA256（AWS 文档示例）",
            "44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072",
            payloadHash,
        )

        val canonicalRequest = listOf(
            "PUT",
            "/test%24file.text",
            "",
            "date:Fri, 24 May 2013 00:00:00 GMT",
            "host:examplebucket.s3.amazonaws.com",
            "x-amz-content-sha256:$payloadHash",
            "x-amz-date:$amzDate",
            "x-amz-storage-class:REDUCED_REDUNDANCY",
            "",
            "date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class",
            payloadHash,
        ).joinToString("\n")

        val canonicalRequestHash = S3Signer.sha256Hex(canonicalRequest.toByteArray())
        assertEquals(
            "PUT 的 canonical request 哈希（AWS 文档示例）",
            "9e0e90d9c76de8fa5b200d8c849cd5b8dc7a3be3951ddb7f6a76b4158342019d",
            canonicalRequestHash,
        )

        val scope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            canonicalRequestHash,
        ).joinToString("\n")

        val signingKey = S3Signer.deriveSigningKey(secretKey, dateStamp, region, "s3")
        val signature = S3Signer.hmacSha256Hex(signingKey, stringToSign.toByteArray())

        assertEquals(
            "PUT Object 的最终签名（AWS 文档示例）",
            "98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd",
            signature,
        )
    }

    // ---------------- 时间格式 ----------------

    @Test
    fun `amz date format is utc iso basic`() {
        // 2013-05-24T00:00:00Z
        assertEquals("20130524T000000Z", S3Signer.formatAmzDate(1369353600000L))
        assertEquals("20130524", S3Signer.formatDateStamp(1369353600000L))
    }

    @Test
    fun `amz date is zero padded`() {
        // 2024-01-02T03:04:05Z —— 每个分量都要补零，否则 AWS 直接拒。
        val millis = 1704164645000L
        assertEquals("20240102T030405Z", S3Signer.formatAmzDate(millis))
        assertEquals("20240102", S3Signer.formatDateStamp(millis))
    }

    // ---------------- 百分号编码 ----------------

    @Test
    fun `percent encode follows sigv4 rules not urlencoder`() {
        // SigV4 与 URLEncoder 的三处关键差异，任一处错了签名就错。
        assertEquals("a%20b", percentEncode("a b")) // 空格 → %20（不是 +）
        assertEquals("a%2Bb", percentEncode("a+b")) // + 必须编码
        assertEquals("a~b", percentEncode("a~b")) // ~ 不编码
        // `*` 在 SigV4 里**必须**编码（这是与 encodeURIComponent 的差异之一）。
        assertEquals("a%2Ab", percentEncode("a*b"))
        assertEquals("a%2Fb", percentEncode("a/b")) // 路径分隔符在这里也要编码
    }

    @Test
    fun `percent encode keeps unreserved characters`() {
        val unreserved = "abcXYZ019-_.~"
        assertEquals(unreserved, percentEncode(unreserved))
    }

    @Test
    fun `percent encode handles utf8 multibyte`() {
        // 中文文件名必须按 UTF-8 字节逐个编码。
        assertEquals("%E4%B8%AD%E6%96%87.txt", percentEncode("中文.txt"))
    }

    @Test
    fun `percent encode uses uppercase hex`() {
        // AWS 要求大写十六进制；小写会被判为签名错误。
        assertEquals("%2F", percentEncode("/"))
        assertEquals("%C3%A9", percentEncode("é"))
    }

    // ---------------- canonical query ----------------

    @Test
    fun `canonicalize query sorts by key`() {
        assertEquals(
            "a=1&b=2&c=3",
            S3Signer.canonicalizeQuery("c=3&a=1&b=2"),
        )
    }

    @Test
    fun `canonicalize query encodes keys and values`() {
        assertEquals(
            "delimiter=%2F&list-type=2&prefix=a%20b",
            S3Signer.canonicalizeQuery("prefix=a b&delimiter=/&list-type=2"),
        )
    }

    @Test
    fun `canonicalize query handles empty`() {
        assertEquals("", S3Signer.canonicalizeQuery(""))
    }

    @Test
    fun `canonicalize query handles value without equals`() {
        assertEquals("acl=", S3Signer.canonicalizeQuery("acl"))
    }

    // ---------------- 哈希 / HMAC ----------------

    @Test
    fun `sha256 of empty string is the sigv4 constant`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            S3Signer.sha256Hex(ByteArray(0)),
        )
    }

    @Test
    fun `hmac sha256 matches rfc4231 test case 2`() {
        // RFC 4231 Test Case 2：key = "Jefe", data = "what do ya want for nothing?"
        val mac = S3Signer.hmacSha256(
            "Jefe".toByteArray(),
            "what do ya want for nothing?".toByteArray(),
        )
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            S3Signer.hex(mac),
        )
    }

    @Test
    fun `hex is lowercase zero padded`() {
        assertEquals("00", S3Signer.hex(byteArrayOf(0)))
        assertEquals("0f", S3Signer.hex(byteArrayOf(15)))
        assertEquals("ff", S3Signer.hex(byteArrayOf(-1)))
        assertEquals("000102", S3Signer.hex(byteArrayOf(0, 1, 2)))
    }

    @Test
    fun `hex output length is always twice the byte count`() {
        val bytes = ByteArray(64) { it.toByte() }
        assertEquals(128, S3Signer.hex(bytes).length)
        assertTrue(S3Signer.hex(bytes).all { it in "0123456789abcdef" })
    }
}
