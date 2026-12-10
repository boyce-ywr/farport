package com.ywr.farport.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 导出 / 导入连接配置：v2（连接 + 收藏）往返、旧版 v1（只有连接的数组）兼容、合进本机。 */
class ConnectionsBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val prod = HostProfile(id = "h-prod", name = "prod-web", host = "10.0.3.21", port = 22, username = "deploy", auth = AuthMethod.PublicKey, keyId = "k1")
    private val nas = HostProfile(id = "h-nas", name = "nas", host = "192.168.1.20", username = "ywr", jumpHostId = "h-prod")
    private val favs = Favorites.tidy(
        listOf(
            Favorite(id = "f1", hostId = "h-prod", path = "/srv/deploy", kind = Favorite.Kind.Dir, label = "部署脚本", order = 0, added = 1L),
            Favorite(id = "f2", hostId = "h-prod", path = "/etc/nginx/nginx.conf", kind = Favorite.Kind.File, order = 1, added = 2L),
            Favorite(id = "f3", hostId = Favorite.LOCAL, path = "/storage/emulated/0/Download", kind = Favorite.Kind.Dir, order = 2, added = 3L),
        ),
    )

    @Test fun `v2 往返：连接与收藏都一样，带格式与版本号`() {
        val text = ConnectionsBackup.encode(listOf(prod, nas), favs)
        val o = JSONObject(text)
        assertEquals(ConnectionsBackup.FORMAT, o.getString("format"))
        assertEquals(ConnectionsBackup.VERSION, o.getInt("version"))
        val back = ConnectionsBackup.decode(text)
        assertEquals(listOf(prod, nas), back.hosts)
        assertEquals(favs, back.favorites)
        assertEquals(2, back.version)
        val fields = (0 until o.getJSONArray("hosts").length()).flatMap { o.getJSONArray("hosts").getJSONObject(it).keys().asSequence().toList() }.toSet()
        assertTrue("不含任何秘密字段：$fields", fields.none { it.contains("pass", true) || it.contains("secret", true) || it.contains("private", true) })
        assertTrue(!text.contains("PRIVATE KEY"))
    }

    @Test fun `旧版导出（就是 hosts json 数组）照读，收藏按空`() {
        val old = HostRepository.encodeHosts(listOf(prod, nas))
        val back = ConnectionsBackup.decode(old)
        assertEquals(listOf(prod, nas), back.hosts)
        assertTrue(back.favorites.isEmpty())
        assertEquals(1, back.version)
    }

    @Test fun `对象格式但没有 favorites 段、或段是条目数组，都能读`() {
        val hosts = HostRepository.encodeHosts(listOf(prod))
        assertTrue(ConnectionsBackup.decode("""{"version":2,"hosts":$hosts}""").favorites.isEmpty())
        val bare = """{"version":3,"hosts":$hosts,"favorites":[{"hostId":"h-prod","path":"/a/"}],"future":true}"""
        val back = ConnectionsBackup.decode(bare)
        assertEquals(listOf("/a"), back.favorites.map { it.path })
        assertEquals(3, back.version)
    }

    @Test(expected = Exception::class) fun `既不是数组也不是带 hosts 的对象：报错`() {
        ConnectionsBackup.decode("""{"hello":1}""")
    }

    @Test fun `导入合进本机：主机按 id 覆盖或追加，收藏去重追加，再导一次不重复`() {
        val text = ConnectionsBackup.encode(listOf(prod, nas), favs)
        val repo = FavoriteRepository(tmp.root.resolve("favorites.json"))
        repo.add("h-prod", "/srv/deploy/", Favorite.Kind.Dir)
        val c = ConnectionsBackup.decode(text)
        assertEquals(2, repo.merge(c.favorites))
        assertEquals(listOf("/srv/deploy", "/etc/nginx/nginx.conf", "/storage/emulated/0/Download"), repo.items.map { it.path })
        assertEquals(0, repo.merge(c.favorites))
        assertEquals(3, FavoriteRepository(tmp.root.resolve("favorites.json")).items.size)
    }
}
