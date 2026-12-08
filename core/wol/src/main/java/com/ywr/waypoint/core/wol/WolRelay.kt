package com.ywr.waypoint.core.wol

import com.ywr.waypoint.core.base.tx

/**
 * 经 SSH 中继发包：在内网里一台能 SSH 上去的机器（网关 / NAS / 常开的小主机）上执行一段 POSIX sh，由它在**它所在的广播域**里发魔术包。
 * UDP 广播没法走 SSH 端口转发（direct-tcpip 只有 TCP），所以用 exec 通道，不引新依赖。
 *
 * 远端按顺序找能设 SO_BROADCAST 的工具：`python3` → `python` → `perl`（Socket 模块，几乎所有类 Unix 都自带）→ `wakeonlan`；
 * 都没有时以 127 退出并在 stderr 说明（bash 的 `/dev/udp` 不能发广播，所以不用它）。
 * 包内容在本机算好、以十六进制传过去，远端只负责解码和发送；所有参数都经 [shellQuote]。
 */
object WolRelayScript {
    /** 远端成功时 stdout 第一行以它开头，后面跟用的工具名。 */
    const val OK_MARK = "waypoint-wol-sent"
    const val NO_TOOL_EXIT = 127

    fun build(target: WolTarget, repeats: Int = 3): String {
        val hex = WakeOnLan.toHex(WakeOnLan.magicPacket(target.mac))
        val p = shellQuote(hex)
        val a = shellQuote(target.broadcast)
        val t = shellQuote(target.port.toString())
        val n = shellQuote(repeats.toString())
        val mac = shellQuote(WakeOnLan.formatMac(target.mac))
        val py = shellQuote(
            "import socket,sys\n" +
                "s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)\n" +
                "s.setsockopt(socket.SOL_SOCKET,socket.SO_BROADCAST,1)\n" +
                "d=bytes(bytearray.fromhex(sys.argv[1]))\n" +
                "for _ in range(int(sys.argv[4])): s.sendto(d,(sys.argv[2],int(sys.argv[3])))\n",
        )
        val pl = shellQuote(
            "use Socket;socket(S,PF_INET,SOCK_DGRAM,getprotobyname('udp'))||die \$!;" +
                "setsockopt(S,SOL_SOCKET,SO_BROADCAST,1)||die \$!;my \$d=pack('H*',\$ARGV[0]);" +
                "my \$a=sockaddr_in(\$ARGV[2],inet_aton(\$ARGV[1]));for(1..\$ARGV[3]){send(S,\$d,0,\$a)||die \$!}",
        )
        return buildString {
            append("P=").append(p).append("; A=").append(a).append("; T=").append(t).append("; N=").append(n).append("\n")
            append("if command -v python3 >/dev/null 2>&1; then python3 -c ").append(py).append(" \"\$P\" \"\$A\" \"\$T\" \"\$N\" && echo '$OK_MARK python3'\n")
            append("elif command -v python >/dev/null 2>&1; then python -c ").append(py).append(" \"\$P\" \"\$A\" \"\$T\" \"\$N\" && echo '$OK_MARK python'\n")
            append("elif command -v perl >/dev/null 2>&1; then perl -e ").append(pl).append(" \"\$P\" \"\$A\" \"\$T\" \"\$N\" && echo '$OK_MARK perl'\n")
            append("elif command -v wakeonlan >/dev/null 2>&1; then wakeonlan -i \"\$A\" -p \"\$T\" ").append(mac).append(" >/dev/null && echo '$OK_MARK wakeonlan'\n")
            append("else echo 'no python3/python/perl/wakeonlan on relay host' >&2; exit $NO_TOOL_EXIT; fi\n")
        }
    }

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * 解释远端结果：成功返回用到的工具名；失败抛 [IllegalStateException]（消息给用户看）。
     */
    fun interpret(exitCode: Int?, stdout: String, stderr: String): String {
        val line = stdout.lineSequence().firstOrNull { it.startsWith(OK_MARK) }
        if (exitCode == 0 && line != null) return line.removePrefix(OK_MARK).trim().ifEmpty { "?" }
        if (exitCode == NO_TOOL_EXIT) throw IllegalStateException(tx(R.string.wol_relay_no_tool))
        val why = stderr.trim().lineSequence().lastOrNull().orEmpty().ifEmpty { tx(R.string.wol_relay_exit_code, exitCode.toString()) }
        throw IllegalStateException(tx(R.string.wol_relay_failed, why))
    }
}

/**
 * 经 SSH 中继发送。[exec] 在中继主机上执行命令并返回（退出码, stdout, stderr）——App 用 `SshConnection.exec` 实现；
 * [relayName] 只用于说明文字。
 */
class SshRelaySender(
    private val relayName: String,
    private val exec: (command: String) -> Triple<Int?, String, String>,
) : WolSender {
    override fun send(target: WolTarget): String {
        val (code, out, err) = exec(WolRelayScript.build(target))
        val tool = WolRelayScript.interpret(code, out, err)
        return tx(R.string.wol_desc_relay, relayName, "${target.broadcast}:${target.port}", tool)
    }
}
