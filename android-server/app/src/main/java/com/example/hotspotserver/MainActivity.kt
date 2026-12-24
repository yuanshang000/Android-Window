package com.example.hotspotserver

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import com.example.hotspotserver.databinding.ActivityMainBinding
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.Socket
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private const val FRAME_JSON = 1
private const val FRAME_FILE_BYTES = 2
private const val DISCOVERY_PORT = 5051
private const val DISCOVERY_REQUEST_TYPE = "discover_hotspot_transfer"
private const val DISCOVERY_RESPONSE_TYPE = "discover_hotspot_transfer_response"
private const val DISCOVERY_BROADCAST_INTERVAL_MS = 1000L
private const val PREFS_NAME = "hotspot_transfer"
private const val PREF_RECEIVE_TREE_URI = "receive_tree_uri"
private const val PREF_SERVER_PORT = "server_port"
private const val PREF_CLIENT_IP = "client_ip"
private const val PREF_CLIENT_PORT = "client_port"
private const val PREF_AUTO_CONNECT = "auto_connect"
private const val PROGRESS_UI_INTERVAL_MS = 120L

private enum class TransferMode {
    PC_PHONE,
    PHONE_PHONE,
}

private enum class PhoneRole {
    SERVER,
    CLIENT,
}

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var discoveryJob: Job? = null
    private var discoveryBroadcastJob: Job? = null
    private var discoverySocket: DatagramSocket? = null
    private var session: ClientSession? = null
    private var incomingFileState: IncomingFileState? = null
    private var receiveTreeUri: Uri? = null
    private var isQrVisible: Boolean = false
    private var transferMode: TransferMode = TransferMode.PC_PHONE
    private var phoneRole: PhoneRole = PhoneRole.SERVER
    private var clientAutoConnectEnabled: Boolean = true
    private var clientAutoConnectJob: Job? = null
    private var clientDiscoveryInProgress: Boolean = false
    private var manualClientSearchUntilConnected: Boolean = false
    private var logAutoScrollEnabled: Boolean = false
    private var lastProgressUiAt: Long = 0L

    private val sharedPrefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val pickFileLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                sendFile(uri)
            }
        }

    private val pickReceiveFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri == null) {
                return@registerForActivityResult
            }
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                receiveTreeUri = uri
                sharedPrefs.edit().putString(PREF_RECEIVE_TREE_URI, uri.toString()).apply()
                updateReceiveFolderInfo()
                appendLog("已设置自定义接收目录")
                appendLog("目录路径: ${readablePathFromTreeUri(uri)}")
            } catch (permissionError: Exception) {
                appendLog("设置接收目录失败: ${permissionError.message}")
            }
        }

    private val scanQrLauncher =
        registerForActivityResult(ScanContract()) { result ->
            val content = result.contents?.trim().orEmpty()
            if (content.isEmpty()) {
                appendLog("扫码已取消")
                return@registerForActivityResult
            }

            val endpoint = parseQrPayload(content)
            if (endpoint == null) {
                appendLog("二维码内容无法解析")
                return@registerForActivityResult
            }

            binding.serverIpEditText.setText(endpoint.first)
            binding.serverPortEditText.setText(endpoint.second.toString())
            appendLog("扫码识别成功: ${endpoint.first}:${endpoint.second}")
            connectToRemoteServer(endpoint.first, endpoint.second, showError = true)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        receiveTreeUri = sharedPrefs.getString(PREF_RECEIVE_TREE_URI, null)?.let { Uri.parse(it) }
        binding.portEditText.setText(sharedPrefs.getString(PREF_SERVER_PORT, "5050"))
        binding.serverIpEditText.setText(sharedPrefs.getString(PREF_CLIENT_IP, "192.168.43.1"))
        binding.serverPortEditText.setText(sharedPrefs.getString(PREF_CLIENT_PORT, "5050"))
        clientAutoConnectEnabled = sharedPrefs.getBoolean(PREF_AUTO_CONNECT, true)
        binding.clientAutoConnectSwitch.isChecked = clientAutoConnectEnabled
        setTransferProgress(false)

        binding.startButton.setOnClickListener { startServer() }
        binding.stopButton.setOnClickListener { stopServer() }
        binding.pickFileButton.setOnClickListener { pickFileLauncher.launch("*/*") }
        binding.sendMessageButton.setOnClickListener { sendTextMessage() }
        binding.sendClipboardButton.setOnClickListener { sendClipboard() }
        binding.clientConnectButton.setOnClickListener { connectFromInput(showError = true) }
        binding.clientDisconnectButton.setOnClickListener { disconnectClientModeConnection(force = true) }
        binding.clientOneClickButton.setOnClickListener { oneClickConnectClientMode() }
        binding.clientScanQrButton.setOnClickListener { startQrScan() }
        binding.clientAutoConnectSwitch.setOnCheckedChangeListener { _, checked ->
            clientAutoConnectEnabled = checked
            if (!checked) {
                manualClientSearchUntilConnected = false
            }
            sharedPrefs.edit().putBoolean(PREF_AUTO_CONNECT, checked).apply()
            appendLog(if (checked) "自动连接已开启" else "自动连接已关闭")
        }
        binding.chooseReceiveFolderButton.setOnClickListener {
            pickReceiveFolderLauncher.launch(receiveTreeUri)
        }
        binding.openDownloadFolderButton.setOnClickListener {
            openDownloadFolder()
        }
        binding.showQrButton.setOnClickListener {
            showConnectionQr()
        }
        binding.clearLogButton.setOnClickListener {
            clearLog()
        }
        binding.transferModeGroup.setOnCheckedChangeListener { _, _ ->
            transferMode = if (binding.modePhonePhoneRadio.isChecked) {
                TransferMode.PHONE_PHONE
            } else {
                TransferMode.PC_PHONE
            }
            applyModeUi()
        }
        binding.phoneRoleGroup.setOnCheckedChangeListener { _, _ ->
            phoneRole = if (binding.roleClientRadio.isChecked) {
                PhoneRole.CLIENT
            } else {
                PhoneRole.SERVER
            }
            applyModeUi()
        }
        setupLogScrollPriority()
        applyModeUi()
        startClientAutoConnectTicker()

        updateNetworkInfo()
        updateReceiveFolderInfo()
        hideConnectionQr(logMessage = false)
        appendLog("准备就绪")
        appendLog("默认接收目录: ${defaultReceiveDirPath()}")
        ensureStartAtTop()
    }

    private fun ensureStartAtTop() {
        binding.mainScrollView.post {
            binding.mainScrollView.fullScroll(View.FOCUS_UP)
            binding.mainScrollView.scrollTo(0, 0)
        }
        binding.mainScrollView.postDelayed({
            binding.mainScrollView.fullScroll(View.FOCUS_UP)
            binding.mainScrollView.scrollTo(0, 0)
            logAutoScrollEnabled = true
        }, 120)
    }

    override fun onDestroy() {
        stopServer()
        clientAutoConnectJob?.cancel()
        clientAutoConnectJob = null
        activityScope.cancel()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        Toast.makeText(this, getString(R.string.single_instance_hint), Toast.LENGTH_SHORT).show()
    }

    private fun setStatus(text: String) {
        binding.statusTextView.text = text
        val backgroundRes: Int
        val textColor: Int
        when {
            text.contains("出错") || text.contains("失败") -> {
                backgroundRes = R.drawable.bg_chip_error
                textColor = getColor(R.color.danger)
            }

            text.contains("已连接") -> {
                backgroundRes = R.drawable.bg_chip_success
                textColor = getColor(R.color.success)
            }

            text.contains("监听中") || text.contains("启动中") -> {
                backgroundRes = R.drawable.bg_chip_warning
                textColor = getColor(R.color.warning)
            }

            else -> {
                backgroundRes = R.drawable.bg_chip
                textColor = getColor(R.color.chip_idle_text)
            }
        }
        binding.statusTextView.setBackgroundResource(backgroundRes)
        binding.statusTextView.setTextColor(textColor)
    }

    private fun setTransferProgress(visible: Boolean, percent: Int = 0, label: String = "") {
        if (!visible) {
            binding.progressBar.visibility = View.INVISIBLE
            binding.progressTextView.visibility = View.INVISIBLE
            binding.progressBar.progress = 0
            binding.progressTextView.text = "空闲"
            return
        }
        val clamped = percent.coerceIn(0, 100)
        binding.progressBar.visibility = View.VISIBLE
        binding.progressTextView.visibility = View.VISIBLE
        binding.progressBar.progress = clamped
        binding.progressTextView.text = if (label.isBlank()) "$clamped%" else "$clamped% · $label"
    }

    private fun isServerModeActive(): Boolean {
        return transferMode == TransferMode.PC_PHONE || phoneRole == PhoneRole.SERVER
    }

    private fun isClientModeActive(): Boolean {
        return transferMode == TransferMode.PHONE_PHONE && phoneRole == PhoneRole.CLIENT
    }

    private fun applyModeUi() {
        val serverMode = isServerModeActive()

        binding.phoneRoleContainer.visibility = if (transferMode == TransferMode.PHONE_PHONE) View.VISIBLE else View.GONE
        binding.serverPanel.visibility = if (serverMode) View.VISIBLE else View.GONE
        binding.clientPanel.visibility = if (serverMode) View.GONE else View.VISIBLE

        if (serverMode) {
            disconnectClientModeConnection(force = true)
            manualClientSearchUntilConnected = false
            setStatus(
                if (session != null) {
                    "状态: 已连接"
                } else if (acceptJob != null) {
                    "状态: 监听中"
                } else {
                    "状态: 未启动"
                },
            )
        } else {
            if (acceptJob != null) {
                stopServer()
            }
            hideConnectionQr(logMessage = false)
            setStatus(if (session != null) "状态: 客户端已连接" else "状态: 客户端未连接")
        }

        updateClientConnectionUi()
    }

    private fun updateClientConnectionUi() {
        val connected = isClientModeActive() && session != null
        binding.clientConnectButton.isEnabled = isClientModeActive() && !connected
        binding.clientDisconnectButton.isEnabled = connected
        binding.clientOneClickButton.isEnabled = isClientModeActive() && !connected
        binding.clientScanQrButton.isEnabled = isClientModeActive() && !connected
        binding.clientAutoConnectSwitch.isEnabled = isClientModeActive()
    }

    private fun startClientAutoConnectTicker() {
        clientAutoConnectJob?.cancel()
        clientAutoConnectJob = activityScope.launch(Dispatchers.IO) {
            while (true) {
                delay(2500)
                val shouldSearch = (clientAutoConnectEnabled || manualClientSearchUntilConnected)
                if (!shouldSearch || !isClientModeActive() || session != null || clientDiscoveryInProgress) {
                    continue
                }
                discoverAndConnectClientMode(manualTrigger = false)
            }
        }
    }

    private fun oneClickConnectClientMode() {
        if (!isClientModeActive()) {
            appendLog("请先切换到 手机-手机 > 客户端")
            return
        }
        if (session != null) {
            appendLog("当前已连接")
            return
        }
        manualClientSearchUntilConnected = true
        appendLog("正在一键搜索手机服务…")
        discoverAndConnectClientMode(manualTrigger = true)
    }

    private fun discoverAndConnectClientMode(manualTrigger: Boolean) {
        if (clientDiscoveryInProgress || session != null || !isClientModeActive()) {
            return
        }

        clientDiscoveryInProgress = true
        activityScope.launch(Dispatchers.IO) {
            try {
                val endpoint = discoverServerEndpoint(timeoutMs = 2000)
                if (endpoint != null) {
                    withContext(Dispatchers.Main) {
                        binding.serverIpEditText.setText(endpoint.first)
                        binding.serverPortEditText.setText(endpoint.second.toString())
                        appendLog("发现服务端: ${endpoint.first}:${endpoint.second}")
                        connectToRemoteServer(endpoint.first, endpoint.second, showError = manualTrigger)
                    }
                } else if (manualTrigger) {
                    withContext(Dispatchers.Main) {
                        appendLog("未发现手机服务，继续自动搜索中")
                    }
                }
            } finally {
                clientDiscoveryInProgress = false
            }
        }
    }

    private fun discoverServerEndpoint(timeoutMs: Int): Pair<String, Int>? {
        val requestBytes = JSONObject()
            .put("type", DISCOVERY_REQUEST_TYPE)
            .put("client", "android")
            .put("ts", System.currentTimeMillis())
            .toString()
            .toByteArray(Charsets.UTF_8)

        val targets = getDiscoveryBroadcastTargets().ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }
        val deadline = System.currentTimeMillis() + timeoutMs

        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.broadcast = true
            try {
                socket.bind(InetSocketAddress(DISCOVERY_PORT))
            } catch (_: Exception) {
                socket.bind(InetSocketAddress(0))
            }

            while (System.currentTimeMillis() < deadline) {
                for (target in targets) {
                    try {
                        val packet = DatagramPacket(requestBytes, requestBytes.size, target, DISCOVERY_PORT)
                        socket.send(packet)
                    } catch (_: Exception) {
                    }
                }

                val waitUntil = minOf(deadline, System.currentTimeMillis() + 600)
                while (System.currentTimeMillis() < waitUntil) {
                    val timeout = (waitUntil - System.currentTimeMillis()).coerceAtLeast(50).toInt()
                    socket.soTimeout = timeout
                    val buffer = ByteArray(2048)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {
                        return null
                    }

                    val payloadText = packet.data.copyOfRange(0, packet.length).toString(Charsets.UTF_8)
                    val response = try {
                        JSONObject(payloadText)
                    } catch (_: Exception) {
                        continue
                    }

                    if (response.optString("type") != DISCOVERY_RESPONSE_TYPE) {
                        continue
                    }

                    val ip = response.optString("ip", packet.address?.hostAddress ?: "").trim()
                    val port = response.optInt("port", 0)
                    if (ip.isNotBlank() && port in 1..65535) {
                        return Pair(ip, port)
                    }
                }
            }
        }

        return null
    }

    private fun connectFromInput(showError: Boolean) {
        if (!isClientModeActive()) {
            appendLog("请先切换到 手机-手机 > 客户端")
            return
        }

        val ip = binding.serverIpEditText.text?.toString()?.trim().orEmpty()
        val port = binding.serverPortEditText.text?.toString()?.trim()?.toIntOrNull()
        if (ip.isBlank() || port == null || port !in 1..65535) {
            appendLog("客户端连接参数无效")
            return
        }

        sharedPrefs.edit()
            .putString(PREF_CLIENT_IP, ip)
            .putString(PREF_CLIENT_PORT, port.toString())
            .apply()
        connectToRemoteServer(ip, port, showError)
    }

    private fun connectToRemoteServer(ip: String, port: Int, showError: Boolean) {
        if (session != null) {
            return
        }

        activityScope.launch(Dispatchers.IO) {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(ip, port), 8000)
                withContext(Dispatchers.Main) {
                    attachClientSocket(socket)
                    appendLog("客户端已连接: $ip:$port")
                }
            } catch (error: Exception) {
                if (showError) {
                    withContext(Dispatchers.Main) {
                        appendLog("客户端连接失败: ${error.message}")
                    }
                }
            }
        }
    }

    private fun attachClientSocket(connectedSocket: Socket) {
        detachClient()

        val newSession = ClientSession(connectedSocket)
        session = newSession
        setSessionUiState(connected = true)
        updateClientConnectionUi()
        manualClientSearchUntilConnected = false
        setStatus("状态: 客户端已连接")

        activityScope.launch(Dispatchers.IO) {
            newSession.sendJson(
                JSONObject()
                    .put("type", "hello")
                    .put("role", "android_client")
                    .toString(),
            )
            readIncomingFrames(newSession)
        }
    }

    private fun disconnectClientModeConnection(force: Boolean = false) {
        if (!force && !isClientModeActive()) {
            return
        }

        if (!force && acceptJob != null) {
            return
        }

        if (acceptJob != null && force && !isClientModeActive()) {
            return
        }

        detachClient()
        if (isClientModeActive()) {
            setStatus("状态: 客户端未连接")
        }
        updateClientConnectionUi()
    }

    private fun startQrScan() {
        if (!isClientModeActive()) {
            appendLog("请先切换到 手机-手机 > 客户端")
            return
        }
        val options = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("将二维码放入取景框")
            .setOrientationLocked(false)
            .setBeepEnabled(false)
        scanQrLauncher.launch(options)
    }

    private fun parseQrPayload(rawText: String): Pair<String, Int>? {
        val text = rawText.trim()

        try {
            val obj = JSONObject(text)
            val ip = obj.optString("ip").trim()
            val port = obj.optInt("port", 0)
            if (ip.isNotBlank() && port in 1..65535) {
                return Pair(ip, port)
            }
        } catch (_: Exception) {
        }

        try {
            val parsed = Uri.parse(text)
            val ip = parsed.getQueryParameter("ip")?.trim().orEmpty()
            val port = parsed.getQueryParameter("port")?.trim()?.toIntOrNull() ?: 0
            if (ip.isNotBlank() && port in 1..65535) {
                return Pair(ip, port)
            }
        } catch (_: Exception) {
        }

        if (":" in text) {
            try {
                val split = text.split(":")
                val ip = split.dropLast(1).joinToString(":").trim()
                val port = split.last().trim().toInt()
                if (ip.isNotBlank() && port in 1..65535) {
                    return Pair(ip, port)
                }
            } catch (_: Exception) {
            }
        }

        return null
    }

    private fun startServer() {
        if (!isServerModeActive()) {
            appendLog("当前为客户端模式，无法启动服务端")
            return
        }
        if (acceptJob != null) {
            return
        }

        val portText = binding.portEditText.text?.toString()?.trim().orEmpty()
        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            appendLog("端口无效")
            return
        }

        sharedPrefs.edit().putString(PREF_SERVER_PORT, port.toString()).apply()

        val candidates = findDeviceIpv4Candidates()
        if (!hasUsableLanCandidate(candidates)) {
            appendLog("未检测到可用局域网，请先开启热点或连接同一 Wi-Fi")
            showNetworkSetupDialog()
            return
        }

        setRunningUiState(running = true)
        setStatus("状态: 启动中")

        acceptJob = activityScope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket(port)

                withContext(Dispatchers.Main) {
                    updateNetworkInfo()
                    val currentCandidates = findDeviceIpv4Candidates()
                    if (currentCandidates.isNotEmpty()) {
                        appendLog("可用 IPv4: ${currentCandidates.joinToString { "${it.address}(${it.interfaceName})" }}")
                    }
                    setStatus("状态: 监听中 $port")
                    appendLog("服务端启动: 0.0.0.0:$port")
                }

                startDiscoveryResponder(port)
                startDiscoveryBroadcaster(port)

                while (true) {
                    val acceptedSocket = serverSocket?.accept() ?: break
                    withContext(Dispatchers.Main) {
                        attachClient(acceptedSocket)
                    }
                }
            } catch (serverError: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("服务错误: ${serverError.message}")
                    setStatus("状态: 出错")
                }
            } finally {
                withContext(Dispatchers.Main) {
                    stopDiscoveryBroadcaster()
                    stopDiscoveryResponder()
                    serverSocket?.closeQuietly()
                    serverSocket = null
                    acceptJob = null
                    setRunningUiState(running = false)
                    if (session == null) {
                        setStatus("状态: 未启动")
                    }
                }
            }
        }
    }

    private fun stopServer() {
        stopDiscoveryBroadcaster()
        stopDiscoveryResponder()
        acceptJob?.cancel()
        acceptJob = null
        serverSocket?.closeQuietly()
        serverSocket = null
        detachClient()
        setRunningUiState(running = false)
        setStatus("状态: 未启动")
    }

    private fun attachClient(acceptedSocket: Socket) {
        detachClient()
        val newSession = ClientSession(acceptedSocket)
        session = newSession
        setSessionUiState(connected = true)

        val remoteIp = acceptedSocket.inetAddress?.hostAddress ?: "unknown"
        setStatus("状态: 已连接 $remoteIp")
        appendLog("客户端已连接: $remoteIp")
        stopDiscoveryBroadcaster()
        if (isQrVisible) {
            hideConnectionQr(logMessage = true)
        }

        activityScope.launch(Dispatchers.IO) {
            newSession.sendJson(
                JSONObject()
                    .put("type", "hello")
                    .put("role", "android_server")
                    .toString(),
            )
            readIncomingFrames(newSession)
        }
    }

    private fun detachClient() {
        incomingFileState?.close()
        incomingFileState = null
        session?.close()
        session = null
        setSessionUiState(connected = false)
        val port = serverSocket?.localPort ?: 0
        if (acceptJob != null && port in 1..65535) {
            startDiscoveryBroadcaster(port)
        }
    }

    private suspend fun readIncomingFrames(activeSession: ClientSession) {
        try {
            while (true) {
                val frame = activeSession.readFrame()
                when (frame.frameType) {
                    FRAME_JSON -> handleJsonFrame(frame.payload)
                    FRAME_FILE_BYTES -> handleFileBytesFrame(frame.payload)
                    else -> withContext(Dispatchers.Main) {
                        appendLog("未知帧类型: ${frame.frameType}")
                    }
                }
            }
        } catch (readError: Exception) {
            withContext(Dispatchers.Main) {
                appendLog("连接断开: ${readError.message}")
            }
        } finally {
            withContext(Dispatchers.Main) {
                if (session === activeSession) {
                    detachClient()
                    setStatus(
                        if (isServerModeActive() && acceptJob != null) {
                            "状态: 监听中"
                        } else if (isClientModeActive()) {
                            "状态: 客户端未连接"
                        } else {
                            "状态: 未启动"
                        },
                    )
                    updateClientConnectionUi()
                }
            }
        }
    }

    private suspend fun handleJsonFrame(payload: ByteArray) {
        val message = try {
            JSONObject(payload.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            withContext(Dispatchers.Main) {
                appendLog("JSON 解析失败")
            }
            return
        }

        when (message.optString("type")) {
            "hello" -> withContext(Dispatchers.Main) {
                appendLog("收到握手: ${message}")
            }

            "text" -> withContext(Dispatchers.Main) {
                appendLog("Windows: ${message.optString("text")}")
            }

            "clipboard" -> {
                val text = message.optString("text")
                val clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboardManager.setPrimaryClip(ClipData.newPlainText("remote", text))
                withContext(Dispatchers.Main) {
                    appendLog("收到并写入剪贴板")
                }
            }

            "file_meta" -> {
                incomingFileState?.close()

                val transferId = message.optString("transferId")
                val fileName = message.optString("name", "incoming.bin")
                val fileSize = message.optLong("size", 0L)

                val destination = try {
                    createIncomingDestination(fileName)
                } catch (createError: Exception) {
                    withContext(Dispatchers.Main) {
                        appendLog("创建接收文件失败: ${createError.message}")
                    }
                    session?.sendJson(
                        JSONObject()
                            .put("type", "error")
                            .put("message", "无法创建接收文件")
                            .toString(),
                    )
                    return
                }

                incomingFileState = IncomingFileState(
                    transferId = transferId,
                    fileName = fileName,
                    expectedSize = fileSize,
                    outputDisplayName = destination.displayName,
                    outputDisplayPath = destination.displayPath,
                    outputStream = destination.outputStream,
                )

                withContext(Dispatchers.Main) {
                    appendLog("开始接收文件: $fileName (${formatSize(fileSize)})")
                    appendLog("保存到: ${destination.displayPath}")
                    setTransferProgress(true, 0, "$fileName · ${formatSize(fileSize)}")
                }
            }

            "file_done" -> {
                val doneTransferId = message.optString("transferId")
                val state = incomingFileState
                if (state != null && state.transferId == doneTransferId) {
                    state.close()
                    incomingFileState = null
                    withContext(Dispatchers.Main) {
                        val (receivedText, totalText) = formatProgressPair(state.receivedSize, state.expectedSize)
                        appendLog("文件接收完成: ${state.outputDisplayName} ($receivedText/$totalText)")
                        appendLog("接收文件路径: ${state.outputDisplayPath}")
                        setTransferProgress(false)
                    }
                }
            }

            "error" -> withContext(Dispatchers.Main) {
                appendLog("对端错误: ${message.optString("message")}")
            }
        }
    }

    private suspend fun handleFileBytesFrame(payload: ByteArray) {
        val state = incomingFileState
        if (state == null) {
            withContext(Dispatchers.Main) {
                appendLog("收到文件分片但未收到 file_meta")
            }
            return
        }
        state.append(payload)
        val progress = if (state.expectedSize > 0) {
            state.receivedSize * 100.0 / state.expectedSize.toDouble()
        } else {
            100.0
        }
        val now = System.currentTimeMillis()
        if (now - lastProgressUiAt >= PROGRESS_UI_INTERVAL_MS ||
            (state.expectedSize > 0 && state.receivedSize >= state.expectedSize)
        ) {
            lastProgressUiAt = now
            withContext(Dispatchers.Main) {
                val (receivedText, totalText) = formatProgressPair(state.receivedSize, state.expectedSize)
                setTransferProgress(true, progress.toInt(), "$receivedText/$totalText")
            }
        }
        if (state.shouldLogProgress()) {
            withContext(Dispatchers.Main) {
                val (receivedText, totalText) = formatProgressPair(state.receivedSize, state.expectedSize)
                appendLog("接收进度 ${"%.1f".format(Locale.getDefault(), progress)}% ($receivedText/$totalText)")
            }
            state.markProgressLogged()
        }
    }

    private fun sendTextMessage() {
        val activeSession = session
        if (activeSession == null) {
            appendLog("未连接客户端")
            return
        }

        val messageText = binding.messageEditText.text?.toString()?.trim().orEmpty()
        if (messageText.isEmpty()) {
            return
        }
        binding.messageEditText.setText("")

        activityScope.launch(Dispatchers.IO) {
            activeSession.sendJson(
                JSONObject()
                    .put("type", "text")
                    .put("text", messageText)
                    .put("from", "android")
                    .toString(),
            )
            withContext(Dispatchers.Main) {
                appendLog("我: $messageText")
            }
        }
    }

    private fun sendClipboard() {
        val activeSession = session
        if (activeSession == null) {
            appendLog("未连接客户端")
            return
        }

        val clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboardManager.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            appendLog("剪贴板为空")
            return
        }

        activityScope.launch(Dispatchers.IO) {
            activeSession.sendJson(
                JSONObject()
                    .put("type", "clipboard")
                    .put("text", text)
                    .put("from", "android")
                    .toString(),
            )
            withContext(Dispatchers.Main) {
                appendLog("已发送剪贴板")
            }
        }
    }

    private fun sendFile(uri: Uri) {
        val activeSession = session
        if (activeSession == null) {
            appendLog("未连接客户端")
            return
        }

        val fileInfo = queryFileInfo(uri)
        if (fileInfo == null) {
            appendLog("无法读取文件信息")
            return
        }

        activityScope.launch(Dispatchers.IO) {
            try {
                val transferId = "android-${System.currentTimeMillis()}"
                activeSession.sendJson(
                    JSONObject()
                        .put("type", "file_meta")
                        .put("transferId", transferId)
                        .put("name", fileInfo.displayName)
                        .put("size", fileInfo.sizeBytes)
                        .put("from", "android")
                        .toString(),
                )

                contentResolver.openInputStream(uri).use { inputStream ->
                    if (inputStream == null) {
                        throw IOException("无法打开文件")
                    }
                    val buffer = ByteArray(64 * 1024)
                    var sentBytes = 0L
                    var lastUiAt = 0L
                    withContext(Dispatchers.Main) {
                        setTransferProgress(true, 0, "${fileInfo.displayName} · ${formatSize(fileInfo.sizeBytes)}")
                    }
                    while (true) {
                        val readSize = inputStream.read(buffer)
                        if (readSize <= 0) {
                            break
                        }
                        activeSession.sendFrame(FRAME_FILE_BYTES, buffer.copyOf(readSize))
                        sentBytes += readSize.toLong()
                        val now = System.currentTimeMillis()
                        if (now - lastUiAt >= PROGRESS_UI_INTERVAL_MS) {
                            lastUiAt = now
                            val percent = if (fileInfo.sizeBytes > 0) {
                                (sentBytes * 100 / fileInfo.sizeBytes).toInt()
                            } else {
                                0
                            }
                            val (sentText, totalText) = formatProgressPair(sentBytes, fileInfo.sizeBytes)
                            withContext(Dispatchers.Main) {
                                setTransferProgress(true, percent, "$sentText/$totalText")
                            }
                        }
                    }
                }

                activeSession.sendJson(
                    JSONObject()
                        .put("type", "file_done")
                        .put("transferId", transferId)
                        .put("from", "android")
                        .toString(),
                )

                withContext(Dispatchers.Main) {
                    appendLog("文件发送完成: ${fileInfo.displayName} (${formatSize(fileInfo.sizeBytes)})")
                    setTransferProgress(false)
                }
            } catch (sendError: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("文件发送失败: ${sendError.message}")
                    setTransferProgress(false)
                }
            }
        }
    }

    private fun queryFileInfo(uri: Uri): SelectedFileInfo? {
        var displayName = "outgoing.bin"
        var sizeBytes = 0L

        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIndex >= 0) {
                    displayName = cursor.getString(nameIndex) ?: displayName
                }
                if (sizeIndex >= 0) {
                    sizeBytes = cursor.getLong(sizeIndex)
                }
            }
        }

        if (sizeBytes <= 0L) {
            sizeBytes = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                    }
                    total
                } ?: 0L
            } catch (_: Exception) {
                0L
            }
        }

        if (sizeBytes < 0) {
            return null
        }

        return SelectedFileInfo(displayName = displayName, sizeBytes = sizeBytes)
    }

    private fun createIncomingDestination(fileName: String): IncomingDestination {
        val customTreeUri = receiveTreeUri
        if (customTreeUri != null) {
            val treeDoc = DocumentFile.fromTreeUri(this, customTreeUri)
            if (treeDoc != null && treeDoc.canWrite()) {
                val uniqueName = makeUniqueDocumentName(treeDoc, fileName)
                val fileDoc = treeDoc.createFile("application/octet-stream", uniqueName)
                if (fileDoc != null) {
                    val outputStream = contentResolver.openOutputStream(fileDoc.uri, "w")
                        ?: throw IOException("无法打开自定义目录输出流")
                    val basePath = readablePathFromTreeUri(customTreeUri)
                    return IncomingDestination(
                        displayName = uniqueName,
                        displayPath = joinPath(basePath, uniqueName),
                        outputStream = outputStream,
                    )
                }
            }
            appendLog("自定义目录不可用，自动回退到默认目录")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return createMediaStoreIncomingDestination(fileName)
        }

        val outputFile = resolveIncomingFile(fileName)
        val outputStream = FileOutputStream(outputFile)
        return IncomingDestination(
            displayName = outputFile.name,
            displayPath = outputFile.absolutePath,
            outputStream = outputStream,
        )
    }

    private fun defaultReceiveDirPath(): String {
        return "/storage/emulated/0/Download"
    }

    private fun defaultReceiveDir(): File {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun createMediaStoreIncomingDestination(fileName: String): IncomingDestination {
        val uniqueName = makeUniqueMediaStoreName(fileName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }

        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法创建默认下载目录文件")
        val outputStream = contentResolver.openOutputStream(uri, "w")
            ?: throw IOException("无法打开默认下载目录输出流")

        return IncomingDestination(
            displayName = uniqueName,
            displayPath = joinPath(defaultReceiveDirPath(), uniqueName),
            outputStream = outputStream,
        )
    }

    private fun makeUniqueMediaStoreName(fileName: String): String {
        if (!mediaStoreNameExists(fileName)) {
            return fileName
        }

        val dotIndex = fileName.lastIndexOf('.')
        val baseName = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""

        var index = 1
        while (true) {
            val candidate = "${baseName}_${index}${extension}"
            if (!mediaStoreNameExists(candidate)) {
                return candidate
            }
            index += 1
        }
    }

    private fun mediaStoreNameExists(fileName: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false
        }

        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val args = arrayOf(fileName, "${Environment.DIRECTORY_DOWNLOADS}/")

        contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null,
        )?.use { cursor ->
            return cursor.moveToFirst()
        }
        return false
    }

    private fun resolveIncomingFile(fileName: String): File {
        val rootDir = defaultReceiveDir()
        val original = File(rootDir, fileName)
        if (!original.exists()) {
            return original
        }

        val dotIndex = fileName.lastIndexOf('.')
        val baseName = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""

        var index = 1
        while (true) {
            val candidate = File(rootDir, "${baseName}_${index}${extension}")
            if (!candidate.exists()) {
                return candidate
            }
            index += 1
        }
    }

    private fun makeUniqueDocumentName(parentDoc: DocumentFile, fileName: String): String {
        if (parentDoc.findFile(fileName) == null) {
            return fileName
        }

        val dotIndex = fileName.lastIndexOf('.')
        val baseName = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""

        var index = 1
        while (true) {
            val candidateName = "${baseName}_${index}${extension}"
            if (parentDoc.findFile(candidateName) == null) {
                return candidateName
            }
            index += 1
        }
    }

    private fun readablePathFromTreeUri(uri: Uri): String {
        return try {
            val treeId = DocumentsContract.getTreeDocumentId(uri)
            val decoded = URLDecoder.decode(treeId, StandardCharsets.UTF_8.name())
            val parts = decoded.split(':', limit = 2)
            if (parts.isEmpty()) {
                return uri.toString()
            }

            val volume = parts[0]
            val relativePath = if (parts.size > 1) parts[1].trim('/') else ""
            val basePath = if (volume.equals("primary", ignoreCase = true)) {
                "/storage/emulated/0"
            } else {
                "/storage/$volume"
            }
            if (relativePath.isEmpty()) basePath else "$basePath/$relativePath"
        } catch (_: Exception) {
            uri.toString()
        }
    }

    private fun joinPath(basePath: String, fileName: String): String {
        return if (basePath.endsWith('/')) {
            "$basePath$fileName"
        } else {
            "$basePath/$fileName"
        }
    }

    private fun updateReceiveFolderInfo() {
        val customUri = receiveTreeUri
        binding.receiveFolderTextView.text = if (customUri != null) {
            "接收目录: 自定义目录\n${readablePathFromTreeUri(customUri)}"
        } else {
            "接收目录: 默认目录\n${defaultReceiveDirPath()}"
        }
    }

    private fun showConnectionQr() {
        if (!isServerModeActive()) {
            appendLog("客户端模式下不显示服务端二维码")
            return
        }

        if (isQrVisible) {
            hideConnectionQr(logMessage = true)
            return
        }

        val ipAddress = preferredConnectionIp()
        if (ipAddress.isNullOrBlank()) {
            appendLog("无法生成二维码：未找到可用 IP")
            return
        }

        val port = binding.portEditText.text?.toString()?.trim()?.toIntOrNull()
        if (port == null || port !in 1..65535) {
            appendLog("无法生成二维码：端口无效")
            return
        }

        val qrPayload = JSONObject()
            .put("type", "hotspot_transfer")
            .put("ip", ipAddress)
            .put("port", port)
            .toString()

        try {
            val bitMatrix = MultiFormatWriter().encode(qrPayload, BarcodeFormat.QR_CODE, 720, 720)
            val bitmap = Bitmap.createBitmap(bitMatrix.width, bitMatrix.height, Bitmap.Config.ARGB_8888)
            for (x in 0 until bitMatrix.width) {
                for (y in 0 until bitMatrix.height) {
                    bitmap.setPixel(x, y, if (bitMatrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            binding.connectionQrImageView.setImageBitmap(bitmap)
            binding.connectionQrImageView.visibility = View.VISIBLE
            binding.showQrButton.text = "隐藏连接二维码"
            isQrVisible = true
            appendLog("连接二维码已生成: $ipAddress:$port")
        } catch (error: Exception) {
            appendLog("二维码生成失败: ${error.message}")
        }
    }

    private fun hideConnectionQr(logMessage: Boolean) {
        binding.connectionQrImageView.setImageBitmap(null)
        binding.connectionQrImageView.visibility = View.GONE
        binding.showQrButton.text = "显示连接二维码"
        isQrVisible = false
        if (logMessage) {
            appendLog("连接二维码已收起")
        }
    }

    private fun startDiscoveryResponder(port: Int) {
        if (discoveryJob != null) {
            return
        }

        discoveryJob = activityScope.launch(Dispatchers.IO) {
            var localSocket: DatagramSocket? = null
            try {
                localSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                    broadcast = true
                    soTimeout = 1200
                }
                discoverySocket = localSocket

                val buffer = ByteArray(2048)
                while (true) {
                    val requestPacket = DatagramPacket(buffer, buffer.size)
                    try {
                        localSocket.receive(requestPacket)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }

                    val requestText = requestPacket.data
                        .copyOfRange(0, requestPacket.length)
                        .toString(Charsets.UTF_8)
                    val request = try {
                        JSONObject(requestText)
                    } catch (_: Exception) {
                        continue
                    }

                    if (request.optString("type") != DISCOVERY_REQUEST_TYPE) {
                        continue
                    }

                    val ipAddress = preferredConnectionIp() ?: continue
                    val responseText = JSONObject()
                        .put("type", DISCOVERY_RESPONSE_TYPE)
                        .put("ip", ipAddress)
                        .put("port", port)
                        .toString()
                    val responseBytes = responseText.toByteArray(Charsets.UTF_8)
                    val responsePacket = DatagramPacket(
                        responseBytes,
                        responseBytes.size,
                        requestPacket.address,
                        requestPacket.port,
                    )
                    localSocket.send(responsePacket)
                }
            } catch (_: Exception) {
            } finally {
                localSocket?.close()
                if (discoverySocket === localSocket) {
                    discoverySocket = null
                }
                discoveryJob = null
            }
        }
    }

    private fun stopDiscoveryResponder() {
        discoveryJob?.cancel()
        discoveryJob = null
        discoverySocket?.close()
        discoverySocket = null
    }

    private fun startDiscoveryBroadcaster(port: Int) {
        if (discoveryBroadcastJob?.isActive == true) {
            return
        }
        discoveryBroadcastJob?.cancel()

        discoveryBroadcastJob = activityScope.launch(Dispatchers.IO) {
            var broadcasterSocket: DatagramSocket? = null
            try {
                broadcasterSocket = DatagramSocket().apply {
                    broadcast = true
                    reuseAddress = true
                }

                while (true) {
                    if (session != null) {
                        break
                    }

                    val ipAddress = preferredConnectionIp()
                    if (!ipAddress.isNullOrBlank()) {
                        val responseText = JSONObject()
                            .put("type", DISCOVERY_RESPONSE_TYPE)
                            .put("ip", ipAddress)
                            .put("port", port)
                            .toString()
                        val responseBytes = responseText.toByteArray(Charsets.UTF_8)

                        val targets = getDiscoveryBroadcastTargets()
                        for (target in targets) {
                            try {
                                val packet = DatagramPacket(
                                    responseBytes,
                                    responseBytes.size,
                                    target,
                                    DISCOVERY_PORT,
                                )
                                broadcasterSocket.send(packet)
                            } catch (_: Exception) {
                            }
                        }
                    }

                    delay(DISCOVERY_BROADCAST_INTERVAL_MS)
                }
            } catch (_: Exception) {
            } finally {
                broadcasterSocket?.close()
                discoveryBroadcastJob = null
            }
        }
    }

    private fun stopDiscoveryBroadcaster() {
        discoveryBroadcastJob?.cancel()
        discoveryBroadcastJob = null
    }

    private fun getDiscoveryBroadcastTargets(): List<InetAddress> {
        val hosts = linkedSetOf("255.255.255.255")
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }

                for (interfaceAddress in networkInterface.interfaceAddresses) {
                    val broadcast = interfaceAddress.broadcast ?: continue
                    if (broadcast is Inet4Address) {
                        val host = broadcast.hostAddress
                        if (!host.isNullOrBlank()) {
                            hosts += host
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        return hosts.mapNotNull { host ->
            try {
                InetAddress.getByName(host)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun preferredConnectionIp(): String? {
        val candidates = findDeviceIpv4Candidates()
        val preferred = candidates.firstOrNull { !isLikelyCellularInterface(it.interfaceName) }
        return preferred?.address ?: candidates.firstOrNull()?.address
    }

    private fun openDownloadFolder() {
        val intents = listOf(
            Intent("android.intent.action.VIEW_DOWNLOADS"),
            Intent(Intent.ACTION_VIEW).apply {
                val downloadsUri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:Download",
                )
                setDataAndType(downloadsUri, "vnd.android.document/directory")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        )

        for (intent in intents) {
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                appendLog("已打开下载目录")
                return
            }
        }
        appendLog("无法打开下载目录，请手动到文件管理器查看")
    }

    private fun updateNetworkInfo() {
        val candidates = findDeviceIpv4Candidates()
        val primary = candidates.firstOrNull()
        if (primary == null) {
            binding.ipTextView.text = "IP: 未获取到 IPv4"
            return
        }

        val candidateText = candidates.joinToString(" | ") { "${it.address}(${it.interfaceName})" }
        binding.ipTextView.text = "IP: ${primary.address}\n候选: $candidateText"
    }

    private fun findDeviceIpv4Candidates(): List<Ipv4Candidate> {
        val candidates = mutableListOf<Ipv4Candidate>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }
                val interfaceName = networkInterface.name.orEmpty()
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val inetAddress = addresses.nextElement()
                    if (inetAddress.isLoopbackAddress || inetAddress !is Inet4Address) {
                        continue
                    }
                    val hostAddress = inetAddress.hostAddress ?: continue
                    candidates += Ipv4Candidate(
                        interfaceName = interfaceName,
                        address = hostAddress,
                        score = calculateAddressScore(interfaceName, hostAddress),
                    )
                }
            }
        } catch (_: Exception) {
        }
        return candidates.sortedByDescending { it.score }
    }

    private fun calculateAddressScore(interfaceName: String, ipAddress: String): Int {
        val name = interfaceName.lowercase(Locale.getDefault())
        var score = 0

        val preferredInterfaces = listOf("ap", "wlan", "swlan", "rndis", "eth", "wifi")
        val cellularInterfaces = listOf("rmnet", "ccmni", "pdp", "cell", "radio")

        if (preferredInterfaces.any { name.contains(it) }) {
            score += 100
        }
        if (cellularInterfaces.any { name.contains(it) }) {
            score -= 100
        }

        if (ipAddress.startsWith("192.168.")) {
            score += 30
        } else if (ipAddress.startsWith("10.")) {
            score += 20
        } else if (isPrivate172(ipAddress)) {
            score += 25
        }

        if (ipAddress.startsWith("169.254.")) {
            score -= 80
        }

        return score
    }

    private fun isPrivate172(ipAddress: String): Boolean {
        val parts = ipAddress.split('.')
        if (parts.size != 4 || parts[0] != "172") {
            return false
        }
        val second = parts[1].toIntOrNull() ?: return false
        return second in 16..31
    }

    private fun hasUsableLanCandidate(candidates: List<Ipv4Candidate>): Boolean {
        return candidates.any { candidate ->
            val isCellular = isLikelyCellularInterface(candidate.interfaceName)
            val isPrivate = candidate.address.startsWith("192.168.") ||
                candidate.address.startsWith("10.") ||
                isPrivate172(candidate.address)
            !isCellular && isPrivate
        }
    }

    private fun isLikelyCellularInterface(interfaceName: String): Boolean {
        val lower = interfaceName.lowercase(Locale.getDefault())
        val cellularInterfaces = listOf("rmnet", "ccmni", "pdp", "cell", "radio")
        return cellularInterfaces.any { lower.contains(it) }
    }

    private fun showNetworkSetupDialog() {
        AlertDialog.Builder(this)
            .setTitle("未检测到局域网")
            .setMessage("请先开启手机热点或连接到同一 Wi-Fi，然后再启动服务。")
            .setPositiveButton("去设置") { _, _ ->
                openNetworkSettings()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openNetworkSettings() {
        val candidates = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIFI_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
        )
        for (intent in candidates) {
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                return
            }
        }
        appendLog("无法打开网络设置，请手动开启热点")
    }

    private fun setRunningUiState(running: Boolean) {
        binding.startButton.isEnabled = !running && isServerModeActive()
        binding.stopButton.isEnabled = running && isServerModeActive()
    }

    private fun setSessionUiState(connected: Boolean) {
        binding.pickFileButton.isEnabled = connected
        binding.sendMessageButton.isEnabled = connected
        binding.sendClipboardButton.isEnabled = connected
        updateClientConnectionUi()
    }

    private fun appendLog(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        binding.logTextView.append("[$timestamp] $message\n")
        if (!logAutoScrollEnabled) {
            return
        }
        binding.logScrollView.post {
            binding.logScrollView.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun clearLog() {
        binding.logTextView.text = ""
    }

    private fun setupLogScrollPriority() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var lastRawY = 0f

        val onTouchHandler = View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawY = event.rawY
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - lastRawY
                    if (abs(deltaY) >= touchSlop) {
                        val canInnerScroll = if (deltaY < 0) {
                            binding.logScrollView.canScrollVertically(1)
                        } else {
                            binding.logScrollView.canScrollVertically(-1)
                        }
                        view.parent?.requestDisallowInterceptTouchEvent(canInnerScroll)
                    }
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }

        binding.logScrollView.setOnTouchListener(onTouchHandler)
        binding.logTextView.setOnTouchListener(onTouchHandler)
    }

    private fun formatSize(sizeBytes: Long): String {
        val value = sizeBytes.coerceAtLeast(0L).toDouble()
        return when {
            value >= 1024.0 * 1024.0 * 1024.0 -> "${"%.2f".format(Locale.getDefault(), value / (1024.0 * 1024.0 * 1024.0))}G"
            value >= 1024.0 * 1024.0 -> "${"%.1f".format(Locale.getDefault(), value / (1024.0 * 1024.0))}M"
            value >= 1024.0 -> "${"%.0f".format(Locale.getDefault(), value / 1024.0)}K"
            else -> "${value.toLong()}B"
        }
    }

    private fun formatProgressPair(doneBytes: Long, totalBytes: Long): Pair<String, String> {
        val total = totalBytes.coerceAtLeast(0L)
        val done = if (total > 0) doneBytes.coerceIn(0L, total) else doneBytes.coerceAtLeast(0L)
        val doneText = formatSize(done)
        val totalText = when {
            total >= 1024L * 1024L * 1024L -> {
                val divisor = 1024.0 * 1024.0 * 1024.0
                "${"%.2f".format(Locale.getDefault(), total / divisor)}G"
            }

            total >= 1024L * 1024L -> {
                val divisor = 1024.0 * 1024.0
                "${"%.1f".format(Locale.getDefault(), total / divisor)}M"
            }

            total >= 1024L -> {
                val divisor = 1024.0
                "${"%.0f".format(Locale.getDefault(), total / divisor)}K"
            }

            else -> "${total}B"
        }
        return Pair(doneText, totalText)
    }
}

private data class IncomingDestination(
    val displayName: String,
    val displayPath: String,
    val outputStream: OutputStream,
)

data class Ipv4Candidate(val interfaceName: String, val address: String, val score: Int)

data class FrameData(val frameType: Int, val payload: ByteArray)

class ClientSession(private val socket: Socket) {
    private val input: InputStream = socket.getInputStream()
    private val output: OutputStream = socket.getOutputStream()
    private val outputLock = Any()

    fun sendJson(json: String) {
        sendFrame(FRAME_JSON, json.toByteArray(Charsets.UTF_8))
    }

    fun sendFrame(frameType: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(5)
            .order(ByteOrder.BIG_ENDIAN)
            .put(frameType.toByte())
            .putInt(payload.size)
            .array()

        synchronized(outputLock) {
            output.write(header)
            if (payload.isNotEmpty()) {
                output.write(payload)
            }
            output.flush()
        }
    }

    fun readFrame(): FrameData {
        val header = readExact(5)
        val frameType = header[0].toInt() and 0xFF
        val size = ByteBuffer.wrap(header, 1, 4).order(ByteOrder.BIG_ENDIAN).int
        if (size < 0) {
            throw IOException("非法帧长度")
        }
        val payload = if (size > 0) readExact(size) else ByteArray(0)
        return FrameData(frameType, payload)
    }

    private fun readExact(length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val readSize = input.read(buffer, offset, length - offset)
            if (readSize < 0) {
                throw IOException("连接关闭")
            }
            offset += readSize
        }
        return buffer
    }

    fun close() {
        socket.closeQuietly()
    }
}

data class SelectedFileInfo(val displayName: String, val sizeBytes: Long)

class IncomingFileState(
    val transferId: String,
    val fileName: String,
    val expectedSize: Long,
    val outputDisplayName: String,
    val outputDisplayPath: String,
    private val outputStream: OutputStream,
) {
    var receivedSize: Long = 0L
        private set
    private val progressLogInterval: Long = if (expectedSize > 0) {
        maxOf(expectedSize / 50L, 8L * 1024L * 1024L)
    } else {
        8L * 1024L * 1024L
    }
    private var nextProgressLog: Long = progressLogInterval

    fun append(payload: ByteArray) {
        outputStream.write(payload)
        receivedSize += payload.size.toLong()
    }

    fun shouldLogProgress(): Boolean {
        if (expectedSize > 0 && receivedSize >= expectedSize) {
            return true
        }
        return receivedSize >= nextProgressLog
    }

    fun markProgressLogged() {
        nextProgressLog = receivedSize + progressLogInterval
    }

    fun close() {
        outputStream.flush()
        outputStream.close()
    }
}

private fun Socket?.closeQuietly() {
    try {
        this?.close()
    } catch (_: Exception) {
    }
}

private fun ServerSocket?.closeQuietly() {
    try {
        this?.close()
    } catch (_: Exception) {
    }
}
