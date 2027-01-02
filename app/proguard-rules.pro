# CUFiles / ProGuard rules.
#
# 0.1.61 起 debug 与 release 都启用 R8（`isMinifyEnabled = true`）；release 也开启
# 资源收缩且不是 debuggable（系统安装后走 AOT / baseline profile 预编译）。

# Keep the entry points referenced from the manifest by name.
-keep class com.cufiles.MainActivity { *; }
-keep class com.cufiles.App { *; }
-keep class com.cufiles.audio.AudioDecoder { *; }
-keep class com.cufiles.ui.font.FontEngine { *; }

# apksig reads ASN.1 models through annotated fields and no-arg constructors.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod

# Read-only viewer extension contract. Keep property accessors available to host-provided modules.
-keep public class com.cufiles.ui.media.MediaDocument { public *; }
-keep public class com.cufiles.ui.media.MediaProperties { public *; }
-keep public class com.cufiles.ui.media.MediaTrack { public *; }
-keep public class com.cufiles.ui.media.MediaInfoGroup { public *; }
-keep public interface com.cufiles.ui.media.MediaInfoProvider { public *; }
-keep public enum com.cufiles.ui.media.MediaKind { public *; }
-keep @interface com.android.apksig.internal.asn1.Asn1Class
-keep @interface com.android.apksig.internal.asn1.Asn1Field
-keep @com.android.apksig.internal.asn1.Asn1Class class * { *; }

# Compose / Miuix ship their own consumer rules; nothing extra is required here.
-dontwarn org.jetbrains.annotations.**

# ---- 1.6.0：R8 收缩规则（debug 也启用了 minify）----
#
# `-dontobfuscate` 是**必须**的：我们只用 R8 裁代码，不做改名。
# smbj 的 ASN.1 解码、jsch 的算法工厂、sardine 与 JSON 序列化都靠
# 类名/方法名字符串查找，一改名就在运行时炸。
-dontobfuscate

# 反射/字符串查找入口：整包保留
-keep class com.hierynomus.** { *; }

