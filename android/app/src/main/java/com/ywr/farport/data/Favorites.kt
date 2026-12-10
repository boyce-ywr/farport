package com.ywr.farport.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.files.FileListing
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 一条文件收藏：某个位置（[hostId]）上的一个目录或文件。规格见 `docs/design/favorites/favorites-spec.md`。
 *
 * [hostId]：已保存主机的 id；本机存储是 [LOCAL]；授权目录是 `tree:<uri>`（与文件页位置的 key 同源）。
 * [path] 已按 [FileListing.keyOf] 规范化（合并重复 `/`、去掉结尾 `/`，不折叠大小写）。
 * [label] 是自定义名称，null = 用路径最后一段。[order] 越小越靠前，存储里总是 0..n-1 连续。
 */
data class Favorite(
    val id: String = UUID.randomUUID().toString(),
    val hostId: String,
    val path: String,
    val kind: Kind,
    val label: String? = null,
    val order: Int = 0,
    val added: Long = 0L,
) {
    enum class Kind(val id: String) { Dir("dir"), File("file") }

    /** 界面上的名字：自定义名称，否则路径最后一段（根目录是 `/`）。 */
    val displayName: String get() = label ?: Favorites.lastSegment(path)

    /** 去重键：同一位置上的同一路径只能有一条。 */
    val key: String get() = Favorites.keyOf(hostId, path)

    companion object {
        const val LOCAL = "local"
    }
}

/** 收藏的状态：能打开 / 主机已删除 / 授权目录已失效。目录或文件不在了要点了才知道（见 FilesPage）。 */
enum class FavoriteValidity { Ok, HostGone, TreeRevoked }

/**
 * 收藏列表的纯函数部分（读写格式、规范化、去重、排序、重命名、失效判定），都能离线单测。
 * 所有返回的列表都已按 [Favorite.order] 稳定排序、order 重排成 0..n-1。
 */
object Favorites {
    const val VERSION = 1

    /** 自定义名称的最大长度。 */
    const val MAX_LABEL = 64

    /** 收藏条上最多直接摆几个（其余进「全部收藏」面板）。 */
    const val STRIP_MAX = 3

    /** 收藏条 chip 上名称最多几个字（按码点算，超出截断加 `…`）。 */
    const val CHIP_NAME_MAX = 10

    /** chip 上主机徽标最多几个字。 */
    const val CHIP_HOST_MAX = 8

    /** 截到 [max] 个码点，超出的话最后一位换成 `…`（总长仍是 [max]）。不切断代理对。 */
    fun clip(text: String, max: Int): String {
        val n = text.codePointCount(0, text.length)
        if (n <= max || max < 1) return text
        val end = text.offsetByCodePoints(0, max - 1)
        return text.substring(0, end).trimEnd() + "…"
    }

    /** 收藏条直接摆出来的那几个（按顺序取前 [max] 个）。 */
    fun stripItems(items: List<Favorite>, max: Int = STRIP_MAX): List<Favorite> = tidy(items).take(max)

    fun normalizePath(path: String): String = FileListing.keyOf(path.trim().ifEmpty { "/" })

    fun keyOf(hostId: String, path: String): String = hostId + "\u0000" + normalizePath(path)

    fun lastSegment(path: String): String {
        val p = normalizePath(path)
        if (p == "/") return "/"
        return p.substring(p.lastIndexOf('/') + 1).ifEmpty { p }
    }

    /**
     * 路径尾部（收藏卡第二行用）：最后两段，更长时前面加 `…/`。`/srv/deploy` → `/srv/deploy`，
     * `/home/ywr/projects/farport` → `…/projects/farport`。
     */
    fun pathTail(path: String): String {
        val p = normalizePath(path)
        val parts = p.split('/').filter { it.isNotEmpty() }
        return if (parts.size <= 2) p else "…/" + parts.takeLast(2).joinToString("/")
    }

    /** 收藏卡第二行的路径部分：目录是它自己的尾部；文件是**所在目录**的尾部（文件名已经是第一行了）。 */
    fun locationTail(f: Favorite): String {
        if (f.kind == Favorite.Kind.Dir) return pathTail(f.path)
        val p = normalizePath(f.path)
        val i = p.lastIndexOf('/')
        return pathTail(if (i <= 0) "/" else p.substring(0, i))
    }

