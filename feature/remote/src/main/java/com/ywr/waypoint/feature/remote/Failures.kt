package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.rdp.RdpErrors
import com.ywr.waypoint.core.vnc.RfbAuthException
import com.ywr.waypoint.core.vnc.RfbUnsupportedException
import com.ywr.waypoint.core.vnc.SecurityType
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 把协议层的异常 / 错误码归成 [FailureKind]。纯逻辑，单测覆盖。 */
object Failures {
    /** 连接阶段的通用异常（建 TCP、开 SSH 隧道）。[everConnected]：之前连上过（那么 IO 错误多半是网络断了）。 */
    fun fromException(e: Throwable, reason: String, everConnected: Boolean = false): Failure {
        val chain = generateSequence(e) { it.cause }.toList()
        val root = chain.last()
        val msg = chain.joinToString(" ") { it.message.orEmpty() }
        val kind = when {
            chain.any { it is UnknownHostException } -> FailureKind.HostNotFound
            chain.any { it is NoRouteToHostException } || msg.contains("ENETUNREACH") || msg.contains("unreachable", true) -> FailureKind.Unreachable
            chain.any { it is SocketTimeoutException } || msg.contains("ETIMEDOUT") || msg.contains("timed out", true) -> FailureKind.Timeout
            chain.any { it is ConnectException } || msg.contains("ECONNREFUSED") || msg.contains("refused", true) -> FailureKind.PortClosed
            everConnected && root is IOException -> FailureKind.NetworkLost
            else -> FailureKind.Other
        }
        return Failure(kind, reason)
    }

    fun vnc(cause: Throwable?, reason: String, securityType: Int, everConnected: Boolean): Failure {
        val auth = generateSequence(cause) { it.cause }.filterIsInstance<RfbAuthException>().firstOrNull()
        if (auth != null) {
            val kind = when (auth.kind) {
                RfbAuthException.Kind.Rejected -> if (securityType == SecurityType.ARD) FailureKind.ArdRejected else FailureKind.WrongPassword
                RfbAuthException.Kind.TooManyAttempts -> FailureKind.TooManyAttempts
                RfbAuthException.Kind.Cancelled -> FailureKind.Cancelled
                RfbAuthException.Kind.CertificateRejected -> FailureKind.CertUntrusted
                RfbAuthException.Kind.Refused ->
                    if (reason.contains("too many", true) || reason.contains("blacklist", true)) FailureKind.TooManyAttempts else FailureKind.Refused
            }
            return Failure(kind, reason)
        }
        if (generateSequence(cause) { it.cause }.any { it is RfbUnsupportedException }) return Failure(FailureKind.Unsupported, reason)
        if (cause == null) return Failure(if (everConnected) FailureKind.NetworkLost else FailureKind.Other, reason)
        return fromException(cause, reason, everConnected)
    }

    private const val CONNECT = 2 shl 16

    fun rdp(code: Int, reason: String, everConnected: Boolean, certRejected: Boolean): Failure {
        val kind = when {
            certRejected -> FailureKind.CertUntrusted
            code == RdpErrors.CANCELLED -> FailureKind.Cancelled
            code == CONNECT or 0x04 || code == CONNECT or 0x05 -> FailureKind.HostNotFound
            code == CONNECT or 0x06 -> FailureKind.PortClosed
            code == CONNECT or 0x0D -> if (everConnected) FailureKind.NetworkLost else FailureKind.Timeout
            code == RdpErrors.AUTHENTICATION_FAILED || code == RdpErrors.LOGON_FAILURE || code == RdpErrors.WRONG_PASSWORD ||
                code == CONNECT or 0x1B -> FailureKind.WrongPassword
            code in listOf(0x0A, 0x0E, 0x0F, 0x12, 0x13, 0x16, 0x18, 0x19, 0x1A).map { CONNECT or it } -> FailureKind.AccountProblem
            code in listOf(0x08, 0x0C, 0x1E, 0x1F).map { CONNECT or it } -> FailureKind.Unsupported
            code == 0 || (code shr 16) == 1 -> if (everConnected) FailureKind.NetworkLost else FailureKind.Other
            else -> if (everConnected) FailureKind.NetworkLost else FailureKind.Other
        }
        return Failure(kind, reason)
    }
}
