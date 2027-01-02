package com.cufiles.data.ftp

import java.io.*
import java.net.*
import java.nio.charset.Charset
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class FtpConfig(
    val path: String, val user: String = "", val password: String = "", val port: Int = 2121,
    val passive: Boolean = true, val encoding: String = "UTF-8", val read: Boolean = true, val write: Boolean = false,
) {
    val access get() = when { read && write -> "读写"; write -> "仅写入"; else -> "只读" }
    val mode get() = if (passive) "被动" else "主动"
    fun validate() {
        require(port in 1024..65535) { "端口范围为 1024–65535" }
        require(read || write) { "请至少选择一种权限" }
        require(user.none { it.isISOControl() } && password.none { it.isISOControl() }) { "请移除账号中的控制字符" }
        require(File(path).isAbsolute && File(path).isDirectory) { "请选择可访问的共享目录" }
        require(!read || File(path).canRead()) { "共享目录不可读取" }
        require(!write || File(path).canWrite()) { "共享目录不可写入" }
        require(Charset.isSupported(encoding)) { "设备不支持该编码" }
    }
    override fun toString() = "FtpConfig(port=$port, mode=$mode, encoding=$encoding, access=$access)"
}

/** Local-only FTP. No privileged repository or document grants are exposed to a client. */
internal class FtpServer(private val config: FtpConfig, private val address: Inet4Address) : Closeable {
    private val stopped = AtomicBoolean()
    private val listener = ServerSocket()
    private val workers = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, SynchronousQueue<Runnable>())
    private val sessions = ConcurrentHashMap.newKeySet<Session>()
    val connections get() = sessions.count { it.authenticated }
    val sent = AtomicLong()
    val received = AtomicLong()
    val running get() = listener.isBound && !listener.isClosed
    val endpoint get() = "ftp://${address.hostAddress}:${listener.localPort}"

    fun start() {
        config.validate()
        listener.reuseAddress = true
        listener.bind(InetSocketAddress(address, config.port), 8)
        Thread({
            try {
                while (!stopped.get()) {
                    val socket = listener.accept()
                    val peer = socket.inetAddress
                    if (peer !is Inet4Address || !(peer.isSiteLocalAddress || peer.isLinkLocalAddress || peer.isLoopbackAddress)) {
                        socket.close()
                        continue
                    }
                    val session = Session(socket)
                    sessions.add(session)
                    try {
                        workers.execute {
                            try { session.run() } catch (_: IOException) { /* peer disconnected */ }
                            finally { sessions.remove(session); session.close() }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        sessions.remove(session)
                        session.close()
                    }
                }
            } catch (_: IOException) { close() }
        }, "CUFiles FTP").start()
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { listener.close() }
        workers.shutdownNow()
        sessions.forEach { it.close() }
    }

    private inner class Session(private val control: Socket) : Closeable {
        private val root = File(config.path).canonicalFile
        private var cwd = root
        private val charset = Charset.forName(config.encoding)
        private var user: String? = null
        @Volatile var authenticated = false
        private var attempts = 0
        private var renameFrom: File? = null
        private var restart = 0L
        @Volatile private var passive: ServerSocket? = null
        @Volatile private var data: Socket? = null
        private var active: InetSocketAddress? = null
        private val timestamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        private val listDate = SimpleDateFormat("MMM dd HH:mm", Locale.US)

        override fun close() {
            runCatching { control.close() }
            runCatching { passive?.close() }
            runCatching { data?.close() }
        }

        private fun reply(line: String) {
            control.getOutputStream().write((line + "\r\n").toByteArray(charset))
        }

        fun run() {
            control.soTimeout = 300_000
            val input = control.getInputStream().buffered()
            reply("220 CUFiles FTP ready")
            val line = ByteArrayOutputStream()
            while (!stopped.get()) {
                val byte = input.read()
                if (byte < 0) return
                if (byte != 10) {
                    if (line.size() >= 8192) { reply("500 Command too long"); return }
                    line.write(byte)
                    continue
                }
                val text = line.toString(charset.name()).removeSuffix("\r")
                line.reset()
                val cmd = text.substringBefore(' ').uppercase(Locale.ROOT)
                val arg = text.substringAfter(' ', "")
                if (arg.any { it.isISOControl() || it == '\uFFFD' }) { reply("501 Invalid argument"); continue }
                try {
                    when (cmd) {
                        "QUIT" -> { reply("221 Goodbye"); return }
                        "USER" -> {
                            authenticated = false
                            user = arg
                            cwd = root
                            restart = 0L
                            renameFrom = null
                            reply("331 Password required")
                        }
                        "PASS" -> {
                            authenticated = user != null && (config.user.isEmpty() || user == config.user) &&
                                (config.password.isEmpty() || MessageDigest.isEqual(arg.toByteArray(), config.password.toByteArray()))
                            if (authenticated) reply("230 Login successful") else {
                                reply("530 Login incorrect")
                                if (++attempts >= 4) return
                            }
                        }
                        "FEAT" -> {
                            val encoding = if (charset == Charsets.UTF_8) " UTF8\r\n" else ""
                            reply("211-Features\r\n${encoding} SIZE\r\n MDTM\r\n REST STREAM\r\n MLST type*;size*;modify*;\r\n ${if (config.passive) "EPSV" else "EPRT"}\r\n211 End")
                        }
                        "OPTS" -> if (arg.equals("UTF8 ON", true) && charset == Charsets.UTF_8) reply("200 UTF8 enabled")
                            else reply("501 Unsupported option")
                        "SYST" -> reply("215 UNIX Type: L8")
                        "NOOP", "CLNT" -> reply("200 OK")
                        "AUTH" -> reply("502 Plain FTP only")
                        else -> if (authenticated) execute(cmd, arg) else reply("530 Please login")
                    }
                } catch (_: IllegalArgumentException) { reply("501 Invalid argument") }
                catch (_: SecurityException) { reply("550 Permission denied") }
                catch (_: IOException) { reply("550 File unavailable") }
            }
        }

        private fun path(arg: String): File {
            var result = if (arg.startsWith('/')) root else cwd
            for (part in arg.split('/')) {
                when (part) {
                    "", "." -> continue
                    ".." -> if (result != root) result = result.parentFile!!
                    else -> {
                        if (part.startsWith(TEMP_PREFIX) || '\\' in part) throw SecurityException()
                        result = File(result, part)
                    }
                }
            }
            return checked(result)
        }

        private fun checked(file: File): File {
            if (!file.startsWith(root) || file.canonicalFile != file) throw SecurityException()
            return file
        }

        private fun virtual(file: File) = if (file == root) "/" else "/" + file.relativeTo(root).invariantSeparatorsPath
        private fun writable(arg: String): File {
            if (!config.write || arg.isEmpty()) throw SecurityException()
            return path(arg).also { if (it == root) throw SecurityException() }
        }

        private fun execute(cmd: String, arg: String) {
            if (!config.read && cmd in readCommands) throw SecurityException()
            val previous = renameFrom
            if (cmd != "RNFR") renameFrom = null
            when (cmd) {
                "TYPE", "MODE", "STRU", "ALLO" -> reply("200 OK")
                "PWD", "XPWD" -> reply("257 \"${virtual(cwd).replace("\"", "\"\"")}\"")
                "CWD", "XCWD", "CDUP", "XCUP" -> {
                    val dir = path(if (cmd.endsWith("UP")) ".." else arg)
                    if (!dir.isDirectory) throw IOException()
                    cwd = dir
                    reply("250 Directory changed")
                }
                "PASV", "EPSV" -> passive(cmd == "EPSV")
                "PORT", "EPRT" -> active(cmd, arg)
                "LIST", "NLST", "MLSD" -> {
                    val dir = path(if (arg.startsWith('-')) arg.substringAfter(' ', "") else arg)
                    val children = if (dir.isDirectory) dir.listFiles() ?: throw IOException() else arrayOf(dir)
                    transfer { socket ->
                        val writer = socket.getOutputStream().bufferedWriter(charset)
                        for (file in children) {
                            if (file.name.any { it.isISOControl() } || file.name.startsWith(TEMP_PREFIX) ||
                                file.canonicalFile != file || (!file.isFile && !file.isDirectory)) continue
                            val line = when (cmd) {
                                "NLST" -> file.name
                                "MLSD" -> facts(file) + " " + file.name
                                else -> (if (file.isDirectory) "d" else "-") + (if (config.write) "rw" else "r-") +
                                    (if (file.isDirectory) "x" else "-") + "------ 1 owner group ${file.length()} ${listDate.format(Date(file.lastModified()))} ${file.name}"
                            }
                            writer.write(line + "\r\n")
                        }
                        writer.flush()
                    }
                }
                "SIZE", "MDTM", "MLST" -> {
                    val file = path(arg)
                    if (!file.exists() || (cmd == "SIZE" && !file.isFile)) throw IOException()
                    when (cmd) {
                        "SIZE" -> reply("213 ${file.length()}")
                        "MDTM" -> reply("213 ${timestamp.format(Date(file.lastModified()))}")
                        else -> reply("250-Listing\r\n ${facts(file)} ${virtual(file)}\r\n250 End")
                    }
                }
                "REST" -> {
                    restart = arg.toLong().also { require(it >= 0) }
                    reply("350 Restart accepted")
                }
                "RETR" -> {
                    val offset = restart
                    restart = 0
                    val file = path(arg)
                    if (!file.isFile || offset > file.length()) throw IOException()
                    transfer { socket ->
                        FileInputStream(checked(file)).use { input ->
                            input.channel.position(offset)
                            copy(input, socket.getOutputStream(), sent)
                        }
                    }
                }
                "STOR" -> {
                    if (restart != 0L) { restart = 0; reply("504 Resumed uploads unsupported"); return }
                    val file = writable(arg)
                    if (file.isDirectory) throw IOException()
                    transfer { socket ->
                        val temp = File.createTempFile(TEMP_PREFIX, ".part", checked(file.parentFile!!))
                        try {
                            temp.outputStream().use { copy(socket.getInputStream(), it, received) }
                            if (stopped.get() || !temp.renameTo(checked(file))) throw IOException()
                        } finally { temp.delete() }
                    }
                }
                "MKD", "XMKD" -> if (writable(arg).mkdir()) reply("257 Directory created") else throw IOException()
                "DELE", "RMD", "XRMD" -> {
                    val file = writable(arg)
                    if (file.isFile != (cmd == "DELE") || !file.delete()) throw IOException()
                    reply("250 Removed")
                }
                "RNFR" -> { renameFrom = writable(arg).also { if (!it.exists()) throw IOException() }; reply("350 Send RNTO") }
                "RNTO" -> {
                    val target = writable(arg)
                    if (target.exists() || previous == null || !checked(previous).renameTo(target)) throw IOException()
                    reply("250 Renamed")
                }
                else -> reply("502 Command not implemented")
            }
        }

        private fun facts(file: File): String {
            val type = if (file.isDirectory) "type=dir;" else "type=file;size=${file.length()};"
            return type + "modify=${timestamp.format(Date(file.lastModified()))};"
        }

        private fun copy(input: InputStream, output: OutputStream, counter: AtomicLong) {
            val bytes = ByteArray(64 * 1024)
            while (!stopped.get()) {
                val n = input.read(bytes)
                if (n < 0) { output.flush(); return }
                output.write(bytes, 0, n)
                counter.addAndGet(n.toLong())
            }
            throw IOException()
        }

        private fun passive(extended: Boolean) {
            if (!config.passive) { reply("502 Use PORT or EPRT"); return }
            passive?.close()
            val server = ServerSocket(0, 1, address)
            passive = server
            if (stopped.get()) { server.close(); return }
            server.soTimeout = 15000
            val port = server.localPort
            if (extended) reply("229 Entering Extended Passive Mode (|||$port|)")
            else reply("227 Entering Passive Mode (${address.hostAddress!!.replace('.', ',')},${port / 256},${port % 256})")
        }

        private fun active(cmd: String, arg: String) {
            if (config.passive) { reply("502 Use PASV or EPSV"); return }
            active = null
            val peer = control.inetAddress
            val port = if (cmd == "PORT") {
                val fields = arg.split(',').map { it.toInt().also { n -> require(n in 0..255) } }
                require(fields.size == 6 && fields.take(4).joinToString(".") == peer.hostAddress)
                fields[4] * 256 + fields[5]
            } else {
                require(arg.isNotEmpty())
                val fields = arg.split(arg.first())
                require(fields.size == 5 && fields[1] == "1" && fields[2] == peer.hostAddress)
                fields[3].toInt()
            }
            require(port in 1024..65535)
            active = InetSocketAddress(peer, port)
            reply("200 Data endpoint accepted")
        }

        private fun transfer(body: (Socket) -> Unit) {
            val server = passive
            val remote = active
            if (server == null && remote == null) { reply("425 Set data endpoint first"); return }
            try {
                reply("150 Opening data connection")
                val socket = if (server != null) server.accept() else Socket()
                data = socket
                socket.use {
                    if (stopped.get()) throw IOException()
                    if (remote != null) it.connect(remote, 10000)
                    if (it.inetAddress != control.inetAddress) throw IOException()
                    it.soTimeout = 60000
                    body(it)
                }
                reply("226 Transfer complete")
            } catch (_: IOException) { reply(if (data == null) "425 Cannot open connection" else "426 Transfer failed") }
            finally { server?.close(); passive = null; active = null; data = null }
        }
    }

    private companion object {
        const val TEMP_PREFIX = ".cufiles-ftp-"
        val readCommands = setOf("LIST", "MLSD", "NLST", "RETR", "REST", "SIZE", "MDTM", "MLST")
    }
}
