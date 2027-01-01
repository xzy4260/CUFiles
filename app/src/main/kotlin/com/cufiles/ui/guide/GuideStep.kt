package com.cufiles.ui.guide

import com.cufiles.ui.AgreementText

internal enum class GuideStep(val title: String, val subtitle: String, val sections: List<AgreementText.Section> = emptyList()) {
    WELCOME("欢迎使用 CUFiles", "两个目录并排看，整理文件更轻松"),
    USE("使用声明", "软件使用、分发与许可条款", AgreementText.use),
    PRIVACY("隐私与数据", "数据处理方式与权限管理", AgreementText.privacy),
    DISCLAIMER("免责声明", "操作风险与责任范围", AgreementText.risks),
    ACCESS("文件访问权限", "授予任一项即可继续，也可以同时授予多项"),
    READY("准备就绪", "从双栏开始整理你的文件"),
    ;

    val previous get() = entries.getOrNull(ordinal - 1)

    fun next(accepted: Boolean, accessVerified: Boolean): GuideStep? = when {
        ordinal >= DISCLAIMER.ordinal && !accepted -> null
        this == ACCESS && !accessVerified -> null
        else -> entries.getOrNull(ordinal + 1)
    }

    companion object {
        fun resume(key: String?, accepted: Boolean, resumeAccess: Boolean): GuideStep {
            val saved = entries.firstOrNull { it.name == key }
            return when {
                saved == null -> if (resumeAccess && accepted) ACCESS else WELCOME
                !accepted && saved.ordinal >= ACCESS.ordinal -> WELCOME
                saved == READY -> ACCESS // A process restart requires a fresh permission check.
                else -> saved
            }
        }
    }
}
