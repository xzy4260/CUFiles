package com.cufiles.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.71：文件区域上下滑动灵敏度只做「一点点」放大（1.15x）且只放大用户拖拽消费量。
 */
class FileAreaScrollSensitivityTest {

    @Test
    fun `default sensitivity is only a small increase`() {
        assertEquals(1.15f, FileAreaScrollSensitivity, 0.0001f)
        assertTrue("必须在 1.05..1.30 的「一点点」区间内", FileAreaScrollSensitivity in 1.05f..1.30f)
    }

    @Test
    fun `extra raw delta is fifteen percent of consumed and opposite sign per compose convention`() {
        // nested-scroll consumed.y 与 dispatchRawDelta 符号相反：上滑 consumed 为负 ⇒ raw delta 为正。
        assertEquals(-15f, amplifiedScrollDelta(100f), 0.001f)
        assertEquals(15f, amplifiedScrollDelta(-100f), 0.001f)
        assertEquals(0f, amplifiedScrollDelta(0f), 0.001f)
        assertEquals("sensitivity 不大于 1 时不得反向减速/补位移", 0f, amplifiedScrollDelta(100f, 1f), 0.001f)
        assertEquals(0f, amplifiedScrollDelta(100f, 0.9f), 0.001f)
    }
}
