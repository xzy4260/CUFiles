package com.cufiles.core.editor

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.nio.charset.Charset

/**
 * 落盘草稿（0.1.27 t21）。**大文本不塞 `Bundle`** —— 旋转/重建/切后台都不丢未保存内容。
 *
 * ## 用户原话
 *
 * > *「旋转、界面重建、切后台回前台不丢未保存内容」*
 * > *「**大文本不塞进 `Bundle`**；需要落盘的草稿放私有目录，**按文档与会话隔离，保存/放弃后清理**」*
 *
 * ## 隔离键
 *
 * 一个文档一条草稿，键 = `sha256(documentKey)`。`documentKey` 由 [EditorDocumentRef]
 * 派生（本地路径 / 远端 configId + 路径 / SAF docId），**不含任何密码或私钥**。
 *
 * ## 格式（二进制、长度前缀）
 *
 * ```
 * magic "CUFD" | version(int) | docKeyLen(int) docKey(UTF-8) |
 * charsetNameLen(int) charsetName(UTF-8) | withBom(byte) | revision(long) |
 * textLen(int) text(UTF-8 bytes)
 * ```
 *
 * 文本以 **UTF-8 原样**存草稿（草稿不是最终文件，不必受原编码限制 ——
 * 用户在 GBK 文件里输入的 emoji 也必须完整保留到下次保存尝试时才能报错，而不是在草稿里就丢）。
 *
 * ## 线程/进程安全
 *
 * 写入走「临时文件 + rename」；读不到/损坏 ⇒ 返回 `null`（**不抛**，草稿损坏不应阻断打开）。
 */
class EditorDraftStore(private val directory: File) {

    /** 文档键（稳定、不含秘密）。 */
    fun keyFor(ref: EditorDocumentRef): String = when (val loc = ref.location) {
        is com.cufiles.core.FileLocation.LocalPath -> (if (ref.readOnly) "preview:" else "local:") + com.cufiles.data.StoragePaths.canonical(loc.path)
        is com.cufiles.core.FileLocation.RemotePath -> "remote:${loc.configId ?: ""}:${loc.path}"
        is com.cufiles.core.FileLocation.SafUri -> "saf:${loc.treeUri}:${loc.docId}"
    }

    private fun fileFor(ref: EditorDocumentRef): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyFor(ref).toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(directory, "$name.draft")
    }

    /** 草稿是否存在。 */
    fun has(ref: EditorDocumentRef): Boolean = fileFor(ref).isFile

    /**
     * 保存草稿。`text` 为空且无修改时也允许保存（空文件也是合法内容）。
     * 写入失败返回 `false`，**不抛**（草稿失败不应让编辑崩溃，但调用方可提示）。
     */
    fun save(ref: EditorDocumentRef, charset: Charset, withBom: Boolean, revision: Long, text: String,
             ending: com.cufiles.core.LineEndingStyle? = null): Boolean {
        val tmp = try {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return false
            File.createTempFile("cufiles-", ".tmp", directory)
        } catch (_: Exception) { return false }
        return try {
            val target = fileFor(ref)
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeBytes(MAGIC)
                out.writeInt(FORMAT_VERSION)
                val key = keyFor(ref).toByteArray(Charsets.UTF_8)
                out.writeInt(key.size); out.write(key)
                val cs = charset.name().toByteArray(Charsets.UTF_8)
                out.writeInt(cs.size); out.write(cs)
                out.writeByte(if (withBom) 1 else 0)
                out.writeLong(revision)
                val body = text.toByteArray(Charsets.UTF_8)
                out.writeInt(body.size); out.write(body)
                if (ending != null) out.writeUTF(ending.name)
                out.flush()
            }
            // 提交失败时仍保留上一次完整草稿。
            tmp.renameTo(target)
        } catch (_: Exception) {
            false
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 读草稿；不存在或损坏 ⇒ `null`。 */
    fun load(ref: EditorDocumentRef): EditorDraft? {
        return try {
            val f = fileFor(ref)
            if (!f.isFile) return null
            DataInputStream(f.inputStream().buffered()).use { inp ->
                val magic = ByteArray(MAGIC.length)
                inp.readFully(magic)
                if (!magic.contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))) return null
                val version = inp.readInt()
                if (version != FORMAT_VERSION) return null
                val keyLen = inp.readInt().also { if (it < 0 || it > 64 * 1024) return null }
                val key = ByteArray(keyLen).also { inp.readFully(it) }.toString(Charsets.UTF_8)
                if (key != keyFor(ref)) return null          // 哈希碰撞/错位 ⇒ 不认
                val csLen = inp.readInt().also { if (it < 0 || it > 1024) return null }
                val csName = ByteArray(csLen).also { inp.readFully(it) }.toString(Charsets.UTF_8)
                val withBom = inp.readByte().toInt() != 0
                val revision = inp.readLong()
                val textLen = inp.readInt().also { if (it < 0 || it > inp.available()) return null }
                val body = ByteArray(textLen).also { inp.readFully(it) }
                EditorDraft(
                    charset = com.cufiles.core.TextEncoding.charsetOrNull(csName) ?: Charsets.UTF_8,
                    withBom = withBom,
                    revision = revision,
                    text = body.decodeToString(throwOnInvalidSequence = true),
                    ending = if (inp.available() > 0) com.cufiles.core.LineEndingStyle.valueOf(inp.readUTF()) else null,
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** 保存成功 / 放弃后清理。幂等。 */
    fun clear(ref: EditorDocumentRef) {
        val f = fileFor(ref)
        runCatching { if (f.exists()) f.delete() }
    }

    /** 清掉所有过期草稿（按修改时间；默认 7 天）。 */
    fun sweepExpired(maxAgeMillis: Long = 7L * 24 * 3600 * 1000) {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        directory.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".draft") && f.lastModified() < cutoff) runCatching { f.delete() }
        }
    }

    private companion object {
        const val MAGIC = "CUFD"
        const val FORMAT_VERSION = 1
    }
}

/** 草稿内容。 */
data class EditorDraft(
    val charset: Charset,
    val withBom: Boolean,
    val revision: Long,
    val text: String,
    val ending: com.cufiles.core.LineEndingStyle? = null,
) {
    companion object {
        /** 供测试/预览用的空草稿。 */
        val EMPTY = EditorDraft(Charsets.UTF_8, false, 0L, "")
    }
}

/** 草稿 I/O 失败（调用方据此提示「草稿未保存」）。 */
class EditorDraftException(message: String, cause: Throwable? = null) : IOException(message, cause)
