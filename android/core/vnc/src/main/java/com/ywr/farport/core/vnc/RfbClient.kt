package com.ywr.farport.core.vnc

import com.ywr.farport.core.base.tx
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** 画质档位：决定像素格式、编码偏好与 Tight JPEG 质量。 */
enum class RfbQuality(private val labelRes: Int) {
    /** 无损：ZRLE / Tight 无 JPEG，32 位真彩。 */
    Lossless(R.string.vnc_quality_lossless),
    High(R.string.vnc_quality_high),
    Medium(R.string.vnc_quality_medium),

    /** 16 位色 + 低 JPEG 质量，省流量。 */
    Low(R.string.vnc_quality_low);

    val label: String get() = tx(labelRes)
}

data class RfbConfig(
    /** 只用于 TLS 证书确认里的展示与记忆。 */
    val host: String,
    val port: Int,
    val quality: RfbQuality = RfbQuality.High,
    /** ClientInit 的 shared 标志：不踢掉其他已连上的查看端。 */
    val shared: Boolean = true,
    /** 连接已经在 SSH 隧道里（明文 VeNCrypt Plain 只在这种情况下才允许）。 */
    val tunnelled: Boolean = false,
)

/** 握手协商出来的东西，给界面展示 / 测试断言。 */
data class RfbServerInfo(
    val version: String,
    val securityType: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val serverFormat: PixelFormat,
) {
    /**
     * macOS 屏幕共享（`RFB 003.889`）。我们回 3.8，它就按普通 RFB 说话，但有几处与标准不同（真机实测，见 docs/m3-remote.md「真实验证」）：
     * `Alt_L/Alt_R` 被当成 Command、`Meta_L/Meta_R` 才是 Option；不发 ServerCutText，收到 ClientCutText 反而会把 Mac 的剪贴板清空。
     */
    val apple: Boolean get() = version == "3.889"
}

/** 握手的里程碑：选定安全类型（开始认证）→ 认证通过（开始初始化）→ 第一帧画面处理完。 */
enum class RfbPhase { Auth, Init, FirstUpdate }

/**
 * 解码线程上的回调。[onUpdate] 时持有 [Framebuffer.lock]，实现方应只做「把脏矩形拷进 Bitmap + 请求重绘」。
 */
interface RfbListener {
    /** 握手推进到了 [phase]（连接线程上调用）。 */
    fun onPhase(phase: RfbPhase) {}
    fun onResize(fb: Framebuffer) {}
    fun onUpdate(fb: Framebuffer, dirty: List<Rect>)
    fun onCursor(cursor: RemoteCursor?) {}
    fun onBell() {}
    fun onClipboard(text: String) {}
}

/**
 * 一条 RFB 连接（RFC 6143 + 社区扩展）。
 *
 * 用法：[handshake]（阻塞，完成版本/安全/初始化）→ 在专门的线程上 [runLoop]（阻塞直到断开）。
 * 发送方法（键鼠、剪贴板、刷新请求）任何线程都能调，内部排进发送线程，不阻塞调用方。
 */
