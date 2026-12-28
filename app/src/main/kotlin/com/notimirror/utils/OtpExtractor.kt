package com.notimirror.utils

/**
 * Extracts 4-8 digit verification / OTP codes from Chinese and English notifications.
 * Requires OTP context keywords so phone numbers, prices, and order IDs do not false-trigger.
 */
object OtpExtractor {

    private val contextKeywords = listOf(
        "验证码", "校验码", "动态码", "安全码", "短信码", "确认码", "随机码",
        "登录码", "激活码", "认证码", "授权码", "动态密码", "一次性密码",
        "verification code", "verify code", "security code", "passcode",
        "one-time", "otp", "auth code", "login code", "2fa", "code is", "code:"
    )

    // Code right after a keyword (e.g. "验证码：123456", "code is 482910", "动态密码为 884210")
    private val afterKeywordRegex = Regex(
        """(?:验证码|校验码|动态码|安全码|短信码|确认码|随机码|登录码|激活码|认证码|授权码|动态密码|一次性密码|verification\s+code|verify\s+code|security\s+code|passcode|otp|auth\s+code|login\s+code|code)\s*(?:是|为|为：|:|：|is)?\s*[\[\(【「"']?(\d{4,8})[\]\)】」"']?(?!\d)""",
        RegexOption.IGNORE_CASE
    )

    // Code right before a keyword (e.g. "123456 是您的验证码", "482910 is your verification code")
    private val beforeKeywordRegex = Regex(
        """(?<!\d)(\d{4,8})\s*(?:是|为|is)?\s*(?:您的|你的|本次|your|the)?\s*(?:短信)?(?:验证码|校验码|动态码|安全码|确认码|登录码|动态密码|verification\s+code|security\s+code|otp|passcode)""",
        RegexOption.IGNORE_CASE
    )

    // Fallback standalone 4-8 digit number when context keyword is present anywhere in text
    private val standaloneDigitsRegex = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

    fun extract(vararg texts: String?): String? {
        val combined = texts.filterNotNull().filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isBlank()) return null

        val lower = combined.lowercase()
        val hasKeyword = contextKeywords.any { lower.contains(it) }
        if (!hasKeyword) return null

        afterKeywordRegex.find(combined)?.groupValues?.getOrNull(1)?.let { code ->
            if (!isLikelyYearOrFalsePositive(code, combined)) return code
        }

        beforeKeywordRegex.find(combined)?.groupValues?.getOrNull(1)?.let { code ->
            if (!isLikelyYearOrFalsePositive(code, combined)) return code
        }

        // Prefer 6-digit, then 4-digit, then other 5-8 digit candidates
        val candidates = standaloneDigitsRegex.findAll(combined)
            .map { it.groupValues[1] }
            .filter { !isLikelyYearOrFalsePositive(it, combined) }
            .toList()

        return candidates.firstOrNull { it.length == 6 }
            ?: candidates.firstOrNull { it.length == 4 }
            ?: candidates.firstOrNull()
    }

    private fun isLikelyYearOrFalsePositive(code: String, fullText: String): Boolean {
        if (code.length == 4) {
            val num = code.toIntOrNull() ?: return false
            if (num in 2020..2035 && (fullText.contains("${code}年") || fullText.contains("$code-"))) {
                return true
            }
        }
        return false
    }
}