    /** 按 order 稳定排序，order 重排成 0..n-1；同时规范化路径、去掉重复（留排在前面的那条）。 */
    fun tidy(items: List<Favorite>): List<Favorite> {
        val seen = HashSet<String>()
        return items.withIndex()
            .sortedWith(compareBy<IndexedValue<Favorite>> { it.value.order }.thenBy { it.index })
            .map { it.value.copy(path = normalizePath(it.value.path), label = cleanLabel(it.value.label)) }
            .filter { seen.add(it.key) }
            .mapIndexed { i, f -> if (f.order == i) f else f.copy(order = i) }
    }

    fun find(items: List<Favorite>, hostId: String, path: String): Favorite? {
        val k = keyOf(hostId, path)
        return items.firstOrNull { it.key == k }
    }

    /** 加一条（追加在最后）。已经收藏过（同一位置、同一规范化路径）就原样返回、不新增。 */
    fun add(items: List<Favorite>, hostId: String, path: String, kind: Favorite.Kind, now: Long = System.currentTimeMillis()): List<Favorite> {
        val list = tidy(items)
        if (find(list, hostId, path) != null) return list
        return list + Favorite(hostId = hostId, path = normalizePath(path), kind = kind, order = list.size, added = now)
    }

    fun remove(items: List<Favorite>, id: String): List<Favorite> = tidy(items.filter { it.id != id })

    /** 改名：空白（或与默认名相同）= 恢复用路径最后一段；超长截到 [MAX_LABEL]。 */
    fun rename(items: List<Favorite>, id: String, label: String?): List<Favorite> = tidy(
        items.map { f ->
            if (f.id != id) f else {
                val l = cleanLabel(label)
                f.copy(label = if (l == lastSegment(f.path)) null else l)
            }
        },
    )

    /** 移到最前：其余的相对顺序不变。 */
    fun moveToFront(items: List<Favorite>, id: String): List<Favorite> {
        val list = tidy(items)
        val target = list.firstOrNull { it.id == id } ?: return list
        return tidy(listOf(target.copy(order = -1)) + list.filter { it.id != id })
    }

    /** 拖动排序：把 [id] 挪到第 [toIndex] 位（越界就贴边），其余相对顺序不变。 */
    fun move(items: List<Favorite>, id: String, toIndex: Int): List<Favorite> {
        val list = tidy(items).toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return list
        val f = list.removeAt(from)
        list.add(toIndex.coerceIn(0, list.size), f)
        return tidy(list.mapIndexed { i, x -> x.copy(order = i) })
    }

    /** 导入：[incoming] 里本地还没有的（同位置同路径算有）追加在后面，已有的不动（名字、顺序以本机为准）。 */
    fun merge(existing: List<Favorite>, incoming: List<Favorite>): List<Favorite> {
        val base = tidy(existing)
        val keys = base.mapTo(HashSet()) { it.key }
        val ids = base.mapTo(HashSet()) { it.id }
        val extra = tidy(incoming).filter { keys.add(it.key) }.map { if (ids.add(it.id)) it else it.copy(id = UUID.randomUUID().toString()) }
        return tidy(base + extra.mapIndexed { i, f -> f.copy(order = base.size + i) })
    }

    /**
     * 失效判定：[hostIds] 是当前主机库里所有可开 SFTP 的主机 id；[treeKeys] 是还有授权的目录（`tree:<uri>`）。
     */
    fun validity(f: Favorite, hostIds: Set<String>, treeKeys: Set<String>): FavoriteValidity = when {
        f.hostId == Favorite.LOCAL -> FavoriteValidity.Ok
        f.hostId.startsWith("tree:") -> if (f.hostId in treeKeys) FavoriteValidity.Ok else FavoriteValidity.TreeRevoked
        f.hostId in hostIds -> FavoriteValidity.Ok
        else -> FavoriteValidity.HostGone
    }

    private fun cleanLabel(label: String?): String? = label?.trim()?.take(MAX_LABEL)?.takeIf { it.isNotEmpty() }

    /** 读出来的数据与存档文件。 */
    class Snapshot(val items: List<Favorite>, val hintDismissed: Boolean, val needsRewrite: Boolean)