class RfbClient(
    private val config: RfbConfig,
    private val creds: RfbCredentials,
    private val listener: RfbListener,
    images: ImageDecoder? = null,
) : Closeable {
    private lateinit var socket: Socket
    private lateinit var input: RfbInput
    private lateinit var output: OutputStream
    private val closed = AtomicBoolean()

    lateinit var framebuffer: Framebuffer
        private set
    lateinit var info: RfbServerInfo
        private set

    private val decoders = Decoders({ framebuffer }, images)
    private val sendQueue = LinkedBlockingQueue<ByteArray>()
    private var sender: Thread? = null

    /** 编码统计（编码号 → 矩形数），给调试与测试用。 */
    val encodingCounts: Map<Int, Int> get() = HashMap(decoders.counts)

    /** 协商出的安全类型（-1 = 还没选）；失败时用来分类（ARD 被拒和 VNC 密码错的下一步不同）。 */
    @Volatile var securityType = -1
        private set

    /** 当前画质（握手时按 [RfbConfig.quality]；之后可以 [setQuality] 在线换档）。 */
    @Volatile var quality = config.quality
        private set
    @Volatile private var pendingQuality: RfbQuality? = null

    /** 两次增量请求之间至少隔多久（帧率上限：30 fps = 33 ms；0 = 不限）。 */
    @Volatile var minFrameIntervalMs = 0L

    /**
     * 请求节奏（见 [UpdatePacer]）：收到更新立刻要下一帧；有输入、或在途请求太久没回音（服务端没变化就不回）时补发；
     * 静止时保持低频心跳，远端自己的变化也能要回来。[pacer]、[fullPending]、探测状态都只在 [lock] 里改。
     * 请求只由发送线程发（[pump]），别的线程改完状态后 [wake] 它。
     */
    private val pacer = UpdatePacer()
    private val lock = Any()
    private var fullPending = false

    /** 换档前发的同步探测（排在所有增量请求之后）：它的回答之前，旧请求的回答都已经到了。 */
    private var syncProbe = false

    /** 后台：每秒只要一次画面（保持连接、看门狗不误报），省电省流量。 */
    @Volatile var paused = false

    /** 最近一次收到服务端消息的时间（System.nanoTime），看门狗用。 */
    @Volatile var lastMessageAt = 0L
        private set

    /** 远端的显示器（ExtendedDesktopSize 给的屏幕布局）；只有一个或服务端不报时为空。 */
    @Volatile var screens: List<Rect> = emptyList()
        private set

    // ---- 统计：延迟 / 帧率 / 带宽 / 解码 / 输入到画面 ----
    /** 单次画面更新的解码耗时（EWMA，毫秒）。 */
    @Volatile var decodeMs: Float = 0f
        private set

    /** 输入（按键 / 点击）到下一次画面变化的时间（EWMA，毫秒）；没量到为 null。 */
    @Volatile var inputLatencyMs: Int? = null
        private set

    /** 最近一次「输入 → 画面变化」的原始值（测量脚本读日志用）。 */
    @Volatile var lastInputLatencyMs: Int? = null
        private set
    @Volatile private var inputAt = 0L
    private var firstUpdateSeen = false
    @Volatile var latencyMs: Int? = null
        private set
    @Volatile var updatesPerSecond: Float = 0f
        private set
    @Volatile var kilobytesPerSecond: Float = 0f
        private set
    @Volatile private var probeSentAt = 0L
    private var statWindowStart = 0L
    private var statUpdates = 0
    private var statBytes = 0L

    /**
     * 握手：版本 → 安全类型 → 认证 → ClientInit/ServerInit → 设像素格式与编码 → 请求第一帧。
     * 失败抛 [RfbAuthException]（密码等问题，不要自动重试）或其他 [IOException]。
     */
    fun handshake(socket: Socket): RfbServerInfo {
        this.socket = socket
        socket.tcpNoDelay = true
        input = RfbInput(socket.getInputStream())
        output = socket.getOutputStream()

        val versionLine = String(input.readBytes(12), Charsets.US_ASCII)
        val m = Regex("^RFB (\\d{3})\\.(\\d{3})\n$").find(versionLine)
            ?: throw RfbUnsupportedException(tx(R.string.vnc_not_a_vnc_service_handshake, versionLine.trim().take(20)))
        val major = m.groupValues[1].toInt()
        val minor = m.groupValues[2].toInt()
        // 3.889 是 Apple 的版本号，行为同 3.8；4.x/5.x（RealVNC、Intel AMT）也按 3.8 说话
        val ours = when {
            major == 3 && minor < 7 -> 3
            major == 3 && minor == 7 -> 7
            else -> 8
        }
        if (major < 3) throw RfbUnsupportedException(tx(R.string.vnc_unsupported_rfb_version, major, minor))
        output.write("RFB 003.00$ours\n".toByteArray(Charsets.US_ASCII))
        output.flush()

        val secType = negotiateSecurity(ours)
        listener.onPhase(RfbPhase.Init)

        // ClientInit / ServerInit
        output.write(if (config.shared) 1 else 0)
        output.flush()
        val w = input.readU16()
        val h = input.readU16()
        val serverFormat = PixelFormat.read(input)
        val name = String(input.readBytes(input.readU32().toInt().coerceAtMost(1 shl 16)), Charsets.UTF_8)
        framebuffer = Framebuffer(w, h)
        info = RfbServerInfo("${major}.${"%03d".format(minor)}", secType, name, w, h, serverFormat)

        val fmt = formatFor(quality)
        decoders.format = fmt
        send(RfbMessages.setPixelFormat(fmt))
        send(RfbMessages.setEncodings(encodingsFor(quality)))
        send(RfbMessages.updateRequest(false, 0, 0, w, h))
        pacer.onSent(nowMs())
        flushQueue()
        return info
    }

    private fun negotiateSecurity(minor: Int): Int {
        val type: Int
        if (minor == 3) {
            // 3.3：服务端直接指定
            type = input.readS32()
            if (type == SecurityType.INVALID) throw RfbAuthException(readReason(tx(R.string.vnc_the_server_refused_the_connection)), RfbAuthException.Kind.Refused)
            if (type != SecurityType.NONE && type != SecurityType.VNC_AUTH) {
                throw RfbUnsupportedException(tx(R.string.vnc_the_rfb_3_3_server_requires, SecurityType.name(type)))
            }
        } else {
            val n = input.readU8()
            if (n == 0) throw RfbAuthException(readReason(tx(R.string.vnc_the_server_refused_the_connection)), RfbAuthException.Kind.Refused)
            val offered = IntArray(n) { input.readU8() }.toList()
            type = chooseSecurity(offered, creds.username() != null)
                ?: throw RfbUnsupportedException(tx(R.string.vnc_the_server_only_offers_unsupported_security, offered.joinToString { SecurityType.name(it) }))
            output.write(type)
            output.flush()
        }
        securityType = type
        listener.onPhase(RfbPhase.Auth)
        when (type) {
            SecurityType.NONE -> if (minor >= 8) securityResult(minor)
            SecurityType.VNC_AUTH -> {
                RfbSecurity.vncAuth(input, output, creds)
                securityResult(minor)
            }
            SecurityType.ARD -> {
                RfbSecurity.ard(input, output, creds)
                securityResult(minor)
            }
            SecurityType.TIGHT -> tightSecurity(minor)
            SecurityType.VENCRYPT -> veNCrypt(minor)
        }
        return type
    }

    private fun readReason(fallback: String): String =
        runCatching { input.readString(4096).ifBlank { fallback } }.getOrDefault(fallback)

    private fun securityResult(minor: Int) {
        val r = input.readS32()
        if (r == 0) return
        val reason = if (minor >= 8) readReason(tx(R.string.vnc_authentication_failed)) else tx(R.string.vnc_authentication_failed)
        if (r == 2) throw RfbAuthException(tx(R.string.vnc_too_many_attempts_the_server_is, reason), RfbAuthException.Kind.TooManyAttempts)
        // 有的服务端（TigerVNC）锁定时不用 2，而是在原因里写 too many
        if (reason.contains("too many", ignoreCase = true) || reason.contains("blacklist", ignoreCase = true)) {
            throw RfbAuthException(reason, RfbAuthException.Kind.TooManyAttempts)
        }
        throw RfbAuthException(reason)
    }

    /** Tight 安全类型（16）：不用隧道；认证子类型只认 None / VNC 密码。 */
    private fun tightSecurity(minor: Int) {
        val tunnels = input.readU32().toInt()
        val tunnelCodes = List(tunnels) { readCapability() }
        if (tunnels > 0) {
            if (0 !in tunnelCodes) throw RfbUnsupportedException(tx(R.string.vnc_tight_security_the_server_requires_tunnellin))
            output.write(RfbMessage().s32(0).toByteArray())
            output.flush()
        }
        val auths = input.readU32().toInt()
        val authCodes = List(auths) { readCapability() }
        if (auths == 0) {
            if (minor >= 8) securityResult(minor)
            return
        }
        val pick = when {
            SecurityType.NONE in authCodes -> SecurityType.NONE
            SecurityType.VNC_AUTH in authCodes -> SecurityType.VNC_AUTH
            else -> throw RfbUnsupportedException(tx(R.string.vnc_tight_security_no_supported_authentication_s, authCodes.joinToString()))
        }
        output.write(RfbMessage().s32(pick).toByteArray())
        output.flush()
        if (pick == SecurityType.VNC_AUTH) RfbSecurity.vncAuth(input, output, creds)
        securityResult(minor)
    }

    private fun readCapability(): Int {
        val code = input.readS32()
        input.skip(12) // vendor[4] + name[8]
        return code
    }

    /** VeNCrypt（19）：0.2 版；支持 X509None/X509Vnc/X509Plain（TLS + 证书确认）与 Plain（仅 SSH 隧道内）。 */
    private fun veNCrypt(minor: Int) {
        val maj = input.readU8()
        val min = input.readU8()
        if (maj != 0 || min < 2) throw RfbUnsupportedException(tx(R.string.vnc_vencrypt_version_isn_t_supported, maj, min))
        output.write(byteArrayOf(0, 2))
        output.flush()
        if (input.readU8() != 0) throw RfbProtocolException(tx(R.string.vnc_vencrypt_version_negotiation_failed))
        val n = input.readU8()
        val subs = List(n) { input.readU32().toInt() }
        val pick = chooseVeNCrypt(subs, config.tunnelled, creds.username() != null)
            ?: throw RfbUnsupportedException(
                tx(R.string.vnc_vencrypt_no_usable_sub_type_server, subs.joinToString()),
            )
        output.write(RfbMessage().s32(pick).toByteArray())
        output.flush()
        if (pick != VeNCryptSubtype.PLAIN) {
            if (input.readU8() != 1) throw RfbProtocolException(tx(R.string.vnc_vencrypt_the_server_refused_sub_type, pick))
            startTls()
        }
        when (pick) {
            VeNCryptSubtype.X509_NONE -> {}
            VeNCryptSubtype.X509_VNC -> RfbSecurity.vncAuth(input, output, creds)
            VeNCryptSubtype.X509_PLAIN, VeNCryptSubtype.PLAIN -> RfbSecurity.plain(output, creds)
        }
        securityResult(minor)
    }

    private fun startTls() {
        var chain: Array<X509Certificate> = emptyArray()
        // 证书不走系统 CA（VNC 服务端几乎都是自签名）：握手时先记下证书链，握手完再交给使用方确认指纹。
        // 确认之前不发送任何凭据。
        val capture = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, authType: String?) = throw java.security.cert.CertificateException()
            override fun checkServerTrusted(c: Array<out X509Certificate>, authType: String?) {
                chain = arrayOf(*c)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(capture), null)
        if (input.lim - input.pos > 0) throw RfbProtocolException(tx(R.string.vnc_vencrypt_unexpected_data_before_tls))
        val tls = ctx.socketFactory.createSocket(socket, config.host, config.port, true) as SSLSocket
        tls.useClientMode = true
        tls.startHandshake()
        val leaf = chain.firstOrNull() ?: throw RfbProtocolException(tx(R.string.vnc_tls_the_server_didn_t_present))
        val ci = CertificateInfo(
            config.host, config.port, RfbSecurity.fingerprint(leaf),
            leaf.subjectX500Principal.name, leaf.issuerX500Principal.name,
            leaf.subjectX500Principal == leaf.issuerX500Principal,
        )
        if (!creds.confirmCertificate(ci)) {
            runCatching { tls.close() }
            throw RfbAuthException(tx(R.string.vnc_the_certificate_wasn_t_trusted_disconnected), RfbAuthException.Kind.CertificateRejected)
        }
        socket = tls
        input = RfbInput(tls.inputStream)
        output = tls.outputStream
    }

    /**
     * 消息循环：直到连接断开或 [close]。正常关闭返回；异常断开抛 [IOException]。
     */
    fun runLoop() {
        startSender()
        statWindowStart = System.nanoTime()
        try {
            while (!closed.get()) {
                val type = input.readU8()
                lastMessageAt = System.nanoTime()
                when (type) {
                    0 -> framebufferUpdate()
                    1 -> colourMap()
                    2 -> listener.onBell()
                    3 -> {
                        input.skip(3)
                        val text = input.readString(8 shl 20)
                        listener.onClipboard(text.replace("\r\n", "\n"))
                    }
                    else -> throw RfbProtocolException(tx(R.string.vnc_unknown_server_message_type, type))
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) throw e
        } finally {
            close()
        }
    }

    private fun framebufferUpdate() {
        input.skip(1)
        val n = input.readU16()
        val receivedAt = System.nanoTime()
        val probe = probeSentAt
        if (probe != 0L) {
            val rtt = ((receivedAt - probe) / 1_000_000).toInt()
            latencyMs = latencyMs?.let { (it * 3 + rtt) / 4 } ?: rtt
            probeSentAt = 0L
        }
        val bytesBefore = input.bytesRead
        var resized = false
        val fb = framebuffer
        var changed = false
        var dirtyRects: List<Rect> = emptyList()
        synchronized(fb.lock) {
            for (i in 0 until n) {
                val x = input.readU16()
                val y = input.readU16()
                val w = input.readU16()
                val h = input.readU16()
                when (val enc = input.readS32()) {
                    Encoding.LAST_RECT -> break
                    Encoding.DESKTOP_SIZE -> {
                        fb.resize(w, h)
                        resized = true
                    }
                    Encoding.EXTENDED_DESKTOP_SIZE -> {
                        val n = input.readU8()
                        input.skip(3L)
                        val list = ArrayList<Rect>(n)
                        repeat(n) {
                            input.skip(4) // id
                            val sx = input.readU16()
                            val sy = input.readU16()
                            val sw = input.readU16()
                            val sh = input.readU16()
                            input.skip(4) // flags
                            list += Rect(sx, sy, sw, sh)
                        }
                        if (y == 0) screens = if (list.size > 1) list else emptyList()
                        // x = 原因，y = 状态；状态非 0 表示我们的改尺寸请求被拒，尺寸不变
                        if (y == 0 && (w != fb.width || h != fb.height)) {
                            fb.resize(w, h)
                            resized = true
                        }
                    }
                    Encoding.CURSOR -> listener.onCursor(decoders.cursor(input, x, y, w, h))
                    else -> decoders.decode(input, enc, x, y, w, h)
                }
            }
            if (resized) listener.onResize(fb)
            val dirty = fb.takeDirty()
            dirtyRects = dirty
            if (dirty.isNotEmpty()) {
                changed = true
                listener.onUpdate(fb, dirty)
            }
        }
        // 统计
        statUpdates++
        statBytes += input.bytesRead - bytesBefore
        val now = System.nanoTime()
        val costMs = (now - receivedAt) / 1e6f
        decodeMs = if (decodeMs == 0f) costMs else decodeMs * 0.8f + costMs * 0.2f
        val ia = inputAt
        if (changed && ia != 0L) {
            val lat = ((now - ia) / 1_000_000).toInt()
            inputAt = 0L
            if (lat < 1500) {
                lastInputLatencyMs = lat
                inputLatencyMs = inputLatencyMs?.let { (it * 3 + lat) / 4 } ?: lat
            }
        }
        if (!firstUpdateSeen) {
            firstUpdateSeen = true
            listener.onPhase(RfbPhase.FirstUpdate)
        }
        val dt = now - statWindowStart
        if (dt > 1_000_000_000L) {
            updatesPerSecond = statUpdates * 1e9f / dt
            kilobytesPerSecond = statBytes * 1e9f / dt / 1024f
            statUpdates = 0
            statBytes = 0
            statWindowStart = now
        }
        // 只是 1×1 探测的回答：不算回答了在途的增量请求（有的服务端把两者分开回答，增量那个的回答可能还在后面）。
        // 合并回答的服务端（TigerVNC）若因此把增量请求「用掉」了，最迟一个心跳后补发。
        val probeOnly = probe != 0L && !resized && dirtyRects.all { it == PROBE_RECT }
        synchronized(lock) {
            // 补发过的请求可能还有回答在路上（旧像素格式），这时不换档，等下一次干净的回答（或同步探测的回答）
            val clean = pacer.unanswered <= 1 || (probeOnly && syncProbe)
            syncProbe = false
            if (!probeOnly) pacer.onUpdate(nowMs(), changed || resized)
            // 在线换档：此刻没有未完成的请求（探测也回来了），改像素格式与编码不会和在途的画面错位
            val q = pendingQuality
            if (q != null && clean && probeSentAt == 0L) {
                pendingQuality = null
                if (q != quality) {
                    val newFmt = formatFor(q)
                    if (newFmt != formatFor(quality)) {
                        send(RfbMessages.setPixelFormat(newFmt))
                        decoders.format = newFmt
                        fullPending = true
                    }
                    send(RfbMessages.setEncodings(encodingsFor(q)))
                    quality = q
                }
            }
        }
        wake()
    }

    /**
     * 发送线程：该要画面就发请求，返回下一次该检查的等待毫秒数。
     * 下一帧是增量请求整屏（服务端有变化才回）；每 2 秒顺带一个 1×1 的非增量请求测往返延迟。
     */
    private fun pump(): Long {
        if (closed.get() || !::framebuffer.isInitialized) return IDLE_POLL_MS
        synchronized(lock) {
            val t = nowMs()
            val full = fullPending
            val wait = if (full) 0L else pacer.waitMs(t, minFrameIntervalMs, paused)
            if (wait > 0) return wait
            val now = System.nanoTime()
            if (pacer.inFlight && pendingQuality != null) {
                // 等着换档：不补发增量请求（它的回答可能晚到），改用探测拿一个干净的同步点
                if (probeSentAt == 0L) {
                    lastProbe = now
                    probeSentAt = now
                    syncProbe = true
                    send(RfbMessages.updateRequest(false, 0, 0, 1, 1))
                }
                return PROBE_WAIT_MS
            }
            if (!full && probeSentAt == 0L && now - lastProbe > 2_000_000_000L) {
                lastProbe = now
                probeSentAt = now
                send(RfbMessages.updateRequest(false, 0, 0, 1, 1))
            }
            val fb = framebuffer
            send(RfbMessages.updateRequest(!full, 0, 0, fb.width, fb.height))
            fullPending = false
            pacer.onSent(t)
            return pacer.waitMs(t, minFrameIntervalMs, paused).coerceAtLeast(1)
        }
    }

    /** 让发送线程马上重新算一次该不该发请求。 */
    private fun wake() {
        if (!closed.get()) sendQueue.offer(WAKE)
    }

    /**
     * 探测：最近 1.5 秒没收到任何消息、也没有在途的探测时，发一个 1×1 的非增量请求（服务端必定立即回）。
     * 静止画面下增量请求不会有回音，靠它测 RTT、让看门狗知道链路还活着。任何线程都能调。
     */
    fun probe() {
        if (closed.get() || !::framebuffer.isInitialized) return
        synchronized(lock) {
            if (probeSentAt != 0L) return
            val now = System.nanoTime()
            if (now - lastMessageAt < 1_500_000_000L) return
            lastProbe = now
            probeSentAt = now
            send(RfbMessages.updateRequest(false, 0, 0, 1, 1))
        }
    }

    /** 在线换档：在下一次请求画面之前生效（不重连）。 */
    fun setQuality(q: RfbQuality) {
        pendingQuality = q
        wake()
    }

    private var lastProbe = 0L

    private fun colourMap() {
        input.skip(1)
        val first = input.readU16()
        val n = input.readU16()
        val map = decoders.colourMap?.copyOf(maxOf(first + n, decoders.colourMap?.size ?: 0)) ?: IntArray(first + n)
        for (i in 0 until n) {
            val r = input.readU16() ushr 8
            val g = input.readU16() ushr 8
            val b = input.readU16() ushr 8
            map[first + i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        decoders.colourMap = map
    }

    // ---- 发送 ----

    private fun startSender() {
        if (sender != null) return
        sender = Thread({
            try {
                var wait = 0L
                while (!closed.get()) {
                    // 有东西要发、被叫醒、或到了该要画面的时候
                    val first = sendQueue.poll(wait.coerceIn(1, IDLE_POLL_MS), TimeUnit.MILLISECONDS)
                    var wrote = first != null && write(first)
                    wait = pump()
                    // 把已经排着的（含刚排进去的请求）一起写出去，再 flush 一次
                    while (true) wrote = write(sendQueue.poll() ?: break) || wrote
                    if (wrote) output.flush()
                }
            } catch (_: IOException) {
                close()
            } catch (_: InterruptedException) {
            }
        }, "rfb-send").apply { isDaemon = true; start() }
    }

    private fun write(b: ByteArray): Boolean {
        if (b.isEmpty()) return false
        output.write(b)
        return true
    }

    private fun flushQueue() {
        while (true) write(sendQueue.poll() ?: break)
        output.flush()
    }

    /** 输入：记下时间（发送线程据此补发请求），和报文一起在锁里排队，保证请求排在输入之后。 */
    private fun sendInput(bytes: ByteArray) {
        synchronized(lock) {
            pacer.onInput(nowMs())
            send(bytes)
        }
    }

    private fun send(bytes: ByteArray) {
        if (!closed.get()) sendQueue.offer(bytes)
    }

    /** [buttons]：bit0 左、bit1 中、bit2 右、bit3/4 滚轮上/下、bit5/6 横向滚轮左/右。 */
    fun pointer(x: Int, y: Int, buttons: Int) {
        if (!::framebuffer.isInitialized) return
        if (buttons and 0x7 != lastButtons and 0x7 && buttons and 0x7 != 0) inputAt = System.nanoTime()
        lastButtons = buttons
        val fb = framebuffer
        sendInput(RfbMessages.pointer(x.coerceIn(0, fb.width - 1), y.coerceIn(0, fb.height - 1), buttons))
    }

    @Volatile private var lastButtons = 0

    /**
     * 滚轮 [count] 格：每格是按钮 [bit]（bit3/4 上/下、bit5/6 左/右）按下 + 抬起两条 PointerEvent。
     * 整批拼成一块一次写出：macOS 屏幕共享一格只滚 1 像素，跟手滑动一批常有几十上百格，逐条入队会拆成上百次小写。
     */
    fun wheel(x: Int, y: Int, bit: Int, count: Int) {
        if (!::framebuffer.isInitialized || count <= 0) return
        lastButtons = 0
        val fb = framebuffer
        sendInput(RfbMessages.wheel(x.coerceIn(0, fb.width - 1), y.coerceIn(0, fb.height - 1), bit, count))
    }

    fun key(keysym: Int, down: Boolean) {
        if (down && !Keysym.isModifier(keysym)) inputAt = System.nanoTime()
        sendInput(RfbMessages.key(if (appleServer) appleKeysym(keysym) else keysym, down))
    }

    /** 握手完成且对方是 macOS 屏幕共享（见 [RfbServerInfo.apple]）。 */
    val appleServer: Boolean get() = ::info.isInitialized && info.apple

    /** 服务端能不能用标准 RFB 剪贴板（ClientCutText / ServerCutText）。macOS 屏幕共享不能。 */
    val clipboardSupported: Boolean get() = !appleServer

    /**
     * 本地剪贴板 → 远端。标准 RFB 只能传 Latin-1，超出的字符会被替换成「?」。
     * macOS 屏幕共享收到 ClientCutText 会把 Mac 的剪贴板清空（实测），所以对它什么都不发。
     */
    fun clipboard(text: String) {
        if (clipboardSupported) send(RfbMessages.cutText(text))
    }

    /** 请求整屏重发（画面花了 / 切回前台时用）。 */
    fun refresh() {
        if (!::framebuffer.isInitialized) return
        val fb = framebuffer
        synchronized(lock) {
            send(RfbMessages.updateRequest(false, 0, 0, fb.width, fb.height))
            pacer.onSent(nowMs())
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        sender?.interrupt()
        runCatching { if (::socket.isInitialized) socket.close() }
        decoders.close()
    }

    companion object {
        private val WAKE = ByteArray(0)
        private val PROBE_RECT = Rect(0, 0, 1, 1)
        private const val IDLE_POLL_MS = 500L
        private const val PROBE_WAIT_MS = 50L

        private fun nowMs() = System.nanoTime() / 1_000_000

        /** 安全类型的选择顺序：免认证 > ARD（配了用户名）> VeNCrypt（有能用的子类型）> VNC 密码 > Tight > ARD（没配用户名，现场问）。 */
        fun chooseSecurity(offered: List<Int>, hasUsername: Boolean): Int? {
            val order = buildList {
                add(SecurityType.NONE)
                if (hasUsername) add(SecurityType.ARD)
                add(SecurityType.VENCRYPT)
                add(SecurityType.VNC_AUTH)
                add(SecurityType.TIGHT)
                if (!hasUsername) add(SecurityType.ARD)
            }
            return order.firstOrNull { it in offered }
        }

        /** VeNCrypt 子类型：只有 X509*（自签名证书走指纹确认）；Plain 仅在 SSH 隧道里允许。匿名 TLS（257–259）Android 不支持。 */
        fun chooseVeNCrypt(offered: List<Int>, tunnelled: Boolean, hasUsername: Boolean): Int? {
            val order = buildList {
                add(VeNCryptSubtype.X509_VNC)
                if (hasUsername) add(VeNCryptSubtype.X509_PLAIN)
                add(VeNCryptSubtype.X509_NONE)
                if (!hasUsername) add(VeNCryptSubtype.X509_PLAIN)
                if (tunnelled) add(VeNCryptSubtype.PLAIN)
            }
            return order.firstOrNull { it in offered }
        }

        /**
         * macOS 屏幕共享的修饰键：`Alt_*` 与 `Super_*` 都是 Command，`Meta_*` 是 Option（真机实测：Meta+← 按词左移，Alt+← 到行首）。
         * 本机的 Alt 对应 Mac 键盘上的 Option，所以 Alt 改发 Meta；Win/Super 保持（= Command）。
         */
        fun appleKeysym(keysym: Int): Int = when (keysym) {
            Keysym.ALT_L -> Keysym.META_L
            Keysym.ALT_R -> Keysym.META_R
            else -> keysym
        }

        fun formatFor(q: RfbQuality): PixelFormat = if (q == RfbQuality.Low) PixelFormat.RGB565 else PixelFormat.ARGB32

        /** 按画质给出的编码列表（顺序即偏好）。 */
        fun encodingsFor(q: RfbQuality): IntArray {
            val list = mutableListOf(Encoding.COPY_RECT)
            when (q) {
                RfbQuality.Lossless -> list += listOf(Encoding.ZRLE, Encoding.TIGHT, Encoding.HEXTILE)
                else -> list += listOf(Encoding.TIGHT, Encoding.ZRLE, Encoding.HEXTILE)
            }
            list += listOf(Encoding.RRE, Encoding.RAW)
            list += listOf(Encoding.CURSOR, Encoding.DESKTOP_SIZE, Encoding.EXTENDED_DESKTOP_SIZE, Encoding.LAST_RECT)
            val jpeg = when (q) {
                RfbQuality.Lossless -> null
                RfbQuality.High -> 8
                RfbQuality.Medium -> 6
                RfbQuality.Low -> 3
            }
            if (jpeg != null) list += Encoding.JPEG_QUALITY_0 + jpeg
            list += Encoding.COMPRESS_LEVEL_0 + if (q == RfbQuality.Low) 9 else 6
            return list.toIntArray()
        }
    }
}

/** 客户端→服务端消息的构造（RFC 6143 §7.5），单独拿出来便于单测逐字节核对。 */
object RfbMessages {
    fun setPixelFormat(f: PixelFormat): ByteArray = RfbMessage(20).u8(0).pad(3).also { f.write(it) }.toByteArray()

    fun setEncodings(encodings: IntArray): ByteArray {
        val m = RfbMessage(4 + 4 * encodings.size).u8(2).pad(1).u16(encodings.size)
        encodings.forEach { m.s32(it) }
        return m.toByteArray()
    }

    fun updateRequest(incremental: Boolean, x: Int, y: Int, w: Int, h: Int): ByteArray =
        RfbMessage(10).u8(3).u8(if (incremental) 1 else 0).u16(x).u16(y).u16(w).u16(h).toByteArray()

    fun key(keysym: Int, down: Boolean): ByteArray = RfbMessage(8).u8(4).u8(if (down) 1 else 0).pad(2).s32(keysym).toByteArray()

    fun pointer(x: Int, y: Int, buttons: Int): ByteArray = RfbMessage(6).u8(5).u8(buttons).u16(x).u16(y).toByteArray()

    /** [count] 格滚轮：按钮 [bit] 按下、抬起交替的 2 × [count] 条 PointerEvent，首尾相接。 */
    fun wheel(x: Int, y: Int, bit: Int, count: Int): ByteArray {
        val down = pointer(x, y, bit)
        val up = pointer(x, y, 0)
        val out = ByteArray(count * 12)
        for (i in 0 until count) {
            System.arraycopy(down, 0, out, i * 12, 6)
            System.arraycopy(up, 0, out, i * 12 + 6, 6)
        }
        return out
    }

    fun cutText(text: String): ByteArray {
        val latin = text.replace("\r\n", "\n").map { if (it.code in 0..255) it.code.toByte() else '?'.code.toByte() }.toByteArray()
        return RfbMessage(8 + latin.size).u8(6).pad(3).s32(latin.size).bytes(latin).toByteArray()
    }
}
