package io.nekohasekai.sagernet.ui.quickimport

import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupRepo
import io.nekohasekai.sagernet.database.RouteManager
import io.nekohasekai.sagernet.group.SubscriptionClient
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.route.RouteShare
import io.nekohasekai.sagernet.ui.MainActivity

/**
 * 一键导入 QuickProxy 预设：两个免费订阅 + Bypass China 国内直连路由。
 *
 * 改造点：这是新增文件。它在后台线程完成：
 *   1) 用 SubscriptionClient.subscribeUrl 建立两个订阅分组（自动更新开启）
 *   2) 用 RouteShare.fromShareInput 解析内置的 Bypass China 路由 JSON，
 *      RouteManager.save 落库后设为当前路由
 * 全部使用 Throne 自身的公开 API，不触碰内核。
 */
object QuickImport {

    /** 与电脑 QuickProxy 相同的两个实测有效的免费订阅源。 */
    data class PresetSub(val name: String, val url: String)

    val PRESET_SUBS = listOf(
        PresetSub(
            "QuickProxy · ermaozi",
            "https://raw.githubusercontent.com/ermaozi/get_subscribe/master/subscribe/v2ray.txt",
        ),
        PresetSub(
            "QuickProxy · NoMoreWalls",
            "https://raw.githubusercontent.com/peasoft/NoMoreWalls/master/list_raw.txt",
        ),
    )

    /**
     * 内置的 Bypass China 路由：内容取自 Throne 官方 routeprofiles 仓库的 Bypass_China.json（legacy rule array 格式）。
     * 语义：DNS 劫持 + 私有地址直连 + 反审查域名走代理 + 中国域名/IP 直连，其余走代理。
     * 规则集名 geoip-cn / geosite-cn / geosite-geolocation-cn / geosite-category-anticensorship
     * 均为官方清单（srslist.h）中的准确名称。RouteShare.fromShareInput 支持这种纯规则数组（源码 fromLegacyArray）。
     */
    const val BYPASS_CHINA_ROUTE_JSON = """
    [
      {"action": "hijack-dns", "protocol": "dns"},
      {"action": "route", "ip_is_private": true, "outbound": "direct"},
      {"action": "route", "outbound": "proxy", "rule_set": ["geosite-category-anticensorship"]},
      {"action": "route", "outbound": "direct", "rule_set": ["geoip-cn", "geosite-cn", "geosite-geolocation-cn"]}
    ]
    """.trimIndent()

    /**
     * 成功返回汇总文案，失败抛异常由调用方展示。
     * 这是 suspend 函数：内部的 subscribeUrl 本身是 suspend，必须在协程里调用。
     * start() 已用 runOnDefaultDispatcher 提供协程上下文。
     */
    suspend fun run(): String {
        val results = ArrayList<String>()

        // 1) 导入订阅分组（自动更新）
        for (sub in PRESET_SUBS) {
            try {
                val gid = SubscriptionClient.subscribeUrl(sub.url, sub.name, true)
                if (gid > 0) {
                    GroupRepo.setCurrent(gid)
                    results += "✓ ${sub.name}"
                } else {
                    results += "✗ ${sub.name}（未创建）"
                }
            } catch (e: Exception) {
                Logs.w(e)
                results += "✗ ${sub.name}: ${e.readableMessage}"
            }
        }

        // 2) 导入并启用 Bypass China 路由
        val imported = RouteShare.fromShareInput(
            BYPASS_CHINA_ROUTE_JSON,
            RouteManager.profileIdResolver(),
        )
        val routeResult = if (imported.profile != null) {
            val name = imported.profile!!.name.ifBlank { "QuickProxy · 绕过大陆" }
            imported.profile!!.name = name
            val rid = RouteManager.save(imported.profile!!)
            DataStore.currentRouteId = rid
            if (DataStore.serviceState.started) SagerNet.reloadService()
            "✓ 路由：$name"
        } else {
            "✗ 路由导入失败：${imported.fatal}"
        }
        results += routeResult
        return results.joinToString("\n")
    }

    /**
     * 供菜单点击调用：在后台跑，主线程弹结果。
     * @param activity 传 MainActivity，便于复用 snackbar 与 showGroup。
     */
    fun start(activity: FragmentActivity) {
        runOnDefaultDispatcher {
            try {
                val summary = run()
                onMainDispatcher {
                    Toast.makeText(activity, summary, Toast.LENGTH_LONG).show()
                    (activity as? MainActivity)?.showGroup(GroupRepo.current().id)
                }
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.quick_import_failed, e.readableMessage),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }
}
