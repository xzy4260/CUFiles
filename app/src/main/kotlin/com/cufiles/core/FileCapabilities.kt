package com.cufiles.core

/**
 * 双栏文件管理的数据层能力模型（0.1.24 / T2）。
 *
 * ## 为什么需要它（用户原话）
 *
 * > *「区分只读位置、虚拟根、权限不足和协议能力；不能执行的动作说明原因，
 * > 不要给出假成功」*
 *
 * 在这之前，「能不能删」这件事散落在各处的 `if` 里：`NativeFileRepository`
 * 靠 `File.canWrite()`、`RemoteFileRepository` 靠 `config.allowsWrites`、
 * 界面靠 `permissions.writable`。三套判据互不相干，结果是**同一件事有三种答案**，
 * 而其中最危险的一种是「默认允许」—— 界面把菜单项画出来，点下去才失败，
 * 失败文案还说不清原因。
 *
 * 这里把「能不能做」变成**一个可判定的值**（[Capability]），并规定：
 *
 * 1. **默认值必须是拒绝**（[Capability.DENIED_UNKNOWN]）：任何没有显式声明
 *    能力的通道 / 位置，一律不允许 —— 这与本轮清理掉的 A 类默认值陷阱
 *    （`= onEditRemoteStore` 这类"看起来能用"的默认）是同一族问题；
 * 2. **拒绝必须带原因**（[CapabilityDenial]），原因决定界面文案与是否给引导按钮；
 * 3. **判定是纯函数**（本文件的 `object`），因此可以被 JVM 单测完整钉死，
 *    不需要真机、不需要网络。
 *
 * ## 与 `FileRepository.canAccess` 的关系（刻意不合并）
 *
 * `canAccess()` 回答的是「**我有没有权限去判断**」（布尔三态里的第三态），
 * 用于 `HybridFileRepository` 的降级判据。它不是「能不能删」—— 把它当能力模型用
 * 会得到一个**默认允许**的判据（它的缺省实现是 `true`），正是上面第 1 条要禁止的。
 *
 * 因此能力模型**自己**声明默认值（拒绝），不继承任何既有方法的默认值。
 * `canAccess` 的既有语义本轮**不改**（它服务于降级链，改它会连带动摇
 * 「原生读不到 → Shizuku → Root」这条已经稳定的链路），但它的默认 `true` 被
 * 记录为**已知的遗留默认**，见 `docs/T2-FILE-OPS.md` §5.2。
 */
enum class FileAction(
    /** 面���向用户的中文名称（界面菜单直接用）。 */
    val label: String,
) {
    /** 新建文件 / 文件夹。 */
    CREATE("新建"),

    /** 重命名（同一目录内改名）。 */
    RENAME("重命名"),

    /** 删除。 */
    DELETE("删除"),

    /** 复制到另一个位置。 */
    COPY("复制"),

    /** 移动到另一个位置（可跨通道）。 */
    MOVE("移动"),

    /** 读取内容（流式下载 / 本地读）。 */
    READ_STREAM("读取内容"),

    /** 写入内容（流式上传 / 本地写）。 */
    WRITE_STREAM("写入内容"),
}

/**
 * 一个动作**为什么被拒绝**。
 *
 * 每一种都对应一句可执行的用户文案：不是「操作失败」，而是「为什么不行、
 * 要不要换个办法」。这是「不要给出假成功」的另一半 —— **拒绝也要说清楚**。
 */
enum class CapabilityDenial(
    /** 面向用户的短原因（界面菜单项旁的副标题）。 */
    val reason: String,
) {
    /**
     * 这条通道**没有声明**该能力（[Capability] 的默认值）。
     *
     * 刻意不是「允许」：一个还没接入 `copy` 的仓库，答案必须是"不行"，
     * 而不是"看起来行、点了才失败"。
     */
    NOT_IMPLEMENTED("该通道尚未接入此操作"),

    /** 只读位置：网络存储的「只读模式」、只读挂载、只读卷。 */
    READ_ONLY("该位置是只读的"),

    /**
     * 虚拟根：云端根 / 共享根 / 桶根 / 协议根。
     *
     * 它不是一个真实条目，删/改名/移动它没有意义（SMB 的共享根、S3 的桶根
     * 甚至不表现为对象）。界面上这些位置**不允许**被拖动或删除。
     */
    VIRTUAL_ROOT("这是存储的根目录，不能在本应用里改名或删除"),

    /** 权限不足（有解：去授权 / 换 Shizuku / Root 通道）。 */
    PERMISSION_DENIED("没有访问该位置的权限"),

    /** 协议能力缺失（S3 没有原子 rename、FTP 没有服务端 copy 等）。 */
    PROTOCOL_UNSUPPORTED("该协议不支持这个操作"),

    /** 位置类型不匹配（把本地位置喂给网络仓库这类编程错误）。 */
    LOCATION_TYPE("位置类型与该通道不匹配"),

    /** 目标与源是同一个条目（或源在目标之内）—— 自己复制自己。 */
    SELF_OR_DESCENDANT("源与目标是同一个位置，或目标在源之内"),

    /** 符号链接：无法在不伤及目标的前提下安全执行。 */
    SYMLINK_UNSAFE("符号链接无法安全地这样操作（会伤及链接指向的目标）"),

    /** 跨配置的远端：当前路由模型一个 `RemotePath` 只属于一条激活存储。 */
    CROSS_STORE_UNROUTED("两个位置属于不同的网络存储，当前无法直接互传"),

    /** 通道未就绪（Shizuku 握手未完成）—— 等一下重试即可，不是权限问题。 */
    CHANNEL_NOT_READY("通道正在连接，请稍候片刻"),
}

