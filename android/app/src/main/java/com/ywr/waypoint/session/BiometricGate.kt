package com.ywr.waypoint.session

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.registerForAuthenticationResult
import com.ywr.waypoint.core.creds.CredentialLockedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 「验证身份」的总入口：凭据挂了生物识别锁时，谁要用凭据（SSH 后台线程、主机编辑页、密钥库）
 * 谁就来这里要一次系统的身份验证（`androidx.biometric`：指纹 / 面容，或者退到锁屏密码）。
 *
 * 验证通过后 Keystore 里受保护的主密钥在 300 秒内可用，所以连续的操作只弹一次。
 */
class BiometricGate(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val serial = Any()
    @Volatile private var launcher: AuthenticationResultLauncher? = null
    @Volatile private var pending: CompletableFuture<Result>? = null

    class Result(val ok: Boolean, val message: String?)

    enum class Availability(private val messageRes: Int) {
        Ready(0),
        NoneEnrolled(R.string.biometric_none_enrolled),
        Unsupported(R.string.biometric_unsupported);

        val message: String? get() = if (messageRes == 0) null else tx(messageRes)
    }

    fun availability(): Availability = when (BiometricManager.from(app).canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)) {
        BiometricManager.BIOMETRIC_SUCCESS -> Availability.Ready
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> Availability.NoneEnrolled
        else -> Availability.Unsupported
    }

    /** Activity 在 onCreate 里调（必须早于 STARTED）；销毁时调 [detach]。 */
    fun attach(activity: ComponentActivity) {
        launcher = activity.registerForAuthenticationResult { result ->
            val p = pending ?: return@registerForAuthenticationResult
            pending = null
            p.complete(
                when {
                    result.isSuccess() -> Result(true, null)
                    else -> Result(false, result.error()?.errString?.toString())
                },
            )
        }
    }

    fun detach() {
        launcher = null
        pending?.complete(Result(false, tx(R.string.the_screen_was_closed)))
        pending = null
    }

    /**
     * 弹出系统的身份验证并**阻塞等待结果**。只能在后台线程调用。
     * 同一时刻只弹一个；App 不在前台（没有 Activity）时直接失败。
     */
    fun authenticateBlocking(reason: String): Result = synchronized(serial) {
        val l = launcher ?: return Result(false, tx(R.string.return_to_the_app_to_verify))
        val future = CompletableFuture<Result>()
        main.post {
            pending = future
            try {
                l.launch(
                    AuthenticationRequest.biometricRequest(tx(R.string.verify_your_identity), AuthenticationRequest.Biometric.Fallback.DeviceCredential) {
                        setSubtitle(reason)
                        setMinStrength(AuthenticationRequest.Biometric.Strength.Class3())
                    },
                )
            } catch (e: Exception) {
                pending = null
                future.complete(Result(false, e.message))
            }
        }
        try {
            future.get(3, TimeUnit.MINUTES)
        } catch (_: Exception) {
            pending = null
            main.post { runCatching { launcher?.cancel() } }
            Result(false, tx(R.string.identity_verification_timed_out))
        }
    }

    suspend fun authenticate(reason: String): Result = withContext(Dispatchers.IO) { authenticateBlocking(reason) }

    /**
     * 跑 [block]；如果因为凭据上着锁而失败，就验证一次身份再重试。后台线程调用。
     * @throws IllegalArgumentException 用户没通过/取消了验证（消息可直接展示）
     */
    fun <T> unlocking(reason: String, block: () -> T): T = try {
        block()
    } catch (e: CredentialLockedException) {
        val r = authenticateBlocking(reason)
        if (!r.ok) throw IllegalArgumentException(tx(R.string.identity_verification_failed) + (r.message?.let { tx(R.string.colon_detail, it) } ?: ""), e)
        block()
    }

    suspend fun <T> unlockingAsync(reason: String, block: () -> T): T = withContext(Dispatchers.IO) { unlocking(reason, block) }
}
