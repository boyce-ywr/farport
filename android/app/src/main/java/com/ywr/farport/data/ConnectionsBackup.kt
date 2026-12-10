package com.ywr.farport.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 设置 →「导出 / 导入连接配置」的文件格式。
 *
 * - v2（现在写的）：`{"format":"farport-connections","version":2,"hosts":[…],"favorites":{…}}`。`hosts` 与 `hosts.json` 同格式，
 *   `favorites` 与 `favorites.json` 同格式。**不含任何密码 / 私钥**（D9：秘密只在本机 Keystore 加密的凭据库里）。
 * - v1（旧版导出的文件）：就是 `hosts.json` 本身，一个主机数组；读的时候收藏按空处理。
 *
 * 只认识的字段才读，多出来的（将来的版本）忽略；`version` 比自己新也照读能读懂的部分。
 */
object ConnectionsBackup {
    const val FORMAT = "farport-connections"
    const val VERSION = 2

    class Content(val hosts: List<HostProfile>, val favorites: List<Favorite>, val version: Int)

    fun encode(hosts: List<HostProfile>, favorites: List<Favorite>): String = JSONObject()
        .put("format", FORMAT)
        .put("version", VERSION)
        .put("hosts", JSONArray(HostRepository.encodeHosts(hosts)))
        .put("favorites", JSONObject(Favorites.encode(favorites, hintDismissed = false)))
        .toString(1)

    /** 解析备份文件。既不是 v1 数组也不是 v2 对象时抛异常（消息给调用方兜成「文件格式不对」）。 */
    fun decode(text: String): Content {
        val t = text.trim()
        if (t.startsWith("[")) return Content(HostRepository.decodeHosts(t), emptyList(), version = 1)
        val o = JSONObject(t)
        val hosts = o.optJSONArray("hosts") ?: throw IllegalArgumentException("no hosts")
        return Content(
            hosts = HostRepository.decodeHosts(hosts.toString()),
            favorites = Favorites.decodeSection(o.opt("favorites")),
            version = o.optInt("version", 1),
        )
    }
}