    /**
     * 解析 `favorites.json`。v1 是 `{"version":1,"items":[…],"hintDismissed":…}`；没有版本号的裸数组按 v0 读。
     * 字段缺失取默认值；`path` / `hostId` 缺失的条目丢掉。读出来要规范化 / 去重 / 重排，或者是旧格式时 [Snapshot.needsRewrite]。
     * 整体不是 JSON 抛异常（调用方当坏文件处理）。
     */
    /** 备份文件里的 `favorites` 段（与 favorites.json 同一格式，或直接是条目数组）。 */
    fun decodeSection(section: Any?): List<Favorite> = when (section) {
        is JSONObject -> decode(section.toString()).items
        is JSONArray -> decode(section.toString()).items
        else -> emptyList()
    }

    fun decode(text: String): Snapshot {
        val trimmed = text.trim()
        val (arr, version, hint) = if (trimmed.startsWith("[")) {
            Triple(JSONArray(trimmed), 0, false)
        } else {
            val o = JSONObject(trimmed)
            Triple(o.optJSONArray("items") ?: JSONArray(), o.optInt("version", 0), o.optBoolean("hintDismissed"))
        }
        val raw = ArrayList<Favorite>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hostId = o.optString("hostId").ifEmpty { o.optString("host") }
            val path = o.optString("path")
            if (hostId.isEmpty() || path.isEmpty()) continue
            raw += Favorite(
                id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                hostId = hostId,
                path = path,
                kind = if (o.optString("kind") == Favorite.Kind.File.id) Favorite.Kind.File else Favorite.Kind.Dir,
                label = o.optString("label").takeIf { it.isNotEmpty() },
                order = o.optInt("order", i),
                added = o.optLong("added"),
            )
        }
        val tidy = tidy(raw)
        return Snapshot(tidy, hint, needsRewrite = version != VERSION || tidy != raw)
    }

    fun encode(items: List<Favorite>, hintDismissed: Boolean): String {
        val arr = JSONArray()
        tidy(items).forEach { f ->
            arr.put(
                JSONObject().put("id", f.id).put("hostId", f.hostId).put("path", f.path).put("kind", f.kind.id)
                    .put("label", f.label ?: "").put("order", f.order).put("added", f.added),
            )
        }
        return JSONObject().put("version", VERSION).put("items", arr).put("hintDismissed", hintDismissed).toString(1)
    }
}

/**
 * 收藏的存储：`filesDir/favorites.json`，与 `hosts.json` 分开（收藏变了不能算主机配置变了）。主线程读写（数据量很小）。
 * 主机被删除时这里**不动**：收藏留着、在界面上置灰，由用户决定移不移除。
 */
class FavoriteRepository(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "favorites.json"))

    val items = mutableStateListOf<Favorite>()

    /** 空态引导被用户关掉了（此后没有收藏时那一行不占位置）。 */
    var hintDismissed by mutableStateOf(false)
        private set

    init {
        load()
    }

    private fun load() {
        if (!file.isFile) return
        val snap = try {
            Favorites.decode(file.readText())
        } catch (e: Exception) {
            // 坏文件留底，不崩、不覆盖用户能找回的数据
            WpLog.event("favorites", "load.failed", "reason" to e.javaClass.simpleName)
            file.renameTo(File(file.path + ".bad"))
            return
        }
        items.addAll(snap.items)
        hintDismissed = snap.hintDismissed
        if (snap.needsRewrite) save()
    }

    fun find(hostId: String, path: String): Favorite? = Favorites.find(items, hostId, path)

    /** 加一条；已收藏返回 false。 */
    fun add(hostId: String, path: String, kind: Favorite.Kind): Boolean {
        if (find(hostId, path) != null) return false
        replace(Favorites.add(items, hostId, path, kind))
        return true
    }

    fun remove(id: String) = replace(Favorites.remove(items, id))

    fun rename(id: String, label: String?) = replace(Favorites.rename(items, id, label))

    fun moveToFront(id: String) = replace(Favorites.moveToFront(items, id))

    fun move(id: String, toIndex: Int) = replace(Favorites.move(items, id, toIndex))

    /** 导入备份里的收藏，返回新增了几条。 */
    fun merge(incoming: List<Favorite>): Int {
        val before = items.size
        replace(Favorites.merge(items, incoming))
        return items.size - before
    }

    fun dismissHint() {
        hintDismissed = true
        save()
    }

    private fun replace(next: List<Favorite>) {
        if (next == items.toList()) return
        items.clear()
        items.addAll(next)
        save()
    }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Favorites.encode(items, hintDismissed))
        tmp.renameTo(file)
    }
}