# ---- 0.1.23：JSch 的密码学实现必须 keep（**「SFTP 连不上任何服务器」的根因**）----
#
# JSch 的 `JSch` 类静态初始化把全套密码学实现写成**字符串**再 `Class.forName`：
#
#   com.jcraft.jsch.jce.Random / DH / ECDHN / HMACSHA256 / AES256GCM / …
#   com.jcraft.jsch.bc.*（BouncyCastle 分支：EdDSA / 后量子 / CAST / Twofish 等可选算法）
#
# R8 的"按可达性裁剪"看不到这些字符串，于是 debug 构建（`isMinifyEnabled = true` 且
# 只 keep 了 `com.hierynomus.**`）把它们整包删掉。运行时后果**不是**"某个算法不可用"，
# 而是 `Session.connect` 的第一步就抛：
#
#   JSchException: java.lang.ClassNotFoundException: com.jcraft.jsch.jce.Random
#
# 也就是说：**0.1.22 这个 APK 里的 SFTP 一个服务器都连不上**（与服务器、密码、端口无关）。
#
# 实测证据：
# - 装机 0.1.22 的 `classes.dex` 里 `com/jcraft/jsch/*` 有 147 个类，
#   `com/jcraft/jsch/jce/*` 有 **0** 个；而 `JSch.class` 常量池里 `jce.` 名字有 **62** 个。
# - 用同一版 jsch-2.28.9.jar 只删掉 `jce/` 与 `bc/` 两个包后跑最小复现，抛出的正是上面那条。
#
# ## 为什么 keep 的是**整个 `com.jcraft.jsch` 包**，不是只 `jce.*` + `bc.*`
#
# 我一开始只 keep 了 `jce.**` + `bc.**`（理由是"算法实现都在那两个子包"），
# **装机实测证明这个判断是错的**。0.1.23 的实机 logcat（`adb logcat -s CUFilesPrivilege`）：
#
#   W CUFilesPrivilege: [Remote] 连接 失败（已分类）：
#         SSH 连接失败：java.lang.ClassNotFoundException: com.jcraft.jsch.DHEC256
#
# `DHEC256` 是 **`com.jcraft.jsch` 顶层**的类（不是 `jce.*`），它同样只被
# **字符串**引用：`JSch` 的 `KeyExchange` 表里写的是 `"ecdh-sha2-nistp256"` →
# `"com.jcraft.jsch.DHEC256"`。同类还有 `DHECN` / `DHG14` / `DHGEX` / `DHX` /
# `UserAuthPublicKey` / `HMACSHA256` 之外的一批 `Channel*` / `Request*`。
#
# 也就是说：**"按名字加载的类"分布在不止两个子包**。只 keep 子包 = 换一个算法就再炸一次
# （这正是本条注释写下来的原因 —— 别再"精确到子包"了）。
#
# 代价：整包 keep 会连带保住 `PageantConnector`（Windows 专用 SSH-agent），
# 它静态引用 `com.sun.jna.*`，本工程没有 JNA 依赖。R8 会报
# `ERROR: R8: Missing class com.sun.jna.Memory`。这条**不能让 keep 收窄来躲**，
# 只能 `-dontwarn` —— 下面两行就是干这个的（Android 上 Pageant 永不执行）。
-keep class com.jcraft.jsch.** { *; }
# Windows / GSSAPI / JZlib 的可选分支引用桌面 JDK 与 JNA 的类，Android 上不存在也不该执行：
# 用 `-dontwarn`（**不是** keep）—— keep 会把这些代码打进 APK。
-dontwarn com.jcraft.jsch.**
-dontwarn com.sun.jna.**
-keep class net.schmizz.** { *; }
-keep class org.bouncycastle.crypto.digests.MD4Digest { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class * extends java.security.Provider { *; }
-keep class * implements java.security.spec.AlgorithmParameterSpec { *; }

# bcprov 的 LDAP/CRL 支持引用 `javax.naming.*`（Android 没有 LDAP），
# 我们从不使用 X509LDAPCertStore/CrlCache —— 这些是 **dontwarn** 而不是 keep：
# 对应代码路径永远不会被调用，R8 会在收缩时把它们连同引用一起丢掉。
-dontwarn javax.naming.**
-dontwarn org.bouncycastle.jce.provider.X509LDAPCertStoreSpi
-dontwarn org.bouncycastle.jce.provider.CrlCache
-dontwarn org.bouncycastle.x509.**
-dontwarn org.bouncycastle.pqc.**
# Please add these rules to your existing keep rules in order to suppress warnings.
# This is generated automatically by the Android Gradle plugin.
# MBassador instantiates these handlers using the exact SubscriptionContext constructor at runtime.
-keep class net.engio.mbassy.dispatch.** { *; }
-keep class net.engio.mbassy.subscription.** { *; }
-keep class net.engio.mbassy.listener.** { *; }
# MBassador's optional Java EE expression filters are unused by SMBJ event subscribers.
-dontwarn javax.el.BeanELResolver
-dontwarn javax.el.ELContext
-dontwarn javax.el.ELResolver
-dontwarn javax.el.ExpressionFactory
-dontwarn javax.el.FunctionMapper
-dontwarn javax.el.ValueExpression
-dontwarn javax.el.VariableMapper
-dontwarn org.ietf.jgss.GSSContext
-dontwarn org.ietf.jgss.GSSCredential
-dontwarn org.ietf.jgss.GSSException
-dontwarn org.ietf.jgss.GSSManager
-dontwarn org.ietf.jgss.GSSName
-dontwarn org.ietf.jgss.Oid

# ── jsch / 依赖库的可选平台能力（0.1.23 补）──────────────────────────────
#
# R8 报 "Missing classes detected"，全部是**可选平台/可选日志后端**，Android 上不存在
# 或不该被打包。逐条来自 AGP 生成的 `app/build/outputs/mapping/debug/missing_rules.txt`。
#
# | 组 | 谁引用 | 为什么 Android 上不需要 |
# |---|---|---|
# | `com.sun.jna.platform.win32.*` | jsch `PageantConnector` | Pageant 是 **Windows** 的 SSH-agent，Android 不存在 |
# | `org.apache.logging.log4j.*`  | jsch `Log4j2Logger`   | 可选日志后端，我们不用 log4j |
# | `org.bouncycastle.crypto.*MLKEM*` 等 | bcprov 抗量子算法 | 依赖 JDK 21+ 的 KEM API，Android 没有；我们用的是 MD4/经典算法 |
# | `org.ietf.jgss.MessageProp`   | jsch GSSAPI 支持 | Android 没有 JGSS |
# | `org.newsclub.net.unix.*`     | junixsocket（jsch 的可选依赖） | 我们用 java.net，不走 unix domain socket |
#
# 全部用 `-dontwarn`（**不是** `-keep`）：keep 会把根本不用的类拉进 APK、增大体积。
-dontwarn com.sun.jna.platform.win32.WinDef$WPARAM
-dontwarn com.sun.jna.platform.win32.WinNT$HANDLE
-dontwarn com.sun.jna.platform.win32.WinUser$COPYDATASTRUCT
-dontwarn org.apache.logging.log4j.Level
-dontwarn org.apache.logging.log4j.Logger
-dontwarn org.apache.logging.log4j.LogManager
-dontwarn org.bouncycastle.crypto.DefaultBufferedBlockCipher
-dontwarn org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
-dontwarn org.bouncycastle.crypto.kems.MLKEMExtractor
-dontwarn org.bouncycastle.crypto.modes.CTRModeCipher
-dontwarn org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
-dontwarn org.bouncycastle.crypto.params.MLKEMParameters
-dontwarn org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
-dontwarn org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
-dontwarn org.ietf.jgss.MessageProp
-dontwarn org.newsclub.net.unix.AFUNIXServerSocketChannel
-dontwarn org.newsclub.net.unix.AFUNIXSocketAddress
-dontwarn org.newsclub.net.unix.AFUNIXSocketChannel

# ---- 0.1.61：release（R8 优化开启）后仍保留 APK 九闸所需的语义符号 ----
#
# 之前交付物是 debuggable debug 包，R8 的优化与本地变量表剥离都没有生效，所以
# `tools/check-apk-gates.sh` 的闸①/②/⑦能直接看到这些符号。release 包开启优化后：
# · CrossPaneDragHost.upsertRow/removeRow/getDraggedRow 会被内联并删除方法定义；
# · Compose 源码信息 / 调试名（onSemanticLongClick / collapseRect）会被 R8 剥离。
# 这里保留三个成员定义（闸①/⑦需要），并保留源文件 / 行号 / 本地变量调试属性
# 方便崩溃栈定位；闸②对 release 走 FileRow 签名回退（见 tools/check-apk-gates.sh）。
# 调用点仍可被 R8 内联优化，不改变热路径性能。
-keepattributes SourceFile,LineNumberTable,LocalVariableTable,LocalVariableTypeTable,MethodParameters
-keepclassmembers class com.cufiles.ui.browser.CrossPaneDragHost {
    public kotlin.Pair getDraggedRow();
    public void upsertRow(...);
    public void removeRow(...);
}
