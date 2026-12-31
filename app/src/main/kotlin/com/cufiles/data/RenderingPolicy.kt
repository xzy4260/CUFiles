package com.cufiles.data

/** A60 的第三方系统可能只保留产品代号。用户手动切换后以本地选择优先。 */
internal fun defaultLightRendering(model: String?, device: String?, product: String?): Boolean {
    val name = model.orEmpty().trim().uppercase()
    if (name in setOf("SM-A6060", "SM-A606Y", "SM-A606Y/DS", "GALAXY A60", "SAMSUNG GALAXY A60")) return true
    return listOf(device, product).any { id ->
        id.orEmpty().lowercase().split('_', '-').any { it == "a60q" || it == "a60qzh" || it == "a60qzc" }
    }
}
