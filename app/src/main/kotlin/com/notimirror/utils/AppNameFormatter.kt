package com.notimirror.utils

import com.notimirror.data.NotificationRepository

/**
 * Formats iOS app bundle identifiers into user-friendly app names.
 *
 * If a repository is provided, it first checks the dynamic cache of names
 * fetched from iOS via GetAppAttributes. Falls back to hardcoded mappings
 * if not found in cache.
 */
object AppNameFormatter {

    fun format(appIdentifier: String, repository: NotificationRepository? = null): String {
        if (appIdentifier.isBlank()) return "Unknown"

        // Check dynamic cache from iOS first (if repository provided)
        repository?.let {
            val cachedName = it.getAppDisplayName(appIdentifier)
            if (cachedName != appIdentifier) {
                return cachedName  // Found in cache
            }
        }

        // Fall back to hardcoded common iOS app bundle IDs (used only before iOS GetAppAttributes returns)
        return when (appIdentifier) {
            "com.tencent.xin" -> "微信"
            "com.tencent.mqq" -> "QQ"
            "com.tencent.tim" -> "TIM"
            "com.tencent.ww" -> "企业微信"
            "com.alibaba.DingTalk", "com.laiwang.DingTalk" -> "钉钉"
            "com.bytedance.ee.lark", "com.bytedance.ee.feishu", "com.ss.android.lark" -> "飞书"
            "com.ss.iphone.ugc.Aweme" -> "抖音"
            "com.ss.iphone.ugc.aweme.lite" -> "抖音极速版"
            "com.xingin.discover" -> "小红书"
            "tv.danmaku.bilianime" -> "哔哩哔哩"
            "com.sina.weibo" -> "微博"
            "com.alipay.iphoneclient" -> "支付宝"
            "com.taobao.taobao4iphone" -> "淘宝"
            "com.taobao.fleamarket" -> "闲鱼"
            "com.360buy.jdmobile" -> "京东"
            "com.xunmeng.pinduoduo" -> "拼多多"
            "com.meituan.imeituan" -> "美团"
            "me.ele.ios.eleme" -> "饿了么"
            "com.apple.MobileSMS" -> "信息"
            "com.apple.mobilephone" -> "电话"
            "com.apple.mobilemail" -> "Mail"
            "com.apple.mobilecal" -> "Calendar"
            "com.apple.reminders" -> "Reminders"
            "com.apple.Health" -> "Health"
            "com.apple.facetime" -> "FaceTime"
            "com.apple.MobileNotes" -> "Notes"
            "com.apple.news" -> "News"
            "com.apple.stocks" -> "Stocks"
            "com.apple.weather" -> "Weather"
            "com.apple.Fitness" -> "Fitness"
            "com.apple.Preferences" -> "Settings"
            "com.apple.Maps" -> "Maps"
            "com.apple.Music" -> "Music"
            "com.apple.TV" -> "TV"
            "com.apple.Podcasts" -> "Podcasts"
            "com.apple.wallet" -> "Wallet"
            "com.apple.Home" -> "Home"
            "com.apple.findmy" -> "Find My"
            "com.apple.Shortcuts" -> "Shortcuts"
            "com.facebook.Facebook" -> "Facebook"
            "com.facebook.Messenger" -> "Messenger"
            "com.atebits.Tweetie2" -> "X (Twitter)"
            "com.burbn.instagram" -> "Instagram"
            "net.whatsapp.WhatsApp" -> "WhatsApp"
            "com.toyopagroup.picaboo" -> "Snapchat"
            "com.google.Gmail" -> "Gmail"
            "com.google.Maps" -> "Google Maps"
            "com.google.chrome.ios" -> "Chrome"
            "com.google.GoogleMobile" -> "Google"
            "com.google.Drive" -> "Google Drive"
            "com.google.Photos" -> "Google Photos"
            "com.google.Meet" -> "Google Meet"
            "com.google.Docs" -> "Google Docs"
            "com.spotify.client" -> "Spotify"
            "com.netflix.Netflix" -> "Netflix"
            "tv.twitch" -> "Twitch"
            // Indian payment and banking apps
            "in.org.npci.bhim" -> "BHIM UPI"
            "in.org.npci.bhimupi" -> "BHIM UPI"
            "net.one97.paytm" -> "Paytm"
            "com.phonepe.app" -> "PhonePe"
            "com.google.tez" -> "Google Pay"
            "com.google.pay" -> "Google Pay"
            "com.reddit.Reddit" -> "Reddit"
            "com.discord.Discord" -> "Discord"
            "com.ubercab.UberClient" -> "Uber"
            "com.ubereats.UberEats" -> "Uber Eats"
            "com.microsoft.Office.Outlook" -> "Outlook"
            "com.microsoft.skype.teams" -> "Teams"
            "com.microsoft.Office.Word" -> "Word"
            "com.microsoft.Office.Excel" -> "Excel"
            "com.microsoft.Office.Powerpoint" -> "PowerPoint"
            "com.microsoft.onenote" -> "OneNote"
            "com.zhiliaoapp.musically" -> "TikTok"
            "com.linkedin.LinkedIn" -> "LinkedIn"
            "com.slack.Slack" -> "Slack"
            "com.coinbase.Coinbase" -> "Coinbase"
            "com.amazon.Amazon" -> "Amazon"
            "com.airbnb.app" -> "Airbnb"
            "com.pinterest.Pinterest" -> "Pinterest"
            "com.skype.skype" -> "Skype"
            "com.viber.Viber" -> "Viber"
            "ph.telegra.Telegraph" -> "Telegram"
            "com.paypal.PPClient" -> "PayPal"
            "com.venmo" -> "Venmo"
            "com.squareup.cash" -> "Cash App"
            "com.robinhood.release.Robinhood" -> "Robinhood"
            "com.github.stormhub" -> "GitHub"
            "com.dropbox.Dropbox" -> "Dropbox"
            "com.notion.Notion" -> "Notion"
            "com.figma.Figma" -> "Figma"
            "com.adobe.PSMobile" -> "Photoshop"
            "com.adobe.lrmobile" -> "Lightroom"
            "com.canva.Canva" -> "Canva"
            "com.shazam.Shazam" -> "Shazam"
            "com.soundcloud.TouchApp" -> "SoundCloud"
            "com.pandora.PandoraMusic" -> "Pandora"
            "com.tinder.Tinder" -> "Tinder"
            "com.bumble.Bumble" -> "Bumble"
            "com.hinge.Hinge" -> "Hinge"
            "com.duolingo.DuolingoMobile" -> "Duolingo"
            "com.strava.stravaride" -> "Strava"
            "com.nike.nikeplus" -> "Nike"
            "com.adidas.runtastic" -> "Adidas Running"
            "com.myfitnesspal.mfp" -> "MyFitnessPal"
            else -> {
                // Extract last component and format it nicely
                appIdentifier.substringAfterLast(".")
                    .replace("-", " ")
                    .replace("_", " ")
                    .split(" ")
                    .joinToString(" ") { word ->
                        word.replaceFirstChar { it.uppercase() }
                    }
            }
        }
    }
}