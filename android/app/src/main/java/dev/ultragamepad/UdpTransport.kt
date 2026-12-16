package dev.ultragamepad

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.random.Random

class UdpTransport(context: Context) {

    data class DiscoveredServer(val host: String, val port: Int, val name: String)

    private class SharedState {
        var buttons: Int = 0
        var lt: Int = 0
        var rt: Int = 0
        var lx: Int = 0
        var ly: Int = 0
        var rx: Int = 0
        var ry: Int = 0
        var dirty: Boolean = false
        var edgeChanged: Boolean = false
    }

    private val appContext = context.applicationContext
    private val stateLock = Any()
    private val shared = SharedState()

    @Volatile
    private var currentRunning: AtomicBoolean? = null
    @Volatile
    private var senderThread: Thread? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun discoverServers(
        port: Int = Protocol.DEFAULT_PORT,
        timeoutMs: Long = 1200L,
        onFound: (DiscoveredServer) -> Unit,
        onFinished: () -> Unit = {},
    ) {
        Thread({
            val nonce = Random.nextInt(1, 0xFFFF)
            val reqBuf = ByteArray(4)
            Protocol.encodeDiscoverReq(nonce, reqBuf)
            val recvBuf = ByteArray(64)
            val seen = HashSet<String>()

            try {
                DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 150
                }.use { sock ->
                    val targets = collectBroadcastAddresses()

                    fun sendProbe(s: DatagramSocket) {
                        for (addr in targets) {
                            try {
                                s.send(DatagramPacket(reqBuf, reqBuf.size, addr, port))
                            } catch (_: Exception) {
                            }
                        }
                    }

                    sendProbe(sock)
                    val start = SystemClock.elapsedRealtime()
                    var retried = false
                    val packet = DatagramPacket(recvBuf, recvBuf.size)

                    while (SystemClock.elapsedRealtime() - start < timeoutMs) {
                        if (!retried && SystemClock.elapsedRealtime() - start >= 180L) {
                            retried = true
                            sendProbe(sock)
                        }
                        try {
                            packet.length = recvBuf.size
                            sock.receive(packet)
                            val ack = Protocol.decodeDiscoverAck(packet.data, packet.length)
                            if (ack != null && ack.nonce == nonce) {
                                val host = packet.address.hostAddress ?: continue
                                if (seen.add(host)) {
                                    onFound(DiscoveredServer(host, port, ack.name))
                                }
                            }
                        } catch (_: SocketTimeoutException) {
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                onFinished()
            }
        }, "UltraGamepad-Discovery").start()
    }

    fun connect(
        host: String,
        port: Int,
        onRttMs: (Int) -> Unit,
        onError: (String) -> Unit = {},
    ) {
        disconnect()
        acquireWifiLock()

        synchronized(stateLock) {
            shared.buttons = 0
            shared.lt = 0
            shared.rt = 0
            shared.lx = 0
            shared.ly = 0
            shared.rx = 0
            shared.ry = 0
            shared.dirty = true
            shared.edgeChanged = false
        }

        val sessionRunning = AtomicBoolean(true)
        currentRunning = sessionRunning

        val sender = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var socket: DatagramSocket? = null
            try {
                val targetAddr = InetAddress.getByName(host)
                val sock = DatagramSocket().apply {
                    soTimeout = 250
                    try {
                        trafficClass = 0xB8 // DSCP EF (Expedited Forwarding -> WMM AC_VO)
                    } catch (_: Exception) {
                    }
                }
                socket = sock
                startReceiver(sock, sessionRunning, onRttMs)

                val inputBuf = ByteArray(Protocol.INPUT_PACKET_LEN)
                val inputPacket = DatagramPacket(inputBuf, inputBuf.size, targetAddr, port)
                val pingBuf = ByteArray(6)
                val pingPacket = DatagramPacket(pingBuf, pingBuf.size, targetAddr, port)
                val discBuf = ByteArray(2)
                Protocol.encodeDisconnect(discBuf)
                val discPacket = DatagramPacket(discBuf, discBuf.size, targetAddr, port)

                val heartbeatNs = 50_000_000L
                val edgeRepeatDelayNs = 2_000_000L
                val pingIntervalNs = 1_000_000_000L

                val initNs = System.nanoTime()
                var seq = 0
                var lastSendNs = initNs - heartbeatNs
                var lastPingNs = initNs - pingIntervalNs
                var pendingEdgeRepeatNs = 0L

                var buttons: Int
                var lt: Int
                var rt: Int
                var lx: Int
                var ly: Int
                var rx: Int
                var ry: Int
                var dirty: Boolean
                var edgeChanged: Boolean

                while (sessionRunning.get()) {
                    synchronized(stateLock) {
                        buttons = shared.buttons
                        lt = shared.lt
                        rt = shared.rt
                        lx = shared.lx
                        ly = shared.ly
                        rx = shared.rx
                        ry = shared.ry
                        dirty = shared.dirty
                        edgeChanged = shared.edgeChanged
                        shared.dirty = false
                        shared.edgeChanged = false
                    }

                    val now = System.nanoTime()
                    val dueEdge = pendingEdgeRepeatNs != 0L && now >= pendingEdgeRepeatNs
                    val dueHeartbeat = now - lastSendNs >= heartbeatNs

                    if (dirty || dueEdge || dueHeartbeat) {
                        Protocol.encodeInputState(seq, buttons, lt, rt, lx, ly, rx, ry, inputBuf)
                        seq = (seq + 1) and 0xFFFF
                        try {
                            sock.send(inputPacket)
                        } catch (_: Exception) {
                        }
                        lastSendNs = now
                        if (edgeChanged) {
                            pendingEdgeRepeatNs = now + edgeRepeatDelayNs
                        } else if (dueEdge) {
                            pendingEdgeRepeatNs = 0L
                        }
                    }

                    if (now - lastPingNs >= pingIntervalNs) {
                        val ts = SystemClock.elapsedRealtime() and 0xFFFF_FFFFL
                        Protocol.encodePing(ts, pingBuf)
                        try {
                            sock.send(pingPacket)
                        } catch (_: Exception) {
                        }
                        lastPingNs = now
                    }

                    var nextDeadline = lastSendNs + heartbeatNs
                    val pingDeadline = lastPingNs + pingIntervalNs
                    if (pingDeadline < nextDeadline) nextDeadline = pingDeadline
                    if (pendingEdgeRepeatNs != 0L && pendingEdgeRepeatNs < nextDeadline) {
                        nextDeadline = pendingEdgeRepeatNs
                    }

                    val waitNs = nextDeadline - System.nanoTime()
                    if (waitNs > 0L && sessionRunning.get()) {
                        LockSupport.parkNanos(waitNs)
                    }
                }

                // Clean disconnect: send twice with 2 ms spacing to minimize loss risk
                try {
                    sock.send(discPacket)
                    Thread.sleep(2L)
                    sock.send(discPacket)
                } catch (_: Exception) {
                }
            } catch (e: Exception) {
                if (sessionRunning.get()) {
                    onError(e.message ?: "Помилка підключення до $host:$port")
                }
            } finally {
                sessionRunning.set(false)
                socket?.close()
            }
        }, "UltraGamepad-Sender")

        senderThread = sender
        sender.start()
    }

