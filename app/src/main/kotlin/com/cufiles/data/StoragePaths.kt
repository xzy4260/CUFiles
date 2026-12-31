package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.NativePermission
import com.cufiles.core.NativePermissionPolicy
import com.cufiles.core.Paths

/**
 * 存储路径与权限的适配层：负责 `/storage/emulated/0`、`/sdcard`、`/storage/self/primary`
 * 之间的映射，以及按 SDK 版本判断「原生通道是否已具备列目录能力」。
 *
 * 这些函数只依赖传入的 SDK 版本与权限状态，不访问 `android.os.Build`，
 * 因此可被 JVM 单测完整覆盖；权限判据唯一真值源是 [NativePermissionPolicy]。
 */
object StoragePaths {

    /** 共享存储主根。 */
    const val PRIMARY: String = Paths.PRIMARY_STORAGE

    /** 系统提供的符号链接别名。 */
    const val SELF_PRIMARY: String = "/storage/self/primary"

    /** 旧版设备上的别名。 */
    const val SDCARD: String = "/sdcard"

    /** 应用包名，用于识别「应用专属目录」这条免权限通道。 */
    const val APP_ID: String = "com.cufiles"

    /** 卷容器目录：`/storage/emulated/<user>` 与可移动卷 `/storage/XXXX-XXXX` 都在它下面。 */
    private const val STORAGE_ROOT: String = "/storage"

    /** 默认起始目录（两栏初始位置）。 */
    val DEFAULT_HOME: FileLocation get() = FileLocation.LocalPath(PRIMARY)

    /** 候选的存储卷根（SD 卡等）；真实存在性由 [NativeFileRepository] 判断。 */
    val SECONDARY_ROOTS: List<String> = listOf(
        "/storage/emulated/10",
        "/storage/emulated/11",
        "/storage/1234-5678",
    )

    /**
     * 把任意别名路径规整成规范路径。
     *
     * ```
     * canonical("/sdcard/DCIM") == "/storage/emulated/0/DCIM"
     * canonical("/storage/self/primary") == "/storage/emulated/0"
     * ```
     */
    fun canonical(rawPath: String): String = Paths.normalize(rawPath)

    /**
     * 原生通道在给定 SDK / 权限状态下能否直接读取 [path]。
     *
     * - API 30+（主通道）：需要 [hasManageStorage]（`MANAGE_EXTERNAL_STORAGE`
     *   「所有文件访问权限」）；
     * - API 23–29（降级通道）：需要 [hasLegacyRead]（`READ_EXTERNAL_STORAGE` +
     *   `WRITE_EXTERNAL_STORAGE`）；
     * - 例外：应用专属目录（`Android/data/<appId>`、`Android/obb/<appId>`）永远可读。
     *
     * ## ⚠️ 1.7.2：**共享存储之外**的路径不再由权限位管（用户第 ④ 条）
     *
     * 用户原话：
     *
     * > *「对于系统根目录还是尽可能读取，**不要因为没root完全不读**」*
     *
     * 这条判定原本是"共享存储能不能批量读"的判据，却被当成"**任何**路径能不能读"的
     * 判据用了 —— 于是 `/`、`/system`、`/vendor`、`/data` 这些**根本不属于共享存储**的
     * 路径，在没授予 `MANAGE_EXTERNAL_STORAGE` 时被整页判死：界面直接给
     * 「读取失败，请检查授权器设置」，连一个目录名都不显示。
     *
     * 而实测（API 36 / emulator-5554，`appops MANAGE_EXTERNAL_STORAGE deny`）：
     *
     * ```
     * ls /system   → apex app bin build.prop etc …   ← 列得出来（mode 755）
     * ls /vendor   → apex bin build.prop etc lib …   ← 列得出来
     * ls /data     → Permission denied               ← 真的读不了（770 system:system）
     * ls /storage  → Permission denied               ← 同上（710 shell:everybody）
     * ```
     *
     * 也就是说这**不是一个"有权限 / 没权限"的二值问题**，而是**逐条目**的问题。
     * 判据因此改为：**共享存储之内的路径**仍按权限位判（那里 `MANAGE_EXTERNAL_STORAGE`
     * 确实是前提）；**之外**的路径一律返回 `true` —— "允许尝试"，由真实 I/O 给答案，
     * 读不了会以 [FileOperationError.PermissionDenied] 如实上报。
     *
     * 这不会让降级链失效：`/data` 这类路径依然是"原生失败 → 试 Shizuku / Root"，
     * 只是失败由**真实 `listFiles()`** 判定，而不是由一句"你没给存储权限"提前判死。
     *
     * @param permission 实时权限事实；**非 null 时优先于** [hasLegacyRead]/[hasManageStorage]。
     *   仓库层传它来绕过任何缓存（见 F-01）；单测与旧调用点仍可只传两个布尔值。
     */
    fun canReadNatively(
        path: String,
        sdkInt: Int,
        hasLegacyRead: Boolean,
        hasManageStorage: Boolean,
        appId: String = APP_ID,
        permission: NativePermission? = null,
    ): Boolean {
        val normalized = canonical(path)
        // ⚠️ 顺序：先判"要不要存储权限"，再判有没有拿到 —— 见上方 1.7.2 的说明。
        if (!requiresStorageGrant(normalized)) return true
        val appSpecific = isAppSpecificDir(normalized, appId)
        val granted = if (permission != null) {
            NativePermissionPolicy.granted(sdkInt, permission)
        } else {
            NativePermissionPolicy.granted(sdkInt, hasLegacyRead, hasManageStorage)
        }
        return granted || appSpecific
    }

