plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// GitHub Actions 所用的仓库、运行序号与提交必须来自同一次运行。
val onActions = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
val officialRepository = "xzy4260/CUFiles"
val githubSlug = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")
fun validRepo(value: String) = githubSlug.matches(value) && value.substringAfter('/') !in setOf(".", "..")
val sourceRepo = if (onActions) {
    providers.environmentVariable("GITHUB_REPOSITORY").get().also { require(validRepo(it)) }
} else {
    val configured = providers.gradleProperty("cufiles.repository").orNull
    if (configured != null) configured.also { require(validRepo(it)) { "cufiles.repository 应为 owner/repository" } }
    else if (rootProject.file(".git").exists()) {
        val origin = providers.exec {
            commandLine("git", "remote", "get-url", "origin")
            workingDir(rootProject.projectDir)
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim().removeSuffix("/").removeSuffix(".git")
        origin.replaceFirst(Regex("^(?:https://github\\.com/|git@github\\.com:|ssh://git@github\\.com/)"), "")
            .takeIf { it != origin && validRepo(it) } ?: officialRepository
    } else officialRepository
}
val actionNumber = if (onActions) providers.environmentVariable("GITHUB_RUN_NUMBER").get()
    .also { require(it.matches(Regex("[1-9][0-9]*"))) } else ""
val actionSha = if (onActions) providers.environmentVariable("GITHUB_SHA").get()
    .also { require(it.matches(Regex("[0-9a-fA-F]{40}"))) } else ""

// 0.1.61：release 的 `produceReleaseComposeMapping` 任务会解析
// `org.jetbrains.kotlin:compose-group-mapping:2.4.21`，本工程固定离线构建且本地仓没有该构件。
// Compose mapping 文件只用于堆栈映射诊断，不影响运行时；关闭它即可在无网环境完成 release 构建。
composeCompiler {
    includeComposeMappingFile.set(false)
}

android {
    namespace = "com.cufiles"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.cufiles"
        minSdk = 24 // Miuix UI / Glass 0.9.5-rc07 支持 Android 7.0，模糊效果单独按能力启用。
        targetSdk = 37
        // ── 版本号规则：**0.1.x 累积制**（0.1.21 起；用户 0.1.21 原文）──────────
        //
        // 用户原话：
        //
        // > 「版本号逻辑调整，当前开发 0.1.x 版本，开发时每次迭代都在 x 上加 1，
        // >  x 可以无限叠加，无进制，当前开发的进度不要丢弃，一起叠加到 x 就行
        // >  （如 0.1.x 第一次开发就是 0.1.1，第二次 0.1.2，第十次 0.1.10，
        // >  第 100 次 0.1.100）」
        //
        // ## 规则（唯一真值源，就在这里）
        //
        // - **每次迭代**（一次交付 / 一次出包）x 加 1：`0.1.21` → `0.1.22` → … → `0.1.100`
        // - **无进制**：`0.1.9` 之后是 `0.1.10`（不是 `0.2.0`），`0.1.99` 之后是 `0.1.100`
        // - **无上限**：x 可以一直加，不整成 `0.2.0` / `1.0.0`
        // - **历史进度不丢弃**：`dist/` 里已发布 **20** 个版本（0.1.0~0.9.0 共 9 个
        //   + 1.0.0~1.7.2 共 11 个，见下面的逐个数核对），所以本次是第 **21** 次
        //   迭代 ⇒ `0.1.21`，而不是从 `0.1.1` 重新开始
        //
        // ## `versionCode` 与 x **对齐**
        //
        // Android 要求 `versionCode` 是单调递增的整数（升级安装的唯一判据），而 x 本身
        // 已经是一个"每次 +1 的整数"，所以直接令 `versionCode = x`，两者永远同增：
        // **以后每次改 `versionName = "0.1.(x+1)"` 时，`versionCode` 也必须是 x+1。**
        // 两个数字写成同一行上的相邻两行，就是为了让"只改一个"在 review 时一眼可见。
        //
        // ## 历史计数核对（用 `aapt2 dump badging` 读每个 APK 的 versionCode 实数）
        //
        // 实测命令（每个 APK 各跑一次，versionCode 单调 1..20，无跳号、无重号）：
        //
        // ```
        // $ aapt2 dump badging dist/CUFiles-<v>.apk | head -1
        // ```
        //
        // | 版本 | versionCode | | 版本 | versionCode |
        // |---|---|---|---|---|
        // | 0.1.0 | 1 | | 1.1.0 | 11 |
        // | 0.2.0 | 2 | | 1.2.0 | 12 |
        // | 0.3.0 | 3 | | 1.3.0 | 13 |
        // | 0.4.0 | 4 | | 1.4.0 | 14 |
        // | 0.5.0 | 5 | | 1.5.0 | 15 |
        // | 0.6.0 | 6 | | 1.6.0 | 16 |
        // | 0.7.0 | 7 | | 1.6.1 | 17 |
        // | 0.8.0 | 8 | | 1.7.0 | 18 |
        // | 0.9.0 | 9 | | 1.7.1 | 19 |
        // | 1.0.0 | 10 | | 1.7.2 | 20 |
        //
        // 25 个已发布 APK（20 历史 + 0.1.21/22/23/24/25）⇒ 本次是第 **26** 次迭代
        // ⇒ `versionName = "0.1.27"`、`versionCode = 27`。
        //
        // ⚠️ 计数口径说明（别把这一条记错）：`dist/archive/` 里 17 个 zip **不是**
        // 额外的迭代 —— 它们是 0.1.0~1.6.1 那 17 个 APK 的源码归档，与 `dist/*.apk`
        // 一一对应。**迭代次数只数 APK**（一个 APK = 一次交付 = x 加 1）。
        // 下一轮出包时先跑一遍上面那条 `aapt2` 命令数一遍，再写 x。
        //
        // ## 这里**不**碰的东西
        //
        // `ui/AgreementText.kt` 的 `AgreementText.VERSION = "1.0"` 是**协议文本版本**，
        // 与 App 版本完全无关（`data/OnboardingStore` 用它判断"用户同意过的那一版协议
        // 是不是当前这一版"）。改它会强制全体用户重新走一遍协议页 —— 绝对不动。
        versionCode = 111
        versionName = "0.1.111"
        buildConfigField("String", "SOURCE_REPOSITORY", "\"$sourceRepo\"")
        buildConfigField("String", "ACTION_NUMBER", "\"$actionNumber\"")
        buildConfigField("String", "ACTION_SHA", "\"$actionSha\"")
    }

    buildTypes {
        release {
            // 0.1.61：发布包改用 **release（非 debuggable）** 构建。
            //
            // 之前每次交付都发 `assembleDebug`：AGP 的 debug 包 `android:debuggable=true`，
            // 安装后 ART 默认以解释器 / 低档 dexopt 运行（run-from-apk），Compose
            // 的滚动、弹簧与转场都在解释执行，高刷屏也救不回来（见
            // docs/T2-SCROLL-PERF.md 的 "debug APK no-AOT trap"）。
            //
            // 这里发布包：
            // - `isDebuggable` 保持默认 false ⇒ 系统安装时做 AOT dexopt；
            // - 开启 R8 minify + 资源收缩（与 debug 同一套 proguard 规则，
            //   `-dontobfuscate` 保证反射库类名不变）；
            // - 签名复用 debug keystore：与已安装的旧版本证书一致，可直接覆盖升级。
            //   debug 构建仍保留给单测 / 调试，不受影响。
            // CI 只编译未签名包，独立的 Release 工作流使用发布环境中的原证书签名。
            if (!onActions) signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            // 1.6.0：debug 构建也启用 R8 收缩（**不混淆**）。
            //
            // 目的只有一个：裁掉 bcprov 里我们从不调用的
            // `org.bouncycastle.pqc.*`（后量子密码全家桶 —— 单个资源
            // `lowmcL5.bin.properties` 就有 750KB）。SMB 的 NTLM 只需要 MD4。
            //
            // 为什么要动 debug：当前发包走的是 `assembleDebug`，而包体已
            // 涨到 22.5MB（六个协议库），超过邮件附件 20MB 上限。
            //
            // `-dontobfuscate` 在 proguard-rules.pro 里：保持类名/方法名不变，
            // 避免 smbj 的 ASN.1 反射、jsch 的算法字符串查找、sardine 的
            // 反射被改名破坏。也就是说这里**只裁不用到的代码，不改名**。
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    lint {
        // 0.1.61：交付环境离线；release 的 `lintVitalAnalyzeRelease` 需要解析
        // `com.android.tools.lint:lint-gradle`，本地离线仓没有它。lint 是静态质量闸，
        // 不影响 release APK 构建与运行；禁用 release lint 以保持离线构建可复现。
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 完整测试进程需同时容纳源码扫描、归档夹具和 LZMA2 编码字典。
        unitTests.all { it.maxHeapSize = "768m" }
    }
}

// Resolve the Android variants against the project's existing AndroidX BOM and lifecycle stack.
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("org.jetbrains.compose.foundation:foundation"))
            .using(module("androidx.compose.foundation:foundation:1.13.0"))
        substitute(module("org.jetbrains.androidx.lifecycle:lifecycle-runtime"))
            .using(module("androidx.lifecycle:lifecycle-runtime:2.11.0"))
    }
}

