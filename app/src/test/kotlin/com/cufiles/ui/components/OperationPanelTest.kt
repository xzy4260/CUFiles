package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class OperationPanelTest {
    @Test
    fun `running state distinguishes the operation from a different current phase`() {
        assertEquals("", transferDetailStatus("正在复制", "正在复制", null))
        assertEquals("正在校验", transferDetailStatus("正在移动", "正在校验", null))
        assertEquals("正在终止…", transferDetailStatus("正在删除", "正在终止…", null))
    }

    @Test
    fun `finish replaces stale progress and keeps the reason instead of duplicating the title`() {
        assertEquals("已复制 2 项", transferDetailStatus("已完成", "完成", "已复制 2 项"))
        assertEquals("文件夹没有写入权限", transferDetailStatus("未完成", "正在复制", "文件夹没有写入权限"))
        assertEquals("", transferDetailStatus("已取消", "正在终止…", "已取消"))
    }
}