    /**
     * **`/` 的"尽可能读"兜底名单**（1.7.2 用户第 ④ 条）。
     *
     * ## 为什么需要它（实测事实）
     *
     * API 36 / emulator-5554，**无 root**，`untrusted_app` 域：
     *
     * ```
     * stat("/")            → 成功（目录、755）      ← 应用知道它存在、是目录
     * File.listFiles("/")  → null（EACCES）         ← 但 readdir 被 SELinux 拒绝
     * ```
     *
     * 也就是说 `/` **不是"没有权限访问这个路径"**，而是"能 stat、不能列"。1.7.1 在
     * 这种情况下整页显示「读取失败，请检查授权器措施」—— 用户要的"尽可能读取"落空。
     *
     * ## 兜底怎么做（**只用系统自己给的事实**，不猜路径）
     *
     * 两条来源都来自内核写给本进程看的文件，读它们不需要任何特权：
     *
     * 1. `/proc/self/mountinfo` 的第 5 列是**挂载点**（`/system`、`/vendor`、`/data`…）
     *    —— 这正是 `/` 下真实存在的那些目录；
     * 2. `/proc/self/mountinfo` 里挂载点的**首段**，补上 `/` 本身可能有的非挂载目录
     *    （`/sdcard` 是软链、`/init` 是文件）。
     *
     * 实测该文件对应用 uid **完全可读**（`cat` 成功，156 行），因此这是可靠的。
     *
     * ⚠️ 每个候选条目**仍然逐条判可读**（`File(...).exists()` / `canRead()`）：
     * 名单只负责"名字从哪来"，不负责"能不能进"。读不了的条目**照样列出**，
     * 由界面用锁图标区分 —— 那正是用户要的"列表要出来"。
     *
     * @return 顶层条目名（不含 `/`、不含空串）。读不到 mountinfo 时返回空列表
     *   （调用方此时按普通失败处理）。
     */
    /**
     * 伪文件系统 / 内存文件系统的 fstype 集合（1.7.2 用户第 ③ 条的补充，captain 拍板）。
     *
     * ## 为什么这些路径**不应该显示大小**（这不是"数字难看"，是数字错了）
     *
     * 文件管理器里"大小"的语义是**占用空间**。而这些文件系统里 `st_size` 报的是
     * 别的东西：
     *
     * | 路径 | 我们（Σ `st_size`） | `du`（真实占用） | 真相 |
     * |---|---|---|---|
     * | `/proc` | 4.47 GB | **0** | 虚拟文件，内容在读取时现生成 |
     * | `/sys` | 1.78 MB | **0** | 同上 |
     * | `/dev` | 18 KB | **0** | 设备节点，没有内容 |
     *
     * 更硬的一条证据是我们自己抓到的：`/proc` 里**最大的单文件只有 44969 字节**
     * （`/proc/config.gz`），可统计结果却是 4.47GB —— 差了两个数量级。原因见
     * [com.cufiles.core.LocalDirectoryChildren]：`/proc/<pid>/root` 是指向 `/` 的软链，
     * 跟随进去就把整棵根文件系统算进来了（`find -L /proc` 实测 3.78GB ≈ 全盘）。
     *
     * 两件事都要修：
     * 1. **遍历不跟随软链**（`LocalDirectoryChildren`，那是真 bug）；
     * 2. **伪文件系统不显示大小**（本集合）—— 即使不跟随软链，`/proc`、`/sys` 的
     *    "大小"对用户依然没有意义（`du` 是 0）。
     *
     * ## 为什么按 **fstype** 判，不按路径名判
     *
     * 路径名会随版本 / 厂商变（有的 ROM 把 `/sys` 挂在别处、`/dev` 可能是 `devtmpfs`）。
     * 而 fstype 是内核给的**语义**，且我们已经在读 `/proc/self/mountinfo` 了。
     *
     * ## 为什么不把 `tmpfs` 一刀切
     *
     * `/dev`、`/mnt`、`/apex`、`/storage` 都是 `tmpfs`，但 `/storage` 下面挂的是用户
     * 数据（`fuse`）—— `du` 量级正常。所以 `tmpfs` **在**本集合里，但
     * [isPseudoFilesystem] 只在**整棵子树都落在伪文件系统下**时才回答 `true`：
     * 子挂载点会覆盖父挂载点的判定（见下）。`/storage` 自身是 tmpfs，但它列出来的
     * 是 `fuse` 上的用户目录 —— 那一条由"子挂载点优先"的规则兜住。
     */
    private val PSEUDO_FILESYSTEMS: Set<String> = setOf(
        "proc",
        "sysfs",
        "devpts",
        "devtmpfs",
        "configfs",
        "debugfs",
        "tracefs",
        "bpf",
        "cgroup",
        "cgroup2",
        "securityfs",
        "pstore",
        "selinuxfs",
        "functionfs",
        "binfmt_misc",
        "autofs",
        "hugetlbfs",
        "mqueue",
        "fusectl",
        "tmpfs",
        "ramfs",
    )

