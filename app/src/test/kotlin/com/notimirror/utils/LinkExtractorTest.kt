package com.notimirror.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkExtractorTest {

    @Test
    fun extractsCleanHttpAndHttpsUrls() {
        assertEquals(
            "https://github.com/shuimujieming/notimirror",
            LinkExtractor.extractFirstUrl("快看这个项目：https://github.com/shuimujieming/notimirror，超好用！")
        )
        assertEquals(
            "http://example.com/path?a=1&b=2",
            LinkExtractor.extractFirstUrl("请打开(http://example.com/path?a=1&b=2)完成确认。")
        )
    }

    @Test
    fun returnsNullWhenNoUrlPresent() {
        assertNull(LinkExtractor.extractFirstUrl("晚上吃火锅吗？"))
        assertNull(LinkExtractor.extractFirstUrl("验证码 123456"))
    }
}
