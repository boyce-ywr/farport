package com.ywr.waypoint.session

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import com.ywr.waypoint.core.ssh.HostKeyDecision
import com.ywr.waypoint.core.ssh.HostKeyRequest
import com.ywr.waypoint.core.ssh.SshInteraction
import com.ywr.waypoint.core.ssh.SshTarget
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 把 SSH 后台线程上的「需要用户决定」转成 UI 上的对话框队列。
 * 后台线程阻塞等待 [CompletableFuture]，超时（5 分钟）按拒绝处理。
 */
class UiInteraction : SshInteraction {

    sealed interface Prompt {
        class HostKey(val request: HostKeyRequest, val result: CompletableFuture<HostKeyDecision>) : Prompt
        class Password(val target: SshTarget, val prompt: String, val result: CompletableFuture<CharArray?>) : Prompt
    }

    /** UI 只读；按顺序弹出。 */
    val prompts = mutableStateListOf<Prompt>()

    private val main = Handler(Looper.getMainLooper())

    private fun <T> ask(make: (CompletableFuture<T>) -> Prompt, fallback: T): T {
        val f = CompletableFuture<T>()
        val p = make(f)
        main.post { prompts += p }
        return try {
            f.get(5, TimeUnit.MINUTES)
        } catch (_: Exception) {
            fallback
        } finally {
            main.post { prompts -= p }
        }
    }

    override fun confirmHostKey(request: HostKeyRequest): HostKeyDecision =
        ask({ Prompt.HostKey(request, it) }, HostKeyDecision.Reject)

    override fun promptPassword(target: SshTarget, prompt: String): CharArray? =
        ask({ Prompt.Password(target, prompt, it) }, null)
}
