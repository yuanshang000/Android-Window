package com.example.hotspotserver

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.documentfile.provider.DocumentFile
import com.example.hotspotserver.databinding.ActivityMainBinding
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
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
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val FRAME_JSON = 1
private const val FRAME_FILE_BYTES = 2
private const val PREFS_NAME = "hotspot_transfer"
private const val PREF_RECEIVE_TREE_URI = "receive_tree_uri"

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var session: ClientSession? = null
    private var incomingFileState: IncomingFileState? = null
    private var receiveTreeUri: Uri? = null
    private var isQrVisible: Boolean = false
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var hotspotSsid: String = ""
    private var hotspotPassword: String = ""
    private var pendingServerStartPort: Int? = null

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

    private val hotspotPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionResult ->
            val allGranted = requiredHotspotPermissions().all { permission ->
                permissionResult[permission] == true ||
                    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
            }

            val targetPort = pendingServerStartPort
            pendingServerStartPort = null

            if (allGranted && targetPort != null) {
                startServerWithLocalHotspot(targetPort)
            } else {
                appendLog("未授予热点权限，无法自动开启本地热点")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        receiveTreeUri = sharedPrefs.getString(PREF_RECEIVE_TREE_URI, null)?.let { Uri.parse(it) }

        binding.startButton.setOnClickListener { startServer() }
        binding.stopButton.setOnClickListener { stopServer() }
        binding.pickFileButton.setOnClickListener { pickFileLauncher.launch("*/*") }
        binding.sendMessageButton.setOnClickListener { sendTextMessage() }
        binding.sendClipboardButton.setOnClickListener { sendClipboard() }
        binding.chooseReceiveFolderButton.setOnClickListener {
            pickReceiveFolderLauncher.launch(receiveTreeUri)
        }
        binding.openDownloadFolderButton.setOnClickListener {
            openDownloadFolder()
        }
        binding.showQrButton.setOnClickListener {
            showConnectionQr()
        }

        updateNetworkInfo()
        updateReceiveFolderInfo()
        hideConnectionQr(logMessage = false)
        appendLog("准备就绪")
        appendLog("默认接收目录: ${defaultReceiveDirPath()}")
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

        if (!hasHotspotPermissions()) {
            pendingServerStartPort = port
            hotspotPermissionLauncher.launch(requiredHotspotPermissions().toTypedArray())
            appendLog("请求热点权限中…")
            return
        }

        if (!isLocationServiceEnabled()) {
            appendLog("请先开启系统定位开关（用于本地热点能力）")
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }

        startServerWithLocalHotspot(port)
    }

    private fun startServerWithLocalHotspot(port: Int) {
        setRunningUiState(running = true)
        binding.statusTextView.text = "状态: 启动中"

        startLocalHotspotIfNeeded(
            onReady = {
                appendLog("本地热点已就绪: $hotspotSsid")
                launchServerSocket(port)
            },
            onFailed = { reason ->
                appendLog("本地热点启动失败: $reason")

                val candidates = findDeviceIpv4Candidates()
                if (!hasUsableLanCandidate(candidates)) {
                    setRunningUiState(running = false)
                    binding.statusTextView.text = "状态: 未启动"
                    appendLog("未检测到可用局域网，请手动开启热点或连接同一 Wi-Fi")
                    showNetworkSetupDialog()
                    return@startLocalHotspotIfNeeded
                }

                appendLog("将使用现有局域网继续启动服务")
                launchServerSocket(port)
            },
        )
    }

    private fun launchServerSocket(port: Int) {
        if (acceptJob != null) {
            return
        }

        acceptJob = activityScope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket(port)

                withContext(Dispatchers.Main) {
                    updateNetworkInfo()
                    val currentCandidates = findDeviceIpv4Candidates()
                    if (currentCandidates.isNotEmpty()) {
                        appendLog("可用 IPv4: ${currentCandidates.joinToString { "${it.address}(${it.interfaceName})" }}")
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
        stopLocalHotspot()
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
                    appendLog("开始接收文件: $fileName ($fileSize bytes)")
                    appendLog("保存到: ${destination.displayPath}")
                }
            }

            "file_done" -> {
                val doneTransferId = message.optString("transferId")
                val state = incomingFileState
                if (state != null && state.transferId == doneTransferId) {
                    state.close()
                    incomingFileState = null
                    withContext(Dispatchers.Main) {
                        appendLog("文件接收完成: ${state.outputDisplayName} (${state.receivedSize} bytes)")
                        appendLog("接收文件路径: ${state.outputDisplayPath}")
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
                        .toString(),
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

        val wifiCredentials = resolveAutoWifiCredentials()
        val wifiSsid = wifiCredentials.first
        val wifiPassword = wifiCredentials.second

        val qrJson = JSONObject()
            .put("type", "hotspot_transfer")
            .put("ip", ipAddress)
            .put("port", port)
        if (wifiSsid.isNotBlank()) {
            qrJson.put("wifiSsid", wifiSsid)
        }
        if (wifiPassword.isNotBlank()) {
            qrJson.put("wifiPassword", wifiPassword)
        }
        val qrPayload = qrJson.toString()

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
            if (wifiSsid.isNotBlank()) {
                appendLog("连接二维码已生成: $ipAddress:$port，已包含 Wi-Fi 信息")
            } else {
                appendLog("连接二维码已生成: $ipAddress:$port（未读取到热点信息）")
            }
        } catch (error: Exception) {
            appendLog("二维码生成失败: ${error.message}")
        }
    }

    private fun resolveAutoWifiCredentials(): Pair<String, String> {
        if (hotspotSsid.isNotBlank()) {
            return Pair(hotspotSsid, hotspotPassword)
        }

        val candidateKeys = listOf(
            Pair("soft_ap_ssid", "soft_ap_password"),
            Pair("wifi_ap_ssid", "wifi_ap_passwd"),
            Pair("wifi_ap_ssid", "wifi_ap_password"),
        )

        for ((ssidKey, passwordKey) in candidateKeys) {
            val ssid = Settings.Global.getString(contentResolver, ssidKey)
                ?.trim()
                ?.trim('"')
                .orEmpty()
            if (ssid.isBlank()) {
                continue
            }
            val password = Settings.Global.getString(contentResolver, passwordKey)
                ?.trim()
                ?.trim('"')
                .orEmpty()
            return Pair(ssid, password)
        }
        return Pair("", "")
    }

    private fun requiredHotspotPermissions(): List<String> {
        val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        return permissions
    }

    private fun hasHotspotPermissions(): Boolean {
        return requiredHotspotPermissions().all { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun isLocationServiceEnabled(): Boolean {
        return try {
            Settings.Secure.getInt(contentResolver, Settings.Secure.LOCATION_MODE) != Settings.Secure.LOCATION_MODE_OFF
        } catch (_: Exception) {
            true
        }
    }

    private fun startLocalHotspotIfNeeded(onReady: () -> Unit, onFailed: (String) -> Unit) {
        if (hotspotReservation != null && hotspotSsid.isNotBlank()) {
            onReady()
            return
        }

        val wifiManager = applicationContext.getSystemService(WifiManager::class.java)
        if (wifiManager == null) {
            onFailed("无法获取 WifiManager")
            return
        }

        try {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                        hotspotReservation?.close()
                        hotspotReservation = reservation
                        updateHotspotCredentials(reservation)
                        updateNetworkInfo()
                        onReady()
                    }

                    override fun onStopped() {
                        stopLocalHotspot()
                        appendLog("本地热点已停止")
                    }

                    override fun onFailed(reason: Int) {
                        stopLocalHotspot()
                        onFailed("${hotspotErrorMessage(reason)}($reason)")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (securityError: SecurityException) {
            onFailed("权限不足: ${securityError.message}")
        } catch (startError: Exception) {
            onFailed(startError.message ?: "未知错误")
        }
    }

    private fun updateHotspotCredentials(reservation: WifiManager.LocalOnlyHotspotReservation) {
        var ssid = ""
        var password = ""

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config: SoftApConfiguration? = reservation.softApConfiguration
            ssid = config?.ssid.orEmpty().trim().trim('"')
            password = config?.passphrase.orEmpty().trim().trim('"')
        }

        if (ssid.isBlank()) {
            @Suppress("DEPRECATION")
            val legacyConfig = reservation.wifiConfiguration
            @Suppress("DEPRECATION")
            val legacySsid = legacyConfig?.SSID.orEmpty().trim().trim('"')
            @Suppress("DEPRECATION")
            val legacyPassword = legacyConfig?.preSharedKey.orEmpty().trim().trim('"')
            ssid = legacySsid
            password = legacyPassword
        }

        hotspotSsid = ssid
        hotspotPassword = password
    }

    private fun stopLocalHotspot() {
        hotspotReservation?.close()
        hotspotReservation = null
        hotspotSsid = ""
        hotspotPassword = ""
    }

    private fun hotspotErrorMessage(reason: Int): String {
        return when (reason) {
            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "无可用信道"
            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "与当前 Wi-Fi 模式冲突"
            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "系统禁止开启本地热点"
            else -> "本地热点启动失败"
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

    fun append(payload: ByteArray) {
        outputStream.write(payload)
        receivedSize += payload.size.toLong()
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