    private fun startReceiver(
        socket: DatagramSocket,
        sessionRunning: AtomicBoolean,
        onRttMs: (Int) -> Unit,
    ) {
        val receiver = Thread({
            val recvBuf = ByteArray(32)
            val packet = DatagramPacket(recvBuf, recvBuf.size)
            while (sessionRunning.get() && !socket.isClosed) {
                try {
                    packet.length = recvBuf.size
                    socket.receive(packet)
                    val echoedTs = Protocol.decodePong(packet.data, packet.length)
                    if (echoedTs != null) {
                        val nowMs = SystemClock.elapsedRealtime() and 0xFFFF_FFFFL
                        val rtt = ((nowMs - echoedTs) and 0xFFFF_FFFFL).toInt()
                        if (rtt in 0..9999) {
                            onRttMs(rtt)
                        }
                    }
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    if (!sessionRunning.get()) break
                }
            }
        }, "UltraGamepad-Receiver")
        receiver.start()
    }

    fun updateState(
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) {
        val changed: Boolean
        synchronized(stateLock) {
            val edge = buttons != shared.buttons || lt != shared.lt || rt != shared.rt
            changed = edge || lx != shared.lx || ly != shared.ly || rx != shared.rx || ry != shared.ry
            if (changed) {
                shared.buttons = buttons
                shared.lt = lt
                shared.rt = rt
                shared.lx = lx
                shared.ly = ly
                shared.rx = rx
                shared.ry = ry
                shared.dirty = true
                if (edge) shared.edgeChanged = true
            }
        }
        if (changed) {
            LockSupport.unpark(senderThread)
        }
    }

    fun disconnect() {
        currentRunning?.set(false)
        currentRunning = null
        LockSupport.unpark(senderThread)
        senderThread = null
        releaseWifiLock()
    }

    private fun acquireWifiLock() {
        releaseWifiLock()
        try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            @Suppress("DEPRECATION")
            val lock = wm.createWifiLock(mode, "UltraGamepad:LowLatency")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        try {
            result.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result.toList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifAddr in iface.interfaceAddresses) {
                    val bcast = ifAddr.broadcast
                    if (bcast != null) result.add(bcast)
                }
            }
        } catch (_: Exception) {
        }
        return result.toList()
    }
}