    /**
     * 读取本进程可见的挂载表：`挂载点 → fstype`（1.7.2）。
     *
     * 数据来自 `/proc/self/mountinfo` 的第 5 列（挂载点）与 `-` 之后的第 1 列
     * （fstype）。实测该文件对应用 uid **完全可读**（`/proc/self/mountinfo`，
     * 156 行）。读不到时返回空表 —— 调用方据此退化为"不过滤"（行为与 1.7.1 一致，
     * 不会更糟）。
     *
     * ⚠️ 字段可能被内核转义（空格写成 `\040`、tab 写成 `\011`），这里做最小还原：
     * 只有需要**比较路径前缀**时才用得到，而正常挂载点不含这些字符。
     */
    fun mountTypes(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val lines = try {
            java.io.File("/proc/self/mountinfo").readLines()
        } catch (_: Throwable) {
            return out
        }
        for (line in lines) {
            val sep = line.indexOf(" - ")
            if (sep < 0) continue
            val left = line.substring(0, sep).split(' ')
            val right = line.substring(sep + 3).split(' ')
            val mountPoint = left.getOrNull(4) ?: continue
            val fsType = right.getOrNull(0) ?: continue
            if (!mountPoint.startsWith("/")) continue
            out[unescapeMountField(mountPoint)] = fsType
        }
        return out
    }

