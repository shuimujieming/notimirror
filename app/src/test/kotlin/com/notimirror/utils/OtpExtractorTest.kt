package com.notimirror.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpExtractorTest {

    @Test
    fun extractsChineseSmsOtpCodes() {
        assertEquals("123456", OtpExtractor.extract("【淘宝】验证码123456，5分钟内有效，请勿泄露。"))
        assertEquals("884210", OtpExtractor.extract("【中国移动】您的动态密码为 884210，请在3分钟内输入"))
        assertEquals("6391", OtpExtractor.extract("登录验证码：6391（10分钟内有效）"))
        assertEquals("847291", OtpExtractor.extract("847291 是您的支付宝校验码，切勿告知他人"))
        assertEquals("592014", OtpExtractor.extract("验证码", "【微信】2026年12月28日登录验证码[592014]"))
    }

    @Test
    fun extractsEnglishOtpCodes() {
        assertEquals("482910", OtpExtractor.extract("Your verification code is 482910."))
        assertEquals("9034", OtpExtractor.extract("9034 is your security code for GitHub"))
        assertEquals("771234", OtpExtractor.extract("OTP: 771234"))
    }

    @Test
    fun ignoresNonOtpNumbers() {
        assertNull(OtpExtractor.extract("您的快递已到达菜鸟驿站，取件电话13800138000"))
        assertNull(OtpExtractor.extract("您尾号4829的银行卡消费128.50元"))
        assertNull(OtpExtractor.extract("好大儿，晚上8点吃饭"))
    }
}
