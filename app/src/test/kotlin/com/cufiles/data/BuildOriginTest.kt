package com.cufiles.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuildOriginTest {
    private val hash = "ab12345" + "9".repeat(33)

    @Test fun `a numbered build links to its exact revision including in a fork`() {
        val origin = BuildOrigin("sample/CUFiles-fork", "172", hash)
        assertEquals("172", origin.number)
        assertEquals("ab12345", origin.shortSha)
        assertEquals("https://github.com/sample/CUFiles-fork", origin.repositoryUrl)
        assertEquals("https://github.com/sample/CUFiles-fork/issues/new", origin.issuesUrl)
        assertEquals("https://github.com/sample/CUFiles-fork/commit/$hash", origin.commitUrl)
    }

    @Test fun `local builds do not manufacture a workflow number or revision`() {
        val local = BuildOrigin("sample/CUFiles", "", "")
        assertEquals("https://github.com/sample/CUFiles", local.repositoryUrl)
        assertNull(local.commitUrl)
        assertNull(BuildOrigin("", "", "").repositoryUrl)
        assertNull(BuildOrigin("", "", "").issuesUrl)
        assertNull(BuildOrigin("", "172", hash).commitUrl)
        assertNull(BuildOrigin("sample/CUFiles", "172", "").commitUrl)
        val verifiedLocal = BuildOrigin("sample/CUFiles", "", hash)
        assertEquals("https://github.com/sample/CUFiles/commit/$hash", verifiedLocal.commitUrl)
        assertEquals("ab12345", verifiedLocal.shortSha)
    }
}
