package com.ywr.farport.ui.shell

import com.ywr.farport.data.Favorite
import com.ywr.farport.data.HostProfile
import com.ywr.farport.core.mux.OpenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 收藏跳转（文件页与会话抽屉同一套）与「连不上 → 编辑主机 → 回来重连」。 */
class FavoriteNavTest {
    private val prod = HostProfile(id = "h-prod", name = "prod-web", host = "10.0.3.21", username = "deploy")

    @Test fun `目录收藏：抽屉与文件页都切到收藏所在位置，进这个目录，不预览`() {
        val f = Favorite(hostId = "h-prod", path = "/srv/deploy", kind = Favorite.Kind.Dir)
        val t = FileLocations.favoriteTarget(f)
        assertEquals("sftp:h-prod", t.key)
        assertEquals("/srv/deploy", t.dir)
        assertNull(t.file)
        // 抽屉开着的位置换成收藏的位置后，能找到同一台主机的后端（同一份共享连接）
        assertEquals("sftp:deploy@10.0.3.21:22", FileLocations.backendId(t.key, listOf(prod)))
    }

    @Test fun `文件收藏：进所在目录并预览它；本机与授权目录的 key 同文件页`() {
        val t = FileLocations.favoriteTarget(Favorite(hostId = "h-prod", path = "/etc/nginx/nginx.conf", kind = Favorite.Kind.File))
        assertEquals(listOf("sftp:h-prod", "/etc/nginx", "/etc/nginx/nginx.conf"), listOf(t.key, t.dir, t.file))
        assertEquals("/", FileLocations.favoriteTarget(Favorite(hostId = "h-prod", path = "/a.txt", kind = Favorite.Kind.File)).dir)
        assertEquals(FileLocations.LOCAL, FileLocations.favoriteTarget(Favorite(hostId = Favorite.LOCAL, path = "/x", kind = Favorite.Kind.Dir)).key)
        val tree = "tree:content://com.android.externalstorage.documents/tree/primary%3ADocs"
        assertEquals(tree, FileLocations.favoriteTarget(Favorite(hostId = tree, path = "/", kind = Favorite.Kind.Dir)).key)
        // 位置 → hostId 是反函数（星标判断「已收藏」用）
        for (key in listOf("sftp:h-prod", FileLocations.LOCAL, tree)) {
            assertEquals(key, FileLocations.ofFavorite(Favorite(hostId = FileLocations.favoriteHostId(key), path = "/", kind = Favorite.Kind.Dir)))
        }
    }

    @Test fun `连不上 → 编辑主机改了地址：旧标签按旧 backend id 找到并重开，key 不变、换成新地址`() {
        val oldId = FileLocations.backendId(FileLocations.sftp(prod), listOf(prod))!!
        val fixed = prod.copy(host = "10.0.3.22")
        assertEquals(oldId, LocationRecovery.reopenAfterSave(prod, fixed, listOf("local", oldId), fromFailure = true))
        assertEquals("不是从失败页来的，地址改了也要重开（旧连接已作废）", oldId, LocationRecovery.reopenAfterSave(prod, fixed, listOf(oldId), fromFailure = false))
        assertEquals("sftp:deploy@10.0.3.22:22", FileLocations.backendId(FileLocations.sftp(fixed), listOf(fixed)))
    }

    @Test fun `从失败页进去什么都没改直接保存：也重连一次；平常改打开方式不重连；没开标签什么也不做`() {
        val oldId = FileLocations.backendId(FileLocations.sftp(prod), listOf(prod))!!
        assertEquals(oldId, LocationRecovery.reopenAfterSave(prod, prod, listOf(oldId), fromFailure = true))
        assertNull(LocationRecovery.reopenAfterSave(prod, prod.copy(openMode = OpenMode.Tmux), listOf(oldId), fromFailure = false))
        assertNull(LocationRecovery.reopenAfterSave(prod, prod.copy(host = "x"), listOf("local"), fromFailure = true))
        assertNull("新建主机没有旧标签", LocationRecovery.reopenAfterSave(null, prod, listOf(oldId), fromFailure = true))
    }
}