    /** 还原 mountinfo 的八进制转义（`\040` = 空格）—— 挂载点里才可能出现。 */
    private fun unescapeMountField(raw: String): String {
        if (!raw.contains('\\')) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 3 < raw.length) {
                val code = raw.substring(i + 1, i + 4).toIntOrNull(8)
                if (code != null) {
                    sb.append(code.toChar())
                    i += 4
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * [path] 是否**整棵都在**伪文件系统 / 内存文件系统下（⇒ 不该显示大小）。
     *
     * 判据：取 `path` 下**最长前缀匹配**的那个挂载点，看它的 fstype 是否在
     * [PSEUDO_FILESYSTEMS] 里。**最近的那个挂载点说了算** —— 于是
     * `/storage`（tmpfs）下挂着的 `/storage/emulated`（fuse）不会被误判，
     * `/data`（ext4）里的 `/data/local/tmp`（tmpfs）会被正确判成伪文件系统。
     *
     * @return 读不到挂载表时返回 `false`（不过滤 = 1.7.1 的行为）。
     */
    fun isPseudoFilesystem(path: String, mounts: Map<String, String> = mountTypes()): Boolean {
        if (mounts.isEmpty()) return false
        val normalized = canonical(path)
        var bestMount: String? = null
        var bestType: String? = null
        for ((mountPoint, fsType) in mounts) {
            val matches = normalized == mountPoint ||
                normalized.startsWith(if (mountPoint.endsWith("/")) mountPoint else "$mountPoint/")
            if (!matches) continue
            if (bestMount == null || mountPoint.length > bestMount.length) {
                bestMount = mountPoint
                bestType = fsType
            }
        }
        // 没有匹配（比如某些容器里 `/` 都没有记录）⇒ 不过滤。
        return bestType != null && bestType in PSEUDO_FILESYSTEMS
    }

    fun rootFallbackNames(): List<String> {
        val names = LinkedHashSet<String>()
        // 1) 挂载点。
        val mountinfo = try {
            java.io.File("/proc/self/mountinfo").readLines()
        } catch (_: Throwable) {
            emptyList()
        }
        for (line in mountinfo) {
            // 格式：`id parent major:minor root mountpoint options ... - fstype source super`
            // 第 5 个字段（下标 4）是挂载点。字段本身不含空格（内核会转义成  ）。
            val fields = line.split(' ')
            val mountPoint = fields.getOrNull(4) ?: continue
            if (!mountPoint.startsWith("/")) continue
            val top = mountPoint.removePrefix("/").substringBefore('/')
            if (top.isNotEmpty()) names.add(top)
        }
        // 2) `/` 下不能被发现的固定项：它们要么是软链（`/sdcard`）、要么是非挂载的
        //    普通文件（`/init`）。这两类在 Android 上**每个版本都在**，且与权限无关
        //    （它们只是名字）。列出来是为了让根目录看起来像根目录。
        names.addAll(ROOT_EXTRA_NAMES)
        return names.toList()
    }

    /**
     * `/` 下一定存在、但**不是挂载点**的那些名字（见 [rootFallbackNames]）。
     *
     * 只放"每个 Android 都有"的：软链卷别名 + init 相关文件。**不放**猜测性的
     * 路径（比如某个厂商特有的目录）—— 那不是"尽可能读"，那是编数据。
     */
    private val ROOT_EXTRA_NAMES: List<String> = listOf(
        "sdcard",
        "init",
        "init.environ.rc",
        "init.rc",
        "default.prop",
        "lost+found",
    )

    /**
     * 这个路径**是否需要** `MANAGE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE` 才谈得上读。
     *
     * ## 判据：只有共享存储（与它的别名）需要
     *
     * 共享存储 = `/storage/emulated/<user>`、`/storage/self/primary`、`/sdcard`、
     * 以及可移动卷 `/storage/XXXX-XXXX` 的**顶层**。这些路径在 Android 10+ 由
     * MediaProvider / FUSE 接管，普通应用 uid 的 `readdir` 直接被挡，因此权限位
     * 是**充分且必要**的判据。
     *
     * ## 为什么 `/storage/emulated` 本身**不**算
     *
     * 它只含数字用户目录，且 mode 是 `drwx--x---`（shell:everybody）—— 普通应用
     * 连列都列不出来（实测 EACCES）。把它算进"共享存储"会让上面那条
     * "读不了就如实报"变成"提前判死"，两者结果一样但**报错文案**不同
     * （`PermissionDenied` vs 别的），而逐条目处理正是本次要的效果。
     *
     * ## 为什么 `/data`、`/system` 之类**不**需要
     *
     * 它们的可读性与 `MANAGE_EXTERNAL_STORAGE` 完全无关（那个权限只管共享存储）。
     * 拿它当判据只会让"其实能列的目录"变成整页空白 —— 用户报的就是这个。
     *
     * 见 `docs/T2-SIZE-NOROOT.md` §2 的实测表。
     */
    fun requiresStorageGrant(path: String): Boolean {
        val normalized = canonical(path)
        if (isOnPrimaryStorage(normalized)) return true
        // 可移动卷：`/storage/XXXX-XXXX`（卷根及其下），以及 `/storage/emulated/<user>`。
        if (normalized == STORAGE_ROOT) return false
        if (!normalized.startsWith("$STORAGE_ROOT/")) return false
        val rest = normalized.removePrefix("$STORAGE_ROOT/")
        val first = rest.substringBefore('/')
        // `/storage/self` 是 `/storage/emulated/<user>` 的别名父目录，本身只是一层
        // 软链容器（实测可列），不算共享存储。
        if (first == "self") return false
        return true
    }

    /** 是否为应用专属目录（`Android/data/<appId>` 或 `Android/obb/<appId>`），无需权限即可访问。 */
    fun isAppSpecificDir(path: String, appId: String = APP_ID): Boolean {
        val normalized = canonical(path)
        val root = "$PRIMARY/Android"
        return normalized == "$root/data/$appId" || normalized.startsWith("$root/data/$appId/") ||
            normalized == "$root/obb/$appId" || normalized.startsWith("$root/obb/$appId/")
    }

    /**
     * 是否位于 **Android 11+ 被 FUSE 屏蔽的 `Android/data` / `Android/obb` 子树**里。
     *
     * 这一片区域是所有文件管理器都绕不过去的历史包袱，而且它有两层：
     * - `Android/data`、`Android/obb` **本身**就不可读（`opendir` 直接 EACCES）；
     * - 它们下面每个应用的目录更不可读。
     *
     * 实测（API 36 / emulator-5554，`MANAGE_EXTERNAL_STORAGE: allow`）：
     * ```
     * stat("/storage/emulated/0/Android/data")  → mode=0o42771（group 位看起来可读）
     * access(R_OK)                              → EACCES
     * File.listFiles()                          → null
     * ```
     * 也就是说**mode 位在这里会撒谎**。因此凡是在这片子树里（含两个目录本身），
     * 权限判定必须走实时的 `access`；列表页还要把这类目录如实标成
     * 「系统限制」而不是含糊的「读取目录失败」—— 后者会让用户以为是 bug
     * 或权限没授够，反复去点一个无论如何都修不好它的开关。
     *
     * @return 位于 `Android/data`、`Android/obb`（**含这两个目录本身**）时为 `true`。
     *   注意 `Android/media` 不在此列：它自 Android 11 起对所有应用可读。
     */
    fun isRestrictedAndroidPath(path: String): Boolean {
        val normalized = canonical(path)
        val data = "$PRIMARY/Android/data"
        val obb = "$PRIMARY/Android/obb"
        return normalized == data || normalized.startsWith("$data/") ||
            normalized == obb || normalized.startsWith("$obb/")
    }

    /**
     * `/storage/emulated` 这个**用户目录容器**（不是 `/storage/emulated/<user>`）。
     *
     * 0.1.64 用户反馈：进入 `/storage/emulated` 时如果原生/特权通道都列不出来，
     * 界面之前一直停留在错误/刷新观感。该目录在 Android 上通常只含数字用户目录，
     * 且 mode 是 `drwx--x---`，普通应用读不到；但用户仍需要能**进入这个节点**继续
     * 往上退 / 查看。因此 [HybridFileRepository] 在它读取失败时按"0 文件夹"兜底，
     * 让用户先进入，而不是被读失败卡死。
     *
     * 只认这一条路径：`/storage/emulated/0` 是真正的主存储卷，不能混用。
     */
    fun isStorageEmulatedContainer(path: String): Boolean =
        canonical(path) == "/storage/emulated"

    /**
     * 0.1.69：`/storage` 与 `/storage/emulated` 全链路读取失败时的**虚拟子文件夹名**。
     *
     * 用户原话：「`/storage/` 加载失败时必须显示 emulated 文件夹，`/storage/emulated/`
     * 加载失败时必须显示 0 文件夹，让用户起码可以调回去」。
     *
     * - `/storage` → `emulated`（下一跳 `/storage/emulated`）
     * - `/storage/emulated` → `0`（下一跳 `/storage/emulated/0`）
     *
     * 只认这两条容器路径；其它路径返回 `null`。
     */
    fun storageVirtualChildName(path: String): String? = when (canonical(path)) {
        STORAGE_ROOT -> "emulated"
        "/storage/emulated" -> "0"
        else -> null
    }

    /** 与 [storageVirtualChildName] 对应的虚拟子文件夹绝对路径；非容器路径返回 `null`。 */
    fun storageVirtualChildPath(path: String): String? {
        val normalized = canonical(path)
        val child = storageVirtualChildName(normalized) ?: return null
        return "$normalized/$child"
    }

    /** 是否位于共享存储主卷下。 */
    fun isOnPrimaryStorage(path: String): Boolean {
        val normalized = canonical(path)
        return normalized == PRIMARY || normalized.startsWith("$PRIMARY/")
    }

    /**
     * 相对共享存储卷根的深度：`/storage/emulated/0`（含 `/sdcard` 别名）为 0，
     * `/storage/emulated/0/DCIM/Camera` 为 2。不在主卷下的路径按完整段数计算。
     */
    fun depth(path: String): Int {
        val normalized = canonical(path)
        if (isOnPrimaryStorage(normalized)) return Paths.segments(normalized.removePrefix(PRIMARY)).size
        return Paths.segments(normalized).size
    }

    /**
     * 该路径是否还能「返回上一级」。
     *
     * ## ⚠️ 1.4.0：口径从「卷根是最顶层」改成「只有 `/` 是最顶层」
     *
     * 用户原话（第 ④ 条）：
     *
     * > 位于**内部存储时仍可返回上一级，不要置灰**，此时返回上一级后面包屑显示
     * > 完整路径而不是「内部存储」，如果又回到 /storage/emulated/0 目录则面包屑
     * > 又显示「内部存储」（不包含 /sdcard 等别名）
     *
     * 旧实现是 `Paths.volumeParentOrNull(...) != null`，它把 `/storage/emulated/0`
     * （含 `/sdcard`、`/storage/self/primary` 这两个别名 —— 因为 [canonical] 先展开）
     * 判成"没有上一级"，于是底栏的 ↑ 与列表的 `..` 行都**置灰**。用户现在要求
     * 那里是**可用的**：`/storage/emulated/0` → `/storage/emulated` → `/storage` → `/`。
     *
     * 因此改用 [Paths.parentOrNull]：只有真正的文件系统根 `/` 返回 `null`。
     * 别名照旧先规范化（`canonical("/sdcard") == "/storage/emulated/0"`），
     * 所以从 `/sdcard` 往上退到的是 `/storage/emulated`，**不是** `/`。
     *
     * **数据层的 `parentOf` 未同步改动**：`NativeFileRepository` /
     * `ShellFileRepository` 的 `parentOf` 表达的仍是"本卷最上层"（数据层口径），
     * 与界面导航的上界是两件事。上面这条注释是为了让下一个人知道
     * **这不是漏改**。
     */
    fun canGoUp(path: String): Boolean = Paths.parentOrNull(canonical(path)) != null
}