dependencies {
    // Android 7 缺少 java.nio.file、java.time 和 java.util.Base64，供文件和网络操作使用。
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)

    // Miuix is the only implemented theme engine (see theme/ThemeEngines.kt).
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons.symbol)
    // Glass 材质层（miuix-glass 会传递依赖 miuix-blur / miuix-material / miuix-ui）。
    // 两者都落在项目内 gradle/local-repo，`--offline` 可解析；来源与 SHA256 见
    // docs/GLASS-MIGRATION.md。显式声明 miuix-blur 是因为我们在
    // `ui/glass/GlassSupport.kt` 里直接用 `rememberLayerBackdrop` / `layerBackdrop`
    // 搭 backdrop —— 不依赖传递依赖的偶然存在。
    implementation(libs.miuix.glass)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.material)
    implementation(libs.miuix.squircle)
    // MD2 / MD3E are explicit, unimplemented extension points; the dependencies are
    // wired now so implementing them later needs no build changes.
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // 特权通道：Shizuku / Dhizuku 官方 SDK（本地仓，--offline 可解析）
    // compileOnly 之外仍需 implementation：provider 要在 manifest 里被引用。
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.shizuku.aidl)
    implementation(libs.shizuku.shared)
    implementation(libs.dhizuku.api)

    // ---- 网络存储协议栈（1.5.0 用户第 10 条）----
    //
    // 六种协议的客户端全部是**纯 Java 库**，落在 gradle/local-repo（`--offline`
    // 可解析）。清单与取舍理由见 docs/T1-REMOTE-STORAGE.md §2，要点：
    //
    // | 协议 | 库 | 大小 |
    // |---|---|---|
    // | FTP / FTPS | commons-net 3.11.1 | 320K |
    // | SFTP | com.github.mwiede:jsch 2.28.9（**不是** com.jcraft 0.1.55） | 572K |
    // | SMB | smbj 0.13.0 + asn-one 0.6.0 | 660K |
    // | SMB 的 NTLM 加密 | bcprov-jdk15to18 1.75 | 5.7M |
    // | 日志门面 | slf4j-api 2.0.9（smbj 硬依赖） | 64K |
    //
    // **为什么 SFTP 用 mwiede 的分支而不是原版 0.1.55**：原版 2018 年后停更，
    // 只支持 `diffie-hellman-group1-sha1` / `ssh-rsa` 这类现代 OpenSSH 已默认
    // 关闭的算法 —— 对着 OpenSSH 8.8+ 的服务器会直接握手失败。mwiede 分支是
    // 事实标准（支持 curve25519 / rsa-sha2 / ed25519 / aes-gcm）。代价是它的
    // jar 带 `META-INF/versions/`（multi-release）与 `module-info`，Android 的
    // D8 处理这些会告警，因此仓库里那份是**剥掉 versions/ 与 module-info 后
    // 重新打包**的（原始 SHA256 与重打包命令记在 docs 里）。
    //
    // **为什么 SMB 需要 bcprov**：smbj 的 NTLM 认证要 MD4（NTOWFv1）、RC4
    // （会话密钥）、AES-CMAC（SMB3 签名），而 Android 的 `AndroidOpenSSL`
    // provider **不提供 MD4**。smbj 默认用 `BCSecurityProvider`；如果不给 BC，
    // 它退回 `JceSecurityProvider`，那条路径对 MD4 有一个内置软实现（能过），
    // 但 AES-CMAC 仍依赖平台 —— 显式带 BC 是唯一在所有 ROM 上都稳的组合。
    // 取 `jdk15to18`（5.7M）而不是 `jdk18on`（8.0M）：Android 的 dex 目标是
    // Java 8 字节码，前者正是为此编译的，且体积小 2.3M。
    implementation(libs.commons.net)
    // 0.1.81：压缩包只读浏览（归档解析与解压流）；xz 供 7z(LZMA2) / XZ 解码。
    implementation(libs.commons.compress)
    implementation(libs.xz)
    // Zip4j (Apache 2.0), vendored for the offline build. See app/libs/README.md.
    implementation(files("libs/zip4j-2.12.0.jar"))
    implementation(files("libs/apksig-9.5.3.jar"))
    // 0.1.81：RAR 只读浏览（RAR4/RAR5/7）；slf4j 复用既有 slf4j-api。
    implementation(libs.junrar) {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    implementation(libs.jsch)
    implementation(libs.smbj)
    implementation(libs.asn.one)
    implementation(libs.slf4j.api)
    implementation(libs.bcprov)

    // AGP 9.x no longer injects a test framework implicitly.
    testImplementation(libs.junit)
}
