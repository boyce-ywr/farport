package com.ywr.farport.feature.files

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.ShellPath
import com.ywr.farport.core.files.UploadPaths

/** 「在终端中插入路径」往哪插（数据在 App 层：会话表）。 */
fun interface TerminalHooks {
    /**
     * 这个位置所在的主机此刻有连着的终端会话 → 返回「把文字打进那个会话」（不回车）；
     * 没有 → null，菜单里不出现这一项。
     */
    fun insertInto(tab: FileTab): ((String) -> Unit)?
}

/**
 * 一个位置上的路径动作：复制路径 / 复制为 cd 命令 / 在终端中插入路径，做完用一句提示把**完整内容**亮出来
 * （引号加没加、加在哪，用户一眼能看到）。文字怎么拼在 [ShellPath]。
 */
internal class PathActions(
    private val workspace: FilesWorkspace,
    private val tab: FileTab,
    private val clipboard: ClipboardManager?,
    private val terminal: TerminalHooks?,
) {
    fun copyPath(path: String) = copy(ShellPath.absolute(path))

    fun copyCd(path: String, isDirectory: Boolean) = copy(ShellPath.cdTo(path, isDirectory))

    private fun copy(text: String) {
        // 授权目录（SAF）对外的是「相对授权根」的虚拟路径，设备上并没有这个路径：和压缩包里一样不给，说明为什么
        if (tab.backend.kind == FileBackend.Kind.Saf) return workspace.toast(tx(R.string.fm_path_not_real))
        clipboard?.setPrimaryClip(ClipData.newPlainText("path", text))
        workspace.toast(tx(R.string.fm_copied_text, text))
    }

    fun inserter(): ((String) -> Unit)? = terminal?.insertInto(tab)

    /** 和终端附件插入路径同一种写法：按需加引号、末尾留一个空格、不回车。 */
    fun insert(into: (String) -> Unit, path: String) {
        val text = UploadPaths.insertText(listOf(ShellPath.absolute(path)))
        into(text)
        workspace.toast(tx(R.string.fm_inserted_text, text.trimEnd()))
    }
}

/**
 * 路径菜单的那几项（放在 DropdownMenu 里）。cd 的目标：[path] 是目录就是它自己，是文件就是它所在的目录。
 * [indent]：「更多」菜单里的项前面留了打勾的位置，跟着缩进。
 */
@Composable
internal fun PathMenuItems(
    paths: PathActions,
    path: String,
    isDirectory: Boolean,
    indent: Boolean = false,
    enabled: Boolean = true,
    onDone: () -> Unit,
) {
    val pad = if (indent) "    " else ""
    DropdownMenuItem(text = { Text(pad + tx(R.string.fm_copy_path)) }, enabled = enabled, onClick = {
        onDone()
        paths.copyPath(path)
    })
    DropdownMenuItem(text = { Text(pad + tx(R.string.fm_copy_cd)) }, enabled = enabled, onClick = {
        onDone()
        paths.copyCd(path, isDirectory)
    })
    paths.inserter()?.let { into ->
        DropdownMenuItem(text = { Text(pad + tx(R.string.fm_insert_path)) }, enabled = enabled, onClick = {
            onDone()
            paths.insert(into, path)
        })
    }
}

/**
 * 给本身没有点按动作的地方接长按（有点按的用 `combinedClickable`），读屏也能触发。
 * [action] 只能碰记住的状态 / 进程级对象：手势协程不随重组重启。
 */
internal fun Modifier.onLongPress(label: String, action: () -> Unit): Modifier =
    pointerInput(Unit) { detectTapGestures(onLongPress = { action() }) }
        .semantics {
            onLongClick(label) {
                action()
                true
            }
        }