/**
 * 一个动作在该位置上的能力判定。
 *
 * **只允许两种状态**：允许、或拒绝并带原因。没有"未知"这个第三态 ——
 * 未知就是 [CapabilityDenial.NOT_IMPLEMENTED]（= 拒绝）。
 */
data class Capability(
    val allowed: Boolean,
    val denial: CapabilityDenial? = null,
    /** 更具体的一句补充（含路径、协议名等）；空串表示用 [denial] 的通用文案。 */
    val detail: String = "",
) {
    /** 面向用户的**拒绝**原因；允许时为空串。 */
    fun userReason(): String = when {
        allowed -> ""
        detail.isNotBlank() -> detail
        else -> denial?.reason ?: CapabilityDenial.NOT_IMPLEMENTED.reason
    }

    /**
     * 面向用户的**补充说明** —— 允许时也可能有（例如「S3 的移动不是原子的」）。
     *
     * ## 为什么允许的操作也需要一句提示
     *
     * 有一类能力是「能做，但和用户以为的不一样」：S3 没有原子 rename，移动其实是
     * copy + delete，中途失败会留下副本。把它判成"拒绝"是错的（用户就改不了名了），
     * 但**不说**也是错的 —— 那正是用户说的「不要给出假成功」：他以为"改名瞬间完成、
     * 要么成要么不成"，实际可能既改了名又多了一份。
     *
     * 所以 [Capability] 允许"允许 + 附带告警"这个组合：界面据此在确认框里补一句，
     * 而菜单项仍然是可点的。
     */
    fun userNote(): String = if (allowed) detail else userReason()

    companion object {
        /** 允许。 */
        fun allow(): Capability = Capability(allowed = true)

        /** 拒绝并给出原因（**默认形态**）。 */
        fun deny(denial: CapabilityDenial, detail: String = ""): Capability =
            Capability(allowed = false, denial = denial, detail = detail)

        /**
         * 最保守的默认值：**拒绝**，原因是「尚未接入」。
         *
         * 全项目所有「能力缺省」都必须用它，不能写 `Capability(allowed = true)`。
         */
        val DENIED_UNKNOWN: Capability = deny(CapabilityDenial.NOT_IMPLEMENTED)
    }
}

/**
 * 本地通道的能力表（纯函数）。
 *
 * @param writable 该位置**当前进程**是否可写（来自权限位或实时 `access`）。
 * @param isVirtualRoot 是否是卷根 / 文件系统根（`/`、`/storage/emulated/0`）。
 * @param isSymlink 该位置本身是否是符号链接。
 * @param isDirectory 是否目录。
 */
object LocalCapabilities {

