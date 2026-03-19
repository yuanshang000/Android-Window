package com.example.hotspotserver

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.hotspotserver.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val FRAME_JSON = 1
private const val FRAME_FILE_BYTES = 2

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var session: ClientSession? = null
    private var incomingFileState: IncomingFileState? = null

    private val pickFileLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                sendFile(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.startButton.setOnClickListener { startServer() }
        binding.stopButton.setOnClickListener { stopServer() }
        binding.pickFileButton.setOnClickListener { pickFileLauncher.launch("*/*") }
        binding.sendMessageButton.setOnClickListener { sendTextMessage() }
        binding.sendClipboardButton.setOnClickListener { sendClipboard() }

        updateNetworkInfo()
        appendLog("准备就绪")
    }

    override fun onDestroy() {
        stopServer()
        activityScope.cancel()
        super.onDestroy()
    }

    private fun startServer() {
        if (acceptJob != null) {
            return
        }

        val portText = binding.portEditText.text?.toString()?.trim().orEmpty()
        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            appendLog("端口无效")
            return
        }

        val candidates = findDeviceIpv4Candidates()
        if (!hasUsableLanCandidate(candidates)) {
            appendLog("未检测到可用局域网，请先开启热点或连接同一 Wi-Fi")
            showNetworkSetupDialog()
            return
        }

        setRunningUiState(running = true)
        binding.statusTextView.text = "状态: 启动中"

        acceptJob = activityScope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket(port)

                withContext(Dispatchers.Main) {
                    updateNetworkInfo()
                    val candidates = findDeviceIpv4Candidates()
                    if (candidates.isNotEmpty()) {
                        appendLog("可用 IPv4: ${candidates.joinToString { "${it.address}(${it.interfaceName})" }}")
                    }
                    binding.statusTextView.text = "状态: 监听中 $port"
                    appendLog("服务端启动: 0.0.0.0:$port")
                }

                while (true) {
                    val acceptedSocket = serverSocket?.accept() ?: break
                    withContext(Dispatchers.Main) {
                        attachClient(acceptedSocket)
                    }
                }
            } catch (serverError: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("服务错误: ${serverError.message}")
                    binding.statusTextView.text = "状态: 出错"
                }
            } finally {
                withContext(Dispatchers.Main) {
                    serverSocket?.closeQuietly()
                    serverSocket = null
                    acceptJob = null
                    setRunningUiState(running = false)
                    if (session == null) {
                        binding.statusTextView.text = "状态: 未启动"
                    }
                }
            }
        }
    }

    private fun stopServer() {
        acceptJob?.cancel()
        acceptJob = null
        serverSocket?.closeQuietly()
        serverSocket = null
        detachClient()
        setRunningUiState(running = false)
        binding.statusTextView.text = "状态: 未启动"
    }

    private fun attachClient(acceptedSocket: Socket) {
        detachClient()
        val newSession = ClientSession(acceptedSocket)
        session = newSession
        setSessionUiState(connected = true)

        val remoteIp = acceptedSocket.inetAddress?.hostAddress ?: "unknown"
        binding.statusTextView.text = "状态: 已连接 $remoteIp"
        appendLog("客户端已连接: $remoteIp")

        activityScope.launch(Dispatchers.IO) {
            newSession.sendJson(
                JSONObject()
                    .put("type", "hello")
                    .put("role", "android_server")
                    .toString()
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
                    binding.statusTextView.text = "状态: 监听中"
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
                appendLog("收到握手: ${message.toString()}")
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
                val outputFile = resolveIncomingFile(fileName)
                incomingFileState = IncomingFileState(
                    transferId = transferId,
                    fileName = fileName,
                    expectedSize = fileSize,
                    outputFile = outputFile,
                )
                withContext(Dispatchers.Main) {
                    appendLog("开始接收文件: $fileName ($fileSize bytes)")
                }
            }

            "file_done" -> {
                val doneTransferId = message.optString("transferId")
                val state = incomingFileState
                if (state != null && state.transferId == doneTransferId) {
                    state.close()
                    incomingFileState = null
                    withContext(Dispatchers.Main) {
                        appendLog("文件接收完成: ${state.outputFile.name} (${state.receivedSize} bytes)")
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
                    .toString()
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
                    .toString()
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
                        .toString()
                )

                contentResolver.openInputStream(uri).use { inputStream ->
                    if (inputStream == null) {
                        throw IOException("无法打开文件")
                    }
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val readSize = inputStream.read(buffer)
                        if (readSize <= 0) {
                            break
                        }
                        activeSession.sendFrame(FRAME_FILE_BYTES, buffer.copyOf(readSize))
                    }
                }

                activeSession.sendJson(
                    JSONObject()
                        .put("type", "file_done")
                        .put("transferId", transferId)
                        .put("from", "android")
                        .toString()
                )

                withContext(Dispatchers.Main) {
                    appendLog("文件发送完成: ${fileInfo.displayName} (${fileInfo.sizeBytes} bytes)")
                }
            } catch (sendError: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("文件发送失败: ${sendError.message}")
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

    private fun resolveIncomingFile(fileName: String): File {
        val rootDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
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
        binding.startButton.isEnabled = !running
        binding.stopButton.isEnabled = running
    }

    private fun setSessionUiState(connected: Boolean) {
        binding.pickFileButton.isEnabled = connected
        binding.sendMessageButton.isEnabled = connected
        binding.sendClipboardButton.isEnabled = connected
    }

    private fun appendLog(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        binding.logTextView.append("[$timestamp] $message\n")
    }
}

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
    val outputFile: File,
) {
    private val outputStream = FileOutputStream(outputFile)

    var receivedSize: Long = 0L
        private set

    fun append(payload: ByteArray) {
        outputStream.write(payload)
        receivedSize += payload.size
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
