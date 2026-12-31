pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven {
            url = uri("gradle/local-repo")
            content {
                includeGroup("top.yukonga.miuix.kmp")
                includeGroup("dev.rikka.shizuku")
                includeGroup("io.github.iamr0s")
                includeGroup("commons-net")
                includeGroup("com.github.mwiede")
                includeGroup("com.hierynomus")
                includeGroup("org.slf4j")
                includeGroup("org.bouncycastle")
                includeModule("org.jetbrains.kotlin", "kotlin-stdlib")
                includeModule("com.android.tools", "desugar_jdk_libs_nio")
                includeModule("com.android.tools", "desugar_jdk_libs_configuration_nio")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "CUFiles"
include(":app")