    fun of(
        writable: Boolean,
        isVirtualRoot: Boolean = false,
        isSymlink: Boolean = false,
        isDirectory: Boolean = true,
    ): Map<FileAction, Capability> {
        // ── 卷根 / 文件系统根：**不能改名/删除/移动它自己**，但**可以往里写** ─────
        //
        // ⚠️ 这里曾经把 rootDenial 也套到「写入」上，结果是「复制到右栏」在
        // 右栏是 `/storage/emulated/0`（内部存储根）时**被禁用**。
        //
        // 实测现场（`docs/t5-e2e/29-menu-src.png`）：左栏在 `cufiles-t5src`、
        // **右栏停在「内部存储」根**，点「复制到右栏」没有任何反应 ——
        // 看上去像 bug，其实是能力表在静默拒绝一个**完全正常的操作**。
        //
        // 区分两件事（用户原话区分"虚拟根"与"权限不足"，这里再加一条更细的）：
        // | 动作 | 作用对象 | 卷根该不该拒 |
        // |---|---|---|
        // | RENAME / DELETE / MOVE | **根本身**（把它改名、删掉、移走） | ✅ 该拒 |
        // | CREATE / WRITE_STREAM | **根里的内容**（往里面放东西） | ❌ **不该拒** |
        //
        // 「内部存储」是用户最常往里复制东西的目标之一。把它禁用等于让
        // "复制到右栏"在默认布局（右栏在根）下**永久不可用** —— 那是把
        // 一个边界情况（不能删卷根）错误地放大成了主路径不可用。
        val rootDenial = if (isVirtualRoot) Capability.deny(CapabilityDenial.VIRTUAL_ROOT) else null
        // 写入只看「可不可写」与「是不是链接」，**不看是不是根**。
        val writeDenial = if (!writable) {
            Capability.deny(CapabilityDenial.PERMISSION_DENIED)
        } else {
            null
        }
        return mapOf(
            // 「新建」作用于**目录内容**：位置必须是目录，且可写。
            FileAction.CREATE to when {
                !isDirectory -> Capability.deny(CapabilityDenial.LOCATION_TYPE, "该位置不是目录")
                else -> writeDenial ?: Capability.allow()
            },
            FileAction.RENAME to (rootDenial ?: denied(FileAction.RENAME, writable)),
            FileAction.DELETE to (rootDenial ?: denied(FileAction.DELETE, writable)),
            // 复制 / 移动的**源**侧只需要可读；目标侧另算（见 forTargetOf）。
            FileAction.COPY to Capability.allow(),
            FileAction.MOVE to (rootDenial ?: Capability.allow()),
            FileAction.READ_STREAM to Capability.allow(),
            // 写进一个符号链接 = 写它的目标。世代如此但**不是用户以为的动作**，
            // 因此明确拒绝（用户要的是"作用于链接本身"）。
            FileAction.WRITE_STREAM to when {
                isSymlink -> Capability.deny(CapabilityDenial.SYMLINK_UNSAFE)
                else -> writeDenial ?: Capability.allow()
            },
        )
    }

    /**
     * 目标侧（「写到这里」）的能力：**只看可写性**。
     *
     * ⚠️ 刻意**不看** `isVirtualRoot`：目标侧的动作永远是"往这个目录里放东西"
     * （复制/移动到此处、在其中新建），而**卷根完全可以当目标** ——
     * `/storage/emulated/0` 就是用户最常复制的目的地。
     *
     * `isVirtualRoot` 的拒绝只对"把根**本身**改名/删除/移动"成立，
     * 那条在 [of] 的 RENAME/DELETE/MOVE 里已经表达。
     */
    fun forTargetOf(writable: Boolean, isVirtualRoot: Boolean = false): Capability = when {
        !writable -> Capability.deny(CapabilityDenial.PERMISSION_DENIED)
        else -> Capability.allow()
    }

    private fun denied(action: FileAction, writable: Boolean): Capability =
        if (writable) {
            Capability.allow()
        } else {
            Capability.deny(CapabilityDenial.PERMISSION_DENIED, "没有权限执行「${action.label}」")
        }
}

/**
 * 六协议的静态能力表（纯函数，无网络）。
 *
 * ## 这张表的口径：**只声明真的实现了的**
 *
 * 它与 `RemoteClient` 的接口注释那张矩阵是同一件事的两处表述，但**用途不同**：
 * 接口注释是给人的文档，这里是给界面的判据。两者必须逐条一致 ——
 * 不一致的后果是界面画出一个点了必然失败的菜单项。
 *
 * ## 为什么 `COPY` 在 S3/FTP/SMB 上是「有条件允许」
 *
 * 这些协议**没有服务端拷贝**（SMB 有 `remoteCopyTo`，但源头受限；FTP 完全没有）。
 * 我们的折中是一致的：**跨位置的复制由数据层用流式读写实现**（`RemoteTransfer`），
 * 因此「复制」在能力上是允许的；但**同一条连接内的服务端快拷**只有 S3 有。
 * 这里回答的是「用户能不能发起复制」，所以是允许；具体走哪条路径由数据层决定。
 */
object ProtocolCapabilities {

    fun of(protocol: RemoteProtocolRef): Map<FileAction, Capability> = mapOf(
        FileAction.CREATE to allow(),
        FileAction.RENAME to renameCapability(protocol),
        FileAction.DELETE to allow(),
        FileAction.COPY to allow(),
        FileAction.MOVE to moveCapability(protocol),
        FileAction.READ_STREAM to allow(),
        FileAction.WRITE_STREAM to allow(),
    )

