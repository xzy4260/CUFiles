package com.cufiles.data

import com.cufiles.BuildConfig

/** 用短 SHA 展示提交，用完整 SHA 定位源码。运行编号仅记录 Actions 来源。 */
internal class BuildOrigin(repository: String, val number: String, val sha: String) {
    val repositoryUrl = repository.takeIf { it.isNotBlank() }?.let { "https://github.com/$it" }
    val issuesUrl = repositoryUrl?.let { "$it/issues/new" }
    val commitUrl = repositoryUrl?.takeIf { sha.isNotBlank() }?.let { "$it/commit/$sha" }
    val shortSha get() = sha.take(7)

    companion object {
        val current = BuildOrigin(BuildConfig.SOURCE_REPOSITORY, BuildConfig.ACTION_NUMBER, BuildConfig.SOURCE_SHA)
    }
}
