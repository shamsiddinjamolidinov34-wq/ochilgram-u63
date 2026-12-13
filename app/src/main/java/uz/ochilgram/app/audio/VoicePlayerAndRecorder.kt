package uz.ochilgram.app.audio

import android.content.Context
import android.net.Uri
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class VoicePlayerAndRecorder(private val context: Context) {
    private var player: MediaPlayer? = null
    private var pausedMessageId: Long? = null
    private var pausedPositionMs: Int = 0
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null

    private val _playingMessageId = MutableStateFlow<Long?>(null)
    val playingMessageId: StateFlow<Long?> = _playingMessageId.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    fun playStreamUrl(messageId: Long, url: String, onCompleted: () -> Unit = {}) {
        val current = player
        if (_playingMessageId.value == messageId && current?.isPlaying == true) {
            runCatching {
                pausedPositionMs = current.currentPosition
                pausedMessageId = messageId
                current.pause()
            }
            _playingMessageId.value = null
            return
        }
        if (pausedMessageId == messageId && current != null) {
            val resumed = runCatching {
                current.seekTo(pausedPositionMs)
                current.start()
                _playingMessageId.value = messageId
                true
            }.getOrDefault(false)
            if (resumed) return
        }
        stopPlaying()
        val mp = MediaPlayer()
        player = mp
        pausedMessageId = null
        pausedPositionMs = 0
        runCatching {
            mp.setDataSource(url)
            mp.setOnPreparedListener { readyMp ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    runCatching {
                        readyMp.playbackParams = readyMp.playbackParams.setSpeed(_playbackSpeed.value)
                    }
                }
                readyMp.start()
                _playingMessageId.value = messageId
            }
            mp.setOnCompletionListener {
                _playingMessageId.value = null
                pausedMessageId = null
                pausedPositionMs = 0
                onCompleted()
            }
            mp.setOnErrorListener { _, _, _ ->
                _playingMessageId.value = null
                true
            }
            mp.prepareAsync()
        }.onFailure {
            _playingMessageId.value = null
        }
    }

    fun togglePlay(messageId: Long, filePath: String, onCompleted: () -> Unit = {}) {
        val current = player
        if (_playingMessageId.value == messageId && current?.isPlaying == true) {
            runCatching {
                pausedPositionMs = current.currentPosition
                pausedMessageId = messageId
                current.pause()
            }
            _playingMessageId.value = null
            return
        }
        if (pausedMessageId == messageId && current != null) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    current.playbackParams = current.playbackParams.setSpeed(_playbackSpeed.value)
                }
                current.start()
                _playingMessageId.value = messageId
                pausedMessageId = null
                return
            }
        }
        val resumeMs = if (pausedMessageId == messageId) pausedPositionMs else 0
        stopPlaying()
        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(filePath)
                prepare()
                if (resumeMs > 0 && resumeMs < duration) {
                    seekTo(resumeMs)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    playbackParams = playbackParams.setSpeed(_playbackSpeed.value)
                }
                setOnCompletionListener {
                    _playingMessageId.value = null
                    pausedMessageId = null
                    pausedPositionMs = 0
                    release()
                    player = null
                    onCompleted()
                }
                start()
            }
            player = mp
            _playingMessageId.value = messageId
            pausedMessageId = null
            pausedPositionMs = 0
        }
    }

    fun cycleSpeed(): Float {
        val next = when (_playbackSpeed.value) {
            1.0f -> 1.5f
            1.5f -> 2.0f
            2.0f -> 0.5f
            else -> 1.0f
        }
        _playbackSpeed.value = next
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                player?.let { it.playbackParams = it.playbackParams.setSpeed(next) }
            }
        }
        return next
    }

    fun seekRelative(deltaMs: Int) {
        val mp = player ?: return
        runCatching {
            val target = (mp.currentPosition + deltaMs).coerceIn(0, mp.duration)
            mp.seekTo(target)
        }
    }

    fun stopPlaying() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        pausedMessageId = null
        pausedPositionMs = 0
        _playingMessageId.value = null
    }

    fun startRecording(): Boolean {
        if (_isRecording.value) return false
        return runCatching {
            val outFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            recordFile = outFile
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(96000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            _isRecording.value = true
            true
        }.getOrDefault(false)
    }

    fun stopRecording(): File? {
        if (!_isRecording.value) return null
        return runCatching {
            recorder?.stop()
            recorder?.release()
            recorder = null
            _isRecording.value = false
            recordFile
        }.getOrElse {
            recorder = null
            _isRecording.value = false
            null
        }
    }

    fun cancelRecording() {
        if (!_isRecording.value) return
        runCatching {
            recorder?.stop()
            recorder?.release()
        }
        recorder = null
        _isRecording.value = false
        runCatching { recordFile?.delete() }
        recordFile = null
    }

    fun startVideoRecording(): Boolean {
        if (_isRecording.value) return false
        return runCatching {
            val outFile = File(context.cacheDir, "videonote_${System.currentTimeMillis()}.mp4")
            recordFile = outFile
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(96000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            _isRecording.value = true
            true
        }.getOrDefault(false)
    }
}


data class StreamMeta(
    val fileId: Int,
    val totalSize: Long,
    val mimeType: String,
    val pathProvider: (Int) -> String?,
    val downloadedBytesProvider: (Int) -> Long,
    val isCompletedProvider: (Int) -> Boolean,
    val requestDownloadAt: (Int, Long) -> Unit
)

object LocalStreamProxy {
    private var serverSocket: ServerSocket? = null
    private var port: Int = 0
    private val streams = ConcurrentHashMap<Int, StreamMeta>()

    @Synchronized
    private fun ensureStarted(): Int {
        if (serverSocket != null && port > 0) return port
        val ss = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        thread(isDaemon = true, name = "OchilgramStreamProxy") {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handleClient(client) }
            }
        }
        return port
    }

    fun registerStream(meta: StreamMeta): String {
        val p = ensureStarted()
        streams[meta.fileId] = meta
        return "http://127.0.0.1:$p/stream/${meta.fileId}"
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                val input = s.getInputStream().bufferedReader()
                val reqLine = input.readLine() ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val path = parts[1]
                val fileId = path.substringAfterLast("/").toIntOrNull() ?: return
                val meta = streams[fileId] ?: return

                var rangeStart = 0L
                var rangeEnd = -1L
                var hasRange = false
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isBlank()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        val spec = line.substringAfter("bytes=").trim()
                        val bounds = spec.split("-")
                        rangeStart = bounds.getOrNull(0)?.toLongOrNull() ?: 0L
                        rangeEnd = bounds.getOrNull(1)?.toLongOrNull() ?: -1L
                        hasRange = true
                    }
                }

                meta.requestDownloadAt(fileId, rangeStart)

                // Wait briefly for local path to appear
                var localPath: String? = null
                var waited = 0
                while (localPath.isNullOrBlank() && waited < 15000) {
                    localPath = meta.pathProvider(fileId)
                    if (!localPath.isNullOrBlank() && File(localPath).exists()) break
                    Thread.sleep(50)
                    waited += 50
                }
                val file = localPath?.let { File(it) } ?: return
                if (!file.exists()) return

                val total = meta.totalSize.takeIf { it > 0 } ?: file.length().coerceAtLeast(1L)
                val end = if (rangeEnd in rangeStart until total) rangeEnd else total - 1L
                val contentLength = (end - rangeStart + 1L).coerceAtLeast(0L)

                val out = s.getOutputStream()
                val crlf = String(byteArrayOf(13, 10))
                val header = buildString {
                    if (hasRange) {
                        append("HTTP/1.1 206 Partial Content").append(crlf)
                        append("Content-Range: bytes $rangeStart-$end/$total").append(crlf)
                    } else {
                        append("HTTP/1.1 200 OK").append(crlf)
                    }
                    append("Content-Type: ${meta.mimeType}").append(crlf)
                    append("Accept-Ranges: bytes").append(crlf)
                    append("Content-Length: $contentLength").append(crlf)
                    append("Connection: close").append(crlf).append(crlf)
                }
                out.write(header.toByteArray())
                out.flush()

                RandomAccessFile(file, "r").use { raf ->
                    var pos = rangeStart
                    val buf = ByteArray(16384)
                    var lastRequestedOffset = rangeStart
                    var stallMs = 0
                    while (pos <= end) {
                        val available = file.length()
                        if (pos < available) {
                            raf.seek(pos)
                            val toRead = minOf(buf.size.toLong(), end - pos + 1L, available - pos).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n > 0) {
                                out.write(buf, 0, n)
                                pos += n
                                stallMs = 0
                                continue
                            }
                        }
                        if (meta.isCompletedProvider(fileId) && pos >= file.length()) break
                        if (stallMs == 3000 && pos > lastRequestedOffset + 64 * 1024L) {
                            meta.requestDownloadAt(fileId, pos)
                            lastRequestedOffset = pos
                        }
                        Thread.sleep(80)
                        stallMs += 80
                        if (stallMs > 45000) break
                    }
                    out.flush()
                }
            }
        }
    }
}
