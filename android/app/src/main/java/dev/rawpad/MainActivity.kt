package dev.rawpad

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var haptics: HapticEngine
    private lateinit var transport: UdpTransport
    private lateinit var gamepadView: GamepadView
    private lateinit var connectOverlay: ScrollView
    private lateinit var serverListContainer: LinearLayout
    private lateinit var discoveryStatus: TextView
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var hapticsCheck: CheckBox

    private var isPlaying = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        haptics = HapticEngine(this)
        transport = UdpTransport(this)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedIp = prefs.getString(KEY_LAST_IP, "") ?: ""
        val savedPort = prefs.getInt(KEY_LAST_PORT, Protocol.DEFAULT_PORT)
        val savedHaptics = prefs.getBoolean(KEY_HAPTICS, true)
        haptics.enabled = savedHaptics

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B0D10"))
        }

        gamepadView = GamepadView(this, haptics, transport).apply {
            visibility = View.GONE
            onExitRequested = { returnToConnectOverlay() }
        }
        root.addView(
            gamepadView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        connectOverlay = buildConnectOverlay(savedIp, savedPort, savedHaptics)
        root.addView(
            connectOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(root)
        applyImmersiveMode()
        startDiscovery()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    override fun onPause() {
        super.onPause()
        if (isPlaying) {
            returnToConnectOverlay()
        } else {
            transport.disconnect()
        }
    }

    private fun buildConnectOverlay(
        savedIp: String,
        savedPort: Int,
        savedHaptics: Boolean,
    ): ScrollView {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            setBackgroundColor(Color.parseColor("#161B22"))
        }

        val title = TextView(this).apply {
            text = "RawPad"
            textSize = 22f
            setTextColor(Color.WHITE)
        }
        card.addView(title)

        discoveryStatus = TextView(this).apply {
            text = "Searching for PCs on LAN…"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(8), 0, dp(8))
        }
        card.addView(discoveryStatus)

        serverListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        card.addView(serverListContainer)

        val scanBtn = Button(this).apply {
            text = "Refresh LAN Scan"
            setOnClickListener { startDiscovery() }
        }
        card.addView(scanBtn)

        val manualRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(8))
        }

        ipInput = EditText(this).apply {
            hint = "Server IP (e.g. 192.168.1.50)"
            setText(savedIp)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 3f)
        }
        manualRow.addView(ipInput)

        portInput = EditText(this).apply {
            hint = "Port"
            setText(savedPort.toString())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            inputType = InputType.TYPE_CLASS_NUMBER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        manualRow.addView(portInput)
        card.addView(manualRow)

        hapticsCheck = CheckBox(this).apply {
            text = "Haptic feedback (eyes-free play)"
            isChecked = savedHaptics
            setTextColor(Color.parseColor("#E2E8F0"))
            setOnCheckedChangeListener { _, isChecked ->
                haptics.enabled = isChecked
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_HAPTICS, isChecked)
                    .apply()
            }
        }
        card.addView(hapticsCheck)

        val connectBtn = Button(this).apply {
            text = "Connect"
            setOnClickListener {
                val host = ipInput.text.toString().trim()
                val port = portInput.text.toString().trim().toIntOrNull() ?: Protocol.DEFAULT_PORT
                if (host.isEmpty() || port !in 1..65535) {
                    discoveryStatus.text = "Enter a valid IP and port (1..65535)"
                } else {
                    connectToServer(host, port)
                }
            }
        }
        card.addView(connectBtn)

        val wrapper = FrameLayout(this).apply {
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        wrapper.addView(
            card,
            FrameLayout.LayoutParams(
                dp(520),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        return ScrollView(this).apply {
            isFillViewport = true
            addView(wrapper)
        }
    }

    private fun startDiscovery() {
        serverListContainer.removeAllViews()
        val port = portInput.text.toString().trim().toIntOrNull() ?: Protocol.DEFAULT_PORT
        discoveryStatus.text = "Scanning LAN / USB on port $port…"
        var foundCount = 0

        transport.discoverServers(
            port = port,
            timeoutMs = 1200L,
            onFound = { server ->
                runOnUiThread {
                    foundCount++
                    discoveryStatus.text = "Found PCs: $foundCount (tap to connect)"
                    val btn = Button(this).apply {
                        text = "${server.name}  (${server.host}:${server.port})"
                        setOnClickListener { connectToServer(server.host, server.port) }
                    }
                    serverListContainer.addView(btn)
                }
            },
            onFinished = {
                runOnUiThread {
                    if (foundCount == 0) {
                        discoveryStatus.text =
                            "No PC found — check server / Wi-Fi / USB or enter IP manually"
                    }
                }
            },
        )
    }

    private fun connectToServer(host: String, port: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_IP, host)
            .putInt(KEY_LAST_PORT, port)
            .apply()

        ipInput.setText(host)
        portInput.setText(port.toString())

        gamepadView.resetInput()
        gamepadView.setConnectionInfo(host)
        connectOverlay.visibility = View.GONE
        gamepadView.visibility = View.VISIBLE
        isPlaying = true
        applyImmersiveMode()

        transport.connect(
            host = host,
            port = port,
            onRttMs = { rttMs -> gamepadView.updateRtt(rttMs) },
            onError = { msg ->
                runOnUiThread {
                    if (isPlaying) {
                        returnToConnectOverlay()
                        discoveryStatus.text = "Connection error: $msg"
                    }
                }
            },
        )
    }

    private fun returnToConnectOverlay() {
        isPlaying = false
        transport.disconnect()
        gamepadView.resetInput()
        gamepadView.visibility = View.GONE
        connectOverlay.visibility = View.VISIBLE
    }

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    companion object {
        private const val PREFS_NAME = "rawpad_prefs"
        private const val KEY_LAST_IP = "last_ip"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_HAPTICS = "haptics_enabled"
    }
}
