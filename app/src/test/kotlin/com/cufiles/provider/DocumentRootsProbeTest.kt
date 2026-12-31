package com.cufiles.provider

import org.junit.Test

class DocumentRootsProbeTest {
    @Test
    fun probe() {
        val xml = java.io.File("src/main/res/xml/documents_provider.xml").readText()
        println("LEN=" + xml.length)
        println("BLOCKS=" + DocumentRoots.rootBlocks(DocumentRoots.stripComments(xml)))
        val r = DocumentRoots.parse(xml)
        println("ROOTS=" + r.roots)
        println("PROBLEMS=" + r.problems)
    }
}
