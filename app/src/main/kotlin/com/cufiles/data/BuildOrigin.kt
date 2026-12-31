package com.cufiles.data

import com.cufiles.BuildConfig

/** 运行编号用于展示，完整 SHA 用于定位源码。 */
internal class BuildOrigin(repository: String, val number: String, val sha: String) {
    val repositoryUrl = repository.takeIf { it.isNotBlank() }?.let { "https://github.com/$it" }
    val commitUrl = if (number.isNotBlank() && sha.isNotBlank() && repositoryUrl != null) "$repositoryUrl/commit/$sha" else null
    val shortSha get() = sha.take(7)

    companion object {
        val current = BuildOrigin(BuildConfig.SOURCE_REPOSITORY, BuildConfig.ACTION_NUMBER, BuildConfig.ACTION_SHA)
    }
}