    /**
     * 重命名：S3 **非原子**（copy + delete），其余五个协议都是原子的 `rename`。
     *
     * ## 为什么逐个列全而不是 `else`
     *
     * 这个 `when` 是**能力模型的判据本身**。写 `else -> allow()` 的后果是：
     * 将来新增第七个协议时，它会**静默**落进 `else`，得到一个"允许重命名"
     * 的答案 —— 而那个协议可能根本没有 rename。
     *
     * 写全六项之后，新增协议会让**编译器**在这里报错，被迫做决定。
     * 这与 `canAccess() = true` 那个「没覆盖就假成功」的遗留默认值是同一族问题，
     * 只是方向相反（一个是假成功、一个是假失败），两者**都必须**由编译器接管。
     */
    private fun renameCapability(protocol: RemoteProtocolRef): Capability = when (protocol) {
        RemoteProtocolRef.ONEDRIVE -> Capability.allow()
        RemoteProtocolRef.FTP -> Capability.allow()
        RemoteProtocolRef.FTPS -> Capability.allow()
        RemoteProtocolRef.SFTP -> Capability.allow()
        RemoteProtocolRef.SMB -> Capability.allow()
        RemoteProtocolRef.WEBDAV -> Capability.allow()
        RemoteProtocolRef.S3 -> Capability.allow()
    }

    /**
     * 移动：同一条连接内**原地 rename**（S3 是 copy + delete，非原子）。
     *
     * 「跨配置」的移动能不能做不在本函数里 —— 那取决于两端是不是同一条存储，
     * 只有发起时才知道（见 `FileOperations.move`）。
     *
     * S3 **允许**移动，但把「非原子」写进 detail：对象存储没有原子 rename，
     * 只能 copy + delete，两步之间失败会留下副本。拒绝它会让 S3 用户
     * 连"改个名"都做不到（那比"非原子"更糟）；因此允许 + 如实告知。
     */
    private fun moveCapability(protocol: RemoteProtocolRef): Capability = when (protocol) {
        RemoteProtocolRef.ONEDRIVE -> Capability.allow()
        RemoteProtocolRef.FTP -> Capability.allow()
        RemoteProtocolRef.FTPS -> Capability.allow()
        RemoteProtocolRef.SFTP -> Capability.allow()
        RemoteProtocolRef.SMB -> Capability.allow()
        RemoteProtocolRef.WEBDAV -> Capability.allow()
        RemoteProtocolRef.S3 -> Capability(
            allowed = true,
            denial = null,
            detail = "对象存储的移动是非原子操作（复制成功后再删除原对象，中途失败会留下副本）",
        )
    }

    private fun allow(): Capability = Capability.allow()

    /**
     * 该协议**是否真的能报符号链接**。
     *
     * 只有 SFTP（`lstat` / `readlink`）与 SMB（reparse point）有依据；
     * FTP / FTPS / WebDAV / S3 **没有符号链接概念** —— 它们的 `isSymlink` 必须恒
     * `false`，绝不能凭文件名或猜测标记。
     *
     * 同样逐个列全：新增协议若忘了声明，编译器会让这里报错。
     */
    fun reportsSymlinks(protocol: RemoteProtocolRef): Boolean = when (protocol) {
        RemoteProtocolRef.ONEDRIVE -> false
        RemoteProtocolRef.SFTP -> true
        RemoteProtocolRef.SMB -> true
        RemoteProtocolRef.FTP -> false
        RemoteProtocolRef.FTPS -> false
        RemoteProtocolRef.WEBDAV -> false
        RemoteProtocolRef.S3 -> false
    }
}

/**
 * 协议标识（与 `data.remote.RemoteProtocol` 一一对应的**核心层**镜像）。
 *
 * ## 为什么核心层要自己有一个枚举
 *
 * `core/` 不依赖 `data/remote/`（`FileLocation` 在 core，`RemotePath` 也被 core
 * 的路径运算用到）。如果能力表直接引用 `data.remote.RemoteProtocol`，core 就会
 * 反向依赖数据层，`DualPaneNavigator` / `PathBreadcrumb` 这些纯路径代码会被拖上
 * 网络协议栈的编译依赖。
 *
 * 因此这里只放「能力判定需要的那几个名字」，由数据层做一次性映射
 * （`RemoteProtocol.toCapabilityRef()`），并在单测里钉死**双向覆盖**：
 * 六种协议一个都不能少，否则新增协议会静默落进 `else` 分支。
 */
enum class RemoteProtocolRef {
    ONEDRIVE,
    FTP,
    FTPS,
    SFTP,
    SMB,
    WEBDAV,
    S3,
}
