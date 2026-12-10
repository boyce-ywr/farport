package com.ywr.farport.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 文件收藏：持久化与迁移、去重、路径规范化、失效判定、排序稳定、重命名。 */
class FavoritesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fav(id: String, host: String = "h1", path: String = "/srv/$id", order: Int = 0, label: String? = null, kind: Favorite.Kind = Favorite.Kind.Dir) =
        Favorite(id = id, hostId = host, path = path, kind = kind, order = order, label = label)

    // ── 路径规范化：复用 FileListing.keyOf ──

    @Test fun `规范化合并重复斜杠、去掉结尾斜杠、不折叠大小写和点段`() {
        assertEquals("/srv/deploy", Favorites.normalizePath("//srv//deploy/"))
        assertEquals("/", Favorites.normalizePath("/"))
        assertEquals("/", Favorites.normalizePath("///"))
        assertEquals("/C:/Users", Favorites.normalizePath("/C:/Users/"))
        assertEquals("大小写原样", "/Data/Foo", Favorites.normalizePath("/Data/Foo"))
        assertEquals("点段是路径语义、不折叠", "/a/../b", Favorites.normalizePath("/a/../b"))
    }

    @Test fun `路径尾部取最后两段`() {
        assertEquals("/", Favorites.pathTail("/"))
        assertEquals("/srv", Favorites.pathTail("/srv/"))
        assertEquals("/srv/deploy", Favorites.pathTail("/srv/deploy"))
        assertEquals("…/projects/farport", Favorites.pathTail("/home/ywr/projects/farport"))
        assertEquals("deploy", Favorites.lastSegment("/srv//deploy/"))
        assertEquals("/", Favorites.lastSegment("/"))
        assertEquals("文件只显示所在目录", "…/etc/nginx", Favorites.locationTail(fav("f", path = "/srv/etc/nginx/nginx.conf", kind = Favorite.Kind.File)))
        assertEquals("/", Favorites.locationTail(fav("g", path = "/a.txt", kind = Favorite.Kind.File)))
        assertEquals("…/etc/nginx", Favorites.locationTail(fav("h", path = "/srv/etc/nginx")))
    }

    // ── 去重 ──

    @Test fun `同主机同路径只收一次，写法不同也算同一条`() {
        var list = Favorites.add(emptyList(), "h1", "/srv/deploy", Favorite.Kind.Dir)
        list = Favorites.add(list, "h1", "/srv//deploy/", Favorite.Kind.Dir)
        assertEquals(1, list.size)
        assertEquals("/srv/deploy", list[0].path)
        assertNotNull(Favorites.find(list, "h1", "/srv/deploy/"))
    }

    @Test fun `不同主机、不同大小写是不同的收藏`() {
        var list = Favorites.add(emptyList(), "h1", "/srv/deploy", Favorite.Kind.Dir)
        list = Favorites.add(list, "h2", "/srv/deploy", Favorite.Kind.Dir)
        list = Favorites.add(list, "h1", "/srv/Deploy", Favorite.Kind.Dir)
        list = Favorites.add(list, Favorite.LOCAL, "/srv/deploy", Favorite.Kind.Dir)
        assertEquals(4, list.size)
        assertEquals(listOf(0, 1, 2, 3), list.map { it.order })
    }

    @Test fun `读到重复的旧数据去重，留排在前面的那条`() {
        val text = """{"version":1,"items":[
            {"id":"b","hostId":"h1","path":"/x/","kind":"dir","order":1,"label":"second"},
            {"id":"a","hostId":"h1","path":"//x","kind":"dir","order":0,"label":"first"}]}"""
        val snap = Favorites.decode(text)
        assertEquals(listOf("a"), snap.items.map { it.id })
        assertEquals("/x", snap.items[0].path)
        assertTrue("规范化 / 去重过要写回", snap.needsRewrite)
    }

    // ── 持久化与迁移 ──

    @Test fun `写进去读回来一样`() {
        val items = listOf(
            fav("a", order = 0, label = "部署脚本"),
            fav("b", host = Favorite.LOCAL, path = "/storage/emulated/0/Download", order = 1),
            fav("c", host = "tree:content://x/tree/primary%3ADocs", path = "/notes.md", order = 2, kind = Favorite.Kind.File),
        )
        val snap = Favorites.decode(Favorites.encode(items, hintDismissed = true))
        assertEquals(items, snap.items)
        assertTrue(snap.hintDismissed)
        assertFalse(snap.needsRewrite)
        assertEquals(Favorites.VERSION, JSONObject(Favorites.encode(items, false)).getInt("version"))
    }

    @Test fun `没有版本号的裸数组按 v0 读并要求写回；缺字段取默认、缺路径的丢掉`() {
        val v0 = """[{"host":"h1","path":"/a/"},{"hostId":"h2","path":"/b","kind":"file","label":""},{"hostId":"h3"}]"""
        val snap = Favorites.decode(v0)
        assertEquals(listOf("h1", "h2"), snap.items.map { it.hostId })
        assertEquals("/a", snap.items[0].path)
        assertEquals(Favorite.Kind.Dir, snap.items[0].kind)
        assertEquals(Favorite.Kind.File, snap.items[1].kind)
        assertNull("空 label = 用路径名", snap.items[1].label)
        assertTrue(snap.items[0].id.isNotEmpty())
        assertTrue(snap.needsRewrite)
        assertFalse(snap.hintDismissed)
    }

    @Test fun `仓库落盘、重开还在；旧格式重开后升级成 v1`() {
        val file = tmp.root.resolve("favorites.json")
        file.writeText("""[{"hostId":"h1","path":"/srv/deploy/","order":3}]""")
        val repo = FavoriteRepository(file)
        assertEquals(listOf("/srv/deploy"), repo.items.map { it.path })
        assertEquals(Favorites.VERSION, JSONObject(file.readText()).getInt("version"))
        assertTrue(repo.add("h2", "/etc/nginx/nginx.conf", Favorite.Kind.File))
        assertFalse("重复收藏视为已收藏", repo.add("h2", "/etc/nginx//nginx.conf", Favorite.Kind.File))
        repo.rename(repo.items[1].id, "nginx")
        repo.dismissHint()
        val again = FavoriteRepository(file)
        assertEquals(repo.items.toList(), again.items.toList())
        assertEquals("nginx", again.items[1].displayName)
        assertTrue(again.hintDismissed)
    }

    @Test fun `坏文件不崩：当空列表，原文件留底`() {
        val file = tmp.root.resolve("favorites.json")
        file.writeText("{ not json")
        val repo = FavoriteRepository(file)
        assertTrue(repo.items.isEmpty())
        assertTrue(tmp.root.resolve("favorites.json.bad").isFile)
        assertTrue(repo.add("h1", "/x", Favorite.Kind.Dir))
        assertEquals(1, FavoriteRepository(file).items.size)
    }

    // ── 失效判定 ──

    @Test fun `主机被删、授权被撤销算失效；本机永远有效`() {
        val hosts = setOf("h1")
        val trees = setOf("tree:content://a")
        assertEquals(FavoriteValidity.Ok, Favorites.validity(fav("a", host = "h1"), hosts, trees))
        assertEquals(FavoriteValidity.HostGone, Favorites.validity(fav("b", host = "gone"), hosts, trees))
        assertEquals(FavoriteValidity.Ok, Favorites.validity(fav("c", host = Favorite.LOCAL), emptySet(), emptySet()))
        assertEquals(FavoriteValidity.Ok, Favorites.validity(fav("d", host = "tree:content://a"), hosts, trees))
        assertEquals(FavoriteValidity.TreeRevoked, Favorites.validity(fav("e", host = "tree:content://b"), hosts, trees))
    }

    // ── 排序 ──

    @Test fun `按 order 稳定排序，同 order 保持原有先后，重排成连续`() {
        val list = Favorites.tidy(listOf(fav("a", order = 5), fav("b", order = 2), fav("c", order = 5), fav("d", order = 2)))
        assertEquals(listOf("b", "d", "a", "c"), list.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), list.map { it.order })
    }

    @Test fun `移到最前：其余相对顺序不变；删除后重排`() {
        var list = Favorites.tidy(listOf(fav("a", order = 0), fav("b", order = 1), fav("c", order = 2), fav("d", order = 3)))
        list = Favorites.moveToFront(list, "c")
        assertEquals(listOf("c", "a", "b", "d"), list.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), list.map { it.order })
        assertEquals(list, Favorites.moveToFront(list, "c"))
        assertEquals(list, Favorites.moveToFront(list, "nope"))
        list = Favorites.remove(list, "a")
        assertEquals(listOf("c", "b", "d"), list.map { it.id })
        assertEquals(listOf(0, 1, 2), list.map { it.order })
        // 新收藏追加在最后
        list = Favorites.add(list, "h9", "/new", Favorite.Kind.Dir)
        assertEquals("/new", list.last().path)
        assertEquals(3, list.last().order)
    }

    // ── 重命名 ──

    @Test fun `重命名：去首尾空白、空白或等于默认名恢复默认、超长截断`() {
        var list = listOf(fav("a", path = "/srv/deploy"))
        list = Favorites.rename(list, "a", "  部署脚本  ")
        assertEquals("部署脚本", list[0].label)
        assertEquals("部署脚本", list[0].displayName)
        list = Favorites.rename(list, "a", "   ")
        assertNull(list[0].label)
        assertEquals("deploy", list[0].displayName)
        list = Favorites.rename(list, "a", "deploy")
        assertNull("与默认名相同不存", list[0].label)
        list = Favorites.rename(list, "a", "x".repeat(200))
        assertEquals(Favorites.MAX_LABEL, list[0].label?.length)
        assertEquals("/", fav("r", path = "/").displayName)
    }

    // ── 收藏条：chip 截断与数量上限 ──

    @Test fun `chip 名称按码点截断，超长末位换省略号，不切断表情`() {
        assertEquals("deploy", Favorites.clip("deploy", Favorites.CHIP_NAME_MAX))
        assertEquals("刚好十二个字刚好十二个字", Favorites.clip("刚好十二个字刚好十二个字", 12))
        assertEquals("这是一个特别特别长的收…", Favorites.clip("这是一个特别特别长的收藏名称", 12))
        assertEquals(12, Favorites.clip("x".repeat(40), 12).length)
        assertEquals("deploy-sc…", Favorites.clip("deploy-scripts", Favorites.CHIP_NAME_MAX))
        val emoji = "😀😀😀😀😀"
        val clipped = Favorites.clip(emoji, 3)
        assertEquals("😀😀…", clipped)
        assertEquals(3, clipped.codePointCount(0, clipped.length))
        assertEquals("主机徽标同一规则", "build-s…", Favorites.clip("build-server-01", Favorites.CHIP_HOST_MAX))
    }

    @Test fun `收藏条最多摆 3 个，按顺序取前 3`() {
        val list = (0 until 7).map { fav("f$it", order = 6 - it) }
        val strip = Favorites.stripItems(list)
        assertEquals(Favorites.STRIP_MAX, strip.size)
        assertEquals(listOf("f6", "f5", "f4"), strip.map { it.id })
        assertEquals(2, Favorites.stripItems(list.take(2)).size)
        assertTrue(Favorites.stripItems(emptyList()).isEmpty())
    }

    // ── 拖动排序 ──

    @Test fun `拖动排序：往后拖、往前拖、越界贴边，其余相对顺序不变`() {
        val list = Favorites.tidy(listOf(fav("a", order = 0), fav("b", order = 1), fav("c", order = 2), fav("d", order = 3)))
        assertEquals(listOf("b", "c", "a", "d"), Favorites.move(list, "a", 2).map { it.id })
        assertEquals(listOf("d", "a", "b", "c"), Favorites.move(list, "d", 0).map { it.id })
        assertEquals(listOf("b", "c", "d", "a"), Favorites.move(list, "a", 99).map { it.id })
        assertEquals(listOf("c", "a", "b", "d"), Favorites.move(list, "c", -5).map { it.id })
        assertEquals(list, Favorites.move(list, "b", 1))
        assertEquals(list, Favorites.move(list, "nope", 0))
        assertEquals(listOf(0, 1, 2, 3), Favorites.move(list, "a", 2).map { it.order })
    }

    @Test fun `拖动排序松手即落盘，重开顺序还在`() {
        val file = tmp.root.resolve("favorites.json")
        val repo = FavoriteRepository(file)
        listOf("/a", "/b", "/c").forEach { repo.add("h1", it, Favorite.Kind.Dir) }
        repo.move(repo.items[0].id, 2)
        assertEquals(listOf("/b", "/c", "/a"), FavoriteRepository(file).items.map { it.path })
        repo.moveToFront(repo.items[2].id)
        assertEquals(listOf("/a", "/b", "/c"), FavoriteRepository(file).items.map { it.path })
    }

    // ── 导入合并 ──

    @Test fun `导入合并：已有的（同位置同路径）不动，新的追加在后，id 撞了换新的`() {
        val local = Favorites.tidy(listOf(fav("a", path = "/x", label = "本机名字", order = 0), fav("b", path = "/y", order = 1)))
        val incoming = listOf(fav("z", path = "/x/", label = "备份里的名字"), fav("b", path = "/new"), fav("c", host = "h2", path = "/x"))
        val merged = Favorites.merge(local, incoming)
        assertEquals(listOf("/x", "/y", "/new", "/x"), merged.map { it.path })
        assertEquals("本机名字", merged[0].label)
        assertEquals(4, merged.map { it.id }.toSet().size)
        assertEquals(listOf(0, 1, 2, 3), merged.map { it.order })
        assertEquals(merged, Favorites.merge(merged, incoming))
    }
}
