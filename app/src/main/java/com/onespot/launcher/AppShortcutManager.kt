package com.onespot.launcher

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.util.AttributeSet
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

data class AppShortcutItem(
    val id: String,
    val label: String,
    val packageName: String,
    val intent: Intent? = null,
    val systemShortcut: ShortcutInfo? = null,
    val fallbackUri: String? = null
)

object AppShortcutManager {

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    suspend fun loadShortcutsForApp(context: Context, packageName: String): List<AppShortcutItem> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<AppShortcutItem>()
            val seenLabels = HashSet<String>()

            fun addUnique(item: AppShortcutItem) {
                val key = item.label.trim().lowercase()
                if (key.isNotEmpty() && seenLabels.add(key)) {
                    out.add(item)
                }
            }

            // 1. Live LauncherApps shortcuts if host permission is available
            try {
                val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
                if (la.hasShortcutHostPermission()) {
                    val q = LauncherApps.ShortcutQuery()
                        .setPackage(packageName)
                        .setQueryFlags(
                            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                        )
                    la.getShortcuts(q, Process.myUserHandle())?.forEach { info ->
                        val label = (info.shortLabel ?: info.longLabel)?.toString()?.trim().orEmpty()
                        if (label.isNotEmpty()) {
                            addUnique(
                                AppShortcutItem(
                                    id = "sys_${info.id}",
                                    label = label,
                                    packageName = packageName,
                                    systemShortcut = info
                                )
                            )
                        }
                    }
                }
            } catch (_: Throwable) {
            }

            // 2. Curated verified deep-link shortcuts for key apps
            curatedShortcutsFor(packageName).forEach { addUnique(it) }

            // 3. Static shortcuts parsed directly from the installed APK's @xml/shortcuts
            parseStaticApkShortcuts(context, packageName).forEach { addUnique(it) }

