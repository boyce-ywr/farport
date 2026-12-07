package com.ywr.waypoint.session

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import com.ywr.waypoint.core.ssh.HostKeyDecision
import com.ywr.waypoint.core.ssh.HostKeyRequest
import com.ywr.waypoint.core.ssh.SshInteraction
import com.ywr.waypoint.core.ssh.SshTarget
import com.ywr.waypoint.feature.remote.RemotePrompts
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 把 SSH 后台线程上的「需要用户决定」转成 UI 上的对话框队列。
 * 后台线程阻塞等待 [CompletableFuture]，超时（5 分钟）按拒绝处理。
 */
class UiInteraction(private val trust: RemoteTrust) : SshInteraction, RemotePrompts {

    sealed interface Prompt {
        class HostKey(val request: HostKeyRequest, val result: CompletableFuture<HostKeyDecision>) : Prompt
        class Password(val title: String, val prompt: String, val result: CompletableFuture<CharArray?>) : Prompt

        /** RDP：用户名 / 域 / 密码。 */
        class Credentials(
            val title: String,
            val user: String?,
            val domain: String?,
            val result: CompletableFuture<Triple<String, String, CharArray>?>,
        ) : Prompt

        /** VNC（VeNCrypt）/ RDP 的 TLS 证书。[previous] 非空 = 和记住的不一样。 */
        class Certificate(
            val title: String,
            val fingerprint: String,
            val previous: String?,
            val detail: String,
            val result: CompletableFuture<Boolean>,
        ) : Prompt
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
        ask({ Prompt.Password(tx(R.string.enter_password), prompt, it) }, null)

    override fun password(title: String, prompt: String): CharArray? = ask({ Prompt.Password(title, prompt, it) }, null)

    override fun credentials(title: String, user: String?, domain: String?): Triple<String, String, CharArray>? =
        ask({ Prompt.Credentials(title, user, domain, it) }, null)

    /** 记住过且一致：直接信任；否则弹框（不一致时带上旧指纹），用户信任后记住。 */
    override fun confirmCertificate(
        trustKey: String,
        title: String,
        fingerprint: String,
        previousFingerprint: String?,
        detail: String,
    ): Boolean {
        val known = trust.get(trustKey)
        if (known == fingerprint) return true
        val ok = ask({ Prompt.Certificate(title, fingerprint, known ?: previousFingerprint, detail, it) }, false)
        if (ok) trust.put(trustKey, fingerprint)
        return ok
    }
}

/** 远程桌面（VNC/RDP）TLS 证书的信任记录：按主机配置 id 记一个指纹（SharedPreferences，指纹不是秘密）。 */
class RemoteTrust(context: android.content.Context) {
    private val prefs = context.getSharedPreferences("remote_trust", android.content.Context.MODE_PRIVATE)
    fun get(key: String): String? = prefs.getString(key, null)
    fun put(key: String, fingerprint: String) = prefs.edit().putString(key, fingerprint).apply()
    fun forget(key: String) = prefs.edit().remove(key).apply()
}
