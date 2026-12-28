package com.notimirror.utils

import android.content.Context
import android.content.Intent

/**
 * Maps iOS bundle identifiers to corresponding Android package names so tapping a mirrored
 * notification on the tablet can jump directly into the local app (if installed).
 */
object AppJumpMapper {

    private val iosToAndroidPackages: Map<String, List<String>> = mapOf(
        "com.tencent.xin" to listOf("com.tencent.mm"),
        "com.tencent.mqq" to listOf("com.tencent.mobileqq"),
        "com.tencent.tim" to listOf("com.tencent.tim"),
        "com.tencent.ww" to listOf("com.tencent.wework"),
        "com.alibaba.DingTalk" to listOf("com.alibaba.android.rimet"),
        "com.laiwang.DingTalk" to listOf("com.alibaba.android.rimet"),
        "com.bytedance.ee.lark" to listOf("com.ss.android.lark"),
        "com.bytedance.ee.feishu" to listOf("com.ss.android.lark"),
        "com.ss.android.lark" to listOf("com.ss.android.lark"),
        "com.ss.iphone.ugc.Aweme" to listOf("com.ss.android.ugc.aweme"),
        "com.ss.iphone.ugc.aweme.lite" to listOf("com.ss.android.ugc.aweme.lite"),
        "com.xingin.discover" to listOf("com.xingin.xhs"),
        "tv.danmaku.bilianime" to listOf("tv.danmaku.bilibilihd", "tv.danmaku.bili"),
        "com.sina.weibo" to listOf("com.sina.weibo"),
        "com.alipay.iphoneclient" to listOf("com.eg.android.AlipayGphone"),
        "com.taobao.taobao4iphone" to listOf("com.taobao.taobao"),
        "com.taobao.fleamarket" to listOf("com.taobao.idlefish"),
        "com.360buy.jdmobile" to listOf("com.jingdong.app.mall"),
        "com.xunmeng.pinduoduo" to listOf("com.xunmeng.pinduoduo"),
        "com.meituan.imeituan" to listOf("com.sankuai.meituan"),
        "me.ele.ios.eleme" to listOf("me.ele"),
        "ph.telegra.Telegraph" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "com.discord.Discord" to listOf("com.discord"),
        "com.zhihu.ios" to listOf("com.zhihu.android"),
        "com.netease.cloudmusic" to listOf("com.netease.cloudmusic"),
        "com.tencent.QQMusic" to listOf("com.tencent.qqmusic"),
        "com.google.Gmail" to listOf("com.google.android.gm"),
        "com.microsoft.Office.Outlook" to listOf("com.microsoft.office.outlook"),
        "net.whatsapp.WhatsApp" to listOf("com.whatsapp")
    )

    fun resolveLaunchIntent(context: Context, iosBundleId: String): Intent? {
        if (iosBundleId.isBlank()) return null
        val pm = context.packageManager
        val candidates = iosToAndroidPackages[iosBundleId] ?: listOf(iosBundleId)
        for (pkg in candidates) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return intent
            }
        }
        return null
    }

    fun hasLocalApp(context: Context, iosBundleId: String): Boolean =
        resolveLaunchIntent(context, iosBundleId) != null
}