            out.take(8)
        }

    suspend fun launchShortcut(context: Context, item: AppShortcutItem): Boolean {
        if (item.systemShortcut != null) {
            try {
                val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
                la.startShortcut(item.systemShortcut, null, null)
                return true
            } catch (_: Throwable) {
            }
        }

        val intent = item.intent ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            context.startActivity(intent)
            true
        } catch (_: SecurityException) {
            launchViaShizuku(intent)
        } catch (_: ActivityNotFoundException) {
            val alt = item.fallbackUri?.let {
                Intent(Intent.ACTION_VIEW, Uri.parse(it)).apply {
                    setPackage(item.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            if (alt != null) {
                try {
                    context.startActivity(alt)
                    return true
                } catch (_: Throwable) {
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun launchViaShizuku(intent: Intent): Boolean {
        if (!ShizukuBridge.isShizukuReady()) return false
        val args = mutableListOf("am", "start")
        intent.action?.let { args.addAll(listOf("-a", it)) }
        intent.dataString?.let { args.addAll(listOf("-d", it)) }
        intent.component?.let { args.addAll(listOf("-n", "${it.packageName}/${it.className}")) }
        if (intent.component == null && intent.`package` != null) {
            args.addAll(listOf("-p", intent.`package`!!))
        }
        val out = ShizukuBridge.exec(*args.toTypedArray())
        return !out.startsWith("ERR") && out != "Shizuku not connected"
    }

    private fun parseStaticApkShortcuts(context: Context, packageName: String): List<AppShortcutItem> {
        val pm = context.packageManager
        val results = mutableListOf<AppShortcutItem>()
        try {
            val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
            val activities = pm.queryIntentActivities(launchIntent, PackageManager.GET_META_DATA)
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val res = pm.getResourcesForApplication(appInfo)

            for (ri in activities) {
                val resId = ri.activityInfo?.metaData?.getInt("android.app.shortcuts", 0) ?: 0
                if (resId == 0) continue

                val parser = pm.getXml(packageName, resId, appInfo) ?: continue
                var currentLabel: String? = null
                var currentId = ""
                var enabled = true
                var currentIntent: Intent? = null

                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    val tag = parser.name
                    if (event == XmlPullParser.START_TAG) {
                        val attrs = Xml.asAttributeSet(parser)
                        when (tag) {
                            "shortcut" -> {
                                currentId = attrs.getAttributeValue(ANDROID_NS, "shortcutId").orEmpty()
                                enabled = attrs.getAttributeBooleanValue(ANDROID_NS, "enabled", true)
                                currentLabel = resolveLabel(attrs, res)
                                currentIntent = null
                            }
                            "intent" -> {
                                if (enabled) {
                                    val action = attrs.getAttributeValue(ANDROID_NS, "action")
                                    val data = attrs.getAttributeValue(ANDROID_NS, "data")
                                    val targetPkg = attrs.getAttributeValue(ANDROID_NS, "targetPackage") ?: packageName
                                    val targetCls = attrs.getAttributeValue(ANDROID_NS, "targetClass")
                                    currentIntent = Intent(action ?: Intent.ACTION_VIEW).apply {
                                        if (!data.isNullOrBlank()) setData(Uri.parse(data))
                                        if (!targetCls.isNullOrBlank()) {
                                            component = ComponentName(targetPkg, targetCls)
                                        } else {
                                            setPackage(targetPkg)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (event == XmlPullParser.END_TAG && tag == "shortcut") {
                        val lbl = currentLabel
                        val it = currentIntent
                        if (enabled && !lbl.isNullOrBlank() && it != null) {
                            results.add(
                                AppShortcutItem(
                                    id = "xml_${packageName}_$currentId",
                                    label = lbl,
                                    packageName = packageName,
                                    intent = it
                                )
                            )
                        }
                    }
                    event = parser.next()
                }
                parser.close()
            }
        } catch (_: Throwable) {
        }
        return results
    }

    private fun resolveLabel(attrs: AttributeSet, res: android.content.res.Resources): String? {
        val shortRes = attrs.getAttributeResourceValue(ANDROID_NS, "shortcutShortLabel", 0)
        if (shortRes != 0) {
            runCatching { return res.getString(shortRes) }
        }
        val shortStr = attrs.getAttributeValue(ANDROID_NS, "shortcutShortLabel")
        if (!shortStr.isNullOrBlank() && !shortStr.startsWith("@")) return shortStr

        val longRes = attrs.getAttributeResourceValue(ANDROID_NS, "shortcutLongLabel", 0)
        if (longRes != 0) {
            runCatching { return res.getString(longRes) }
        }
        val longStr = attrs.getAttributeValue(ANDROID_NS, "shortcutLongLabel")
        if (!longStr.isNullOrBlank() && !longStr.startsWith("@")) return longStr
        return null
    }

    private fun view(pkg: String, id: String, label: String, url: String, fallback: String? = null) =
        AppShortcutItem(
            id = id,
            label = label,
            packageName = pkg,
            intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg),
            fallbackUri = fallback
        )

    private fun curatedShortcutsFor(pkg: String): List<AppShortcutItem> = when (pkg) {
        "com.google.android.youtube" -> listOf(
            view(pkg, "yt_search", "Search Videos", "https://www.youtube.com/results"),
            view(pkg, "yt_subs", "Subscriptions", "https://www.youtube.com/feed/subscriptions"),
            view(pkg, "yt_shorts", "Shorts", "https://www.youtube.com/shorts"),
            view(pkg, "yt_explore", "Explore", "https://www.youtube.com/feed/trending"),
            view(pkg, "yt_library", "Library & Channel", "https://www.youtube.com/feed/library")
        )
        "com.instagram.android" -> listOf(
            view(pkg, "ig_reels", "Reels", "https://www.instagram.com/reels/"),
            view(pkg, "ig_dm", "Direct Messages", "https://www.instagram.com/direct/inbox/"),
            view(pkg, "ig_explore", "Explore", "https://www.instagram.com/explore/"),
            view(pkg, "ig_activity", "Notifications", "https://www.instagram.com/accounts/activity/")
        )
        "com.whatsapp", "com.whatsapp.w4b" -> listOf(
            view(pkg, "wa_chat", "New Chat", "whatsapp://send", "https://api.whatsapp.com/send"),
            view(pkg, "wa_status", "Updates / Status", "whatsapp://status")
        )
        "com.netflix.mediaclient" -> listOf(
            view(pkg, "nf_search", "Search Netflix", "https://www.netflix.com/search"),
            view(pkg, "nf_dl", "Downloads", "https://www.netflix.com/downloads"),
            view(pkg, "nf_list", "My List", "https://www.netflix.com/browse/my-list")
        )
        "com.grofers.customerapp" -> listOf(
            view(pkg, "bl_search", "Search Groceries", "https://blinkit.com/s/"),
            view(pkg, "bl_cart", "View Cart", "https://blinkit.com/cart"),
            view(pkg, "bl_orders", "My Orders", "https://blinkit.com/account/orders")
        )
        "com.zeptoconsumerapp" -> listOf(
            view(pkg, "zp_search", "Search Zepto", "https://www.zeptonow.com/search"),
            view(pkg, "zp_cat", "Categories", "https://www.zeptonow.com/categories"),
            view(pkg, "zp_orders", "Orders", "https://www.zeptonow.com/account/orders")
        )
        "com.application.zomato" -> listOf(
            view(pkg, "zm_search", "Search Food", "https://www.zomato.com/search"),
            view(pkg, "zm_dine", "Dining Out", "https://www.zomato.com/dine-out"),
            view(pkg, "zm_orders", "My Orders", "https://www.zomato.com/orders")
        )
        "in.swiggy.android" -> listOf(
            view(pkg, "sw_food", "Search Food", "https://www.swiggy.com/search"),
            view(pkg, "sw_insta", "Instamart", "https://www.swiggy.com/instamart"),
            view(pkg, "sw_orders", "My Orders", "https://www.swiggy.com/my-account")
        )
        "com.myntra.android" -> listOf(
            view(pkg, "my_search", "Search Fashion", "https://www.myntra.com/search"),
            view(pkg, "my_wish", "Wishlist", "https://www.myntra.com/wishlist"),
            view(pkg, "my_bag", "Shopping Bag", "https://www.myntra.com/checkout/cart")
        )
        "com.flipkart.android" -> listOf(
            view(pkg, "fk_search", "Search Flipkart", "https://www.flipkart.com/search"),
            view(pkg, "fk_orders", "My Orders", "https://www.flipkart.com/account/orders"),
            view(pkg, "fk_cart", "Cart", "https://www.flipkart.com/viewcart")
        )
        "in.amazon.android.shopping", "com.amazon.mShop.android.shopping" -> listOf(
            view(pkg, "az_search", "Search Amazon", "https://www.amazon.in/s"),
            view(pkg, "az_orders", "Your Orders", "https://www.amazon.in/gp/your-account/order-history"),
            view(pkg, "az_cart", "Cart", "https://www.amazon.in/gp/cart/view.html")
        )
        "com.google.android.apps.maps" -> listOf(
            view(pkg, "gm_food", "Restaurants Nearby", "geo:0,0?q=restaurants"),
            view(pkg, "gm_fuel", "Fuel Stations", "geo:0,0?q=petrol+pump"),
            view(pkg, "gm_groc", "Groceries Nearby", "geo:0,0?q=grocery")
        )
        "com.google.android.gm" -> listOf(
            AppShortcutItem(
                id = "gm_compose",
                label = "Compose Email",
                packageName = pkg,
                intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).setPackage(pkg)
            )
        )
        "com.google.android.googlequicksearchbox" -> listOf(
            AppShortcutItem(
                id = "gg_voice",
                label = "Voice Search",
                packageName = pkg,
                intent = Intent("android.speech.action.WEB_SEARCH").setPackage(pkg)
            ),
            AppShortcutItem(
                id = "gg_search",
                label = "Google Search",
                packageName = pkg,
                intent = Intent(Intent.ACTION_WEB_SEARCH).setPackage(pkg)
            )
        )
        "com.android.chrome" -> listOf(
            view(pkg, "ch_new", "New Search Tab", "https://www.google.com")
        )
        "com.android.vending" -> listOf(
            view(pkg, "ps_apps", "Manage Apps", "https://play.google.com/store/apps")
        )
        "com.sec.android.app.camera", "com.android.camera", "com.android.camera2" -> listOf(
            AppShortcutItem(
                id = "cam_photo",
                label = "Take Photo",
                packageName = pkg,
                intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).setPackage(pkg)
            ),
            AppShortcutItem(
                id = "cam_video",
                label = "Record Video",
                packageName = pkg,
                intent = Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA).setPackage(pkg)
            )
        )
        else -> emptyList()
    }
}
