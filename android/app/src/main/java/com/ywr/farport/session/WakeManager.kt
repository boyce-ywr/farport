package com.ywr.farport.session

import com.ywr.farport.core.base.tx

import androidx.compose.runtime.mutableStateMapOf
import com.ywr.farport.core.wol.LocalUdpSender
import com.ywr.farport.R
import com.ywr.farport.core.wol.WolRelayScript
import com.ywr.farport.core.wol.WakeSequence
import com.ywr.farport.core.wol.WakeState
import com.ywr.farport.core.wol.WolSender
import com.ywr.farport.core.wol.WolTarget
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.Protocol
import com.ywr.farport.data.WolConfig
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration

/**
 * 远程开机（D15 补充）：按主机记一条正在进行的 [WakeSequence]，状态放在 Compose 可观察的表里（首页卡片下面的状态条照着画）。
 * 每次唤醒一个后台线程，不碰主线程。
 *
 * - 发送：本机直发 UDP 广播（[LocalUdpSender]）；或经一台已保存的 SSH 主机执行远端发包脚本（[SshRelaySender] + `SshConnection.exec`）
 * - 探测：等开机时轮询这台主机自己的服务端口（SSH 22 / VNC / RDP 端口）。主机在内网、经 SSH 中继或隧道才够得着时，
 *   由那台 SSH 主机开 direct-tcpip 通道替我们探（`SshConnection.probeTcp`）；否则本机直接 TCP 连
 */
class WakeManager(
    private val app: android.content.Context,
    private val sessions: SessionManager,
    private val lookup: (String) -> HostProfile?,
) {
    val states = mutableStateMapOf<String, WakeState>()
    private val running = HashMap<String, WakeSequence>()
    private val main = Handler(Looper.getMainLooper())

    /** 界面计时用的时钟（与 [WakeSequence] 一致）。 */
    fun now(): Long = SystemClock.elapsedRealtime()

    /** 用哪台 SSH 主机中继：显式选的 > 这条连接自己的隧道主机 / 跳板。不经 SSH 返回 null。 */
    fun relayFor(host: HostProfile, cfg: WolConfig): HostProfile? {
        if (!cfg.viaSsh) return null
        val id = cfg.relayHostId ?: host.gatewayHostId
            ?: throw IllegalArgumentException(tx(R.string.wol_err_no_relay))
        val relay = lookup(id) ?: throw IllegalArgumentException(tx(R.string.wol_err_relay_deleted))
        require(relay.protocol == Protocol.Ssh) { tx(R.string.wol_err_relay_not_ssh) }
        return relay
    }

    fun wake(host: HostProfile) {
        val cfg = host.effectiveWol ?: return
        synchronized(running) { running.remove(host.id)?.cancel() }
        val seq = try {
            val target = WolTarget.of(cfg.mac, cfg.broadcast, cfg.port)
            val relay = relayFor(host, cfg)
            // 状态条上的「经由」用界面语言写（core 里的说明是给日志 / 单测的）
            val sender: WolSender = if (relay != null) {
                val conn = sessions.sshConnection(relay)
                val name = relay.name.ifBlank { relay.host }
                WolSender { t ->
                    val r = conn.exec(WolRelayScript.build(t), Duration.ofSeconds(20), 64 * 1024)
                    val tool = WolRelayScript.interpret(r.exitCode, r.stdoutText(), r.stderrText())
                    tx(R.string.wol_via_relay, name, tool, t.broadcast, t.port)
                }
            } else {
                val local = LocalUdpSender()
                WolSender { t ->
                    local.send(t)
                    tx(R.string.wol_via_local, t.broadcast, t.port)
                }
            }
            // 探测：经中继 / 隧道主机 / 跳板（主机在跳板后面时本机够不着，由最后一跳替我们敲门），或本机直连
            val probeVia = relay ?: host.gatewayHostId?.let(lookup)?.takeIf { it.protocol == Protocol.Ssh }
            val probe: () -> Boolean = if (probeVia != null) {
                val conn = sessions.sshConnection(probeVia)
                ({ conn.probeTcp(host.host, host.port, Duration.ofSeconds(3)) })
            } else {
                ({ tcpOpen(host.host, host.port, 2000) })
            }
            WakeSequence(target, sender, probe, clock = ::now, onState = { s -> main.post { states[host.id] = s } })
        } catch (e: IllegalArgumentException) {
            states[host.id] = WakeState.SendFailed(e.message ?: tx(R.string.wol_err_config))
            return
        }
        states[host.id] = WakeState.Sending
        synchronized(running) { running[host.id] = seq }
        Thread({
            try {
                seq.run()
            } finally {
                synchronized(running) { if (running[host.id] === seq) running.remove(host.id) }
            }
        }, "wol-${host.id.take(8)}").apply { isDaemon = true }.start()
    }

    fun cancel(hostId: String) {
        synchronized(running) { running.remove(hostId) }?.cancel()
    }

    /** 收起状态条（结束了的才收）。 */
    fun dismiss(hostId: String) {
        if (states[hostId]?.finished == true) states.remove(hostId)
    }

    private fun tcpOpen(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    } catch (e: java.io.IOException) {
        false
    }
}
