package com.example.mycamera

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

class SanaModelDownloader(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val modelDirectory = File(appContext.filesDir, "local-ai/sana-0.6b")
    @Volatile private var downloadThread: Thread? = null

    fun installedModel(): File? =
        modelDirectory.takeIf { File(it, MODEL_MARKER).isFile && hasRequiredFiles(it) }

    fun cancel() {
        downloadThread?.interrupt()
    }

    fun download(listener: Listener) {
        if (downloadThread?.isAlive == true) {
            listener.onError("Загрузка модели уже выполняется")
            return
        }
        downloadThread = Thread({
            try {
                val files = fetchFileList()
                if (files.isEmpty()) error("Сервис не вернул файлы модели")
                val totalBytes = files.sumOf { it.size }
                val availableBytes = StatFs(appContext.filesDir.absolutePath).availableBytes
                val requiredBytes = totalBytes + totalBytes / 10
                if (totalBytes <= 0L) error("Не удалось определить размер модели")
                if (availableBytes < requiredBytes) {
                    error("Для модели нужно ${formatBytes(requiredBytes)}, свободно ${formatBytes(availableBytes)}")
                }

                modelDirectory.mkdirs()
                val completedBytes = files.sumOf { file ->
                    destination(file).takeIf { it.isFile }?.length() ?: 0L
                }.coerceAtMost(totalBytes)
                notifyProgress(listener, completedBytes, totalBytes, "Подготовка модели")
                var previousFileBytes = 0L
                for (file in files) {
                    checkInterrupted()
                    val target = destination(file)
                    if (target.isFile && target.length() == file.size &&
                        (file.sha256.isBlank() || sha256(target).equals(file.sha256, true))
                    ) {
                        previousFileBytes += file.size
                        continue
                    }
                    target.parentFile?.mkdirs()
                    downloadFile(file, target) { downloadedInCurrentFile ->
                        notifyProgress(
                            listener,
                            previousFileBytes + downloadedInCurrentFile,
                            totalBytes,
                            file.path
                        )
                    }
                    previousFileBytes += file.size
                }

                if (!hasRequiredFiles(modelDirectory)) {
                    error("Модель скачана не полностью: отсутствуют необходимые файлы Sana")
                }
                File(modelDirectory, MODEL_MARKER).writeText("$MODEL_ID\n")
                mainHandler.post { listener.onComplete(modelDirectory) }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                mainHandler.post { listener.onCancelled() }
            } catch (error: Exception) {
                mainHandler.post { listener.onError(error.message ?: "Не удалось скачать модель") }
            } finally {
                downloadThread = null
            }
        }, "sana-model-download").also { it.start() }
    }

    private fun fetchFileList(): List<ModelFile> {
        val url = URL("$MODEL_SCOPE_API/models/$MODEL_ID/repo/files?Recursive=1")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                error("Модель $MODEL_ID не найдена в ModelScope (HTTP 404)")
            }
            if (status !in 200..299) error("ModelScope вернул HTTP $status")
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val files = JSONObject(response).optJSONObject("Data")?.optJSONArray("Files")
                ?: error("ModelScope вернул неизвестный список файлов")
            return (0 until files.length()).mapNotNull { index ->
                val item = files.optJSONObject(index) ?: return@mapNotNull null
                if (item.optString("Type") == "tree") return@mapNotNull null
                val path = item.optString("Path")
                val size = item.optLong("Size", -1)
                if (path.isBlank() || size < 0L) return@mapNotNull null
                ModelFile(path, size, item.optString("Sha256"))
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadFile(file: ModelFile, target: File, onProgress: (Long) -> Unit) {
        val partial = File(target.parentFile, "${target.name}.incomplete")
        var offset = partial.takeIf { it.isFile }?.length() ?: 0L
        if (offset > file.size) {
            partial.delete()
            offset = 0L
        }

        val encodedPath = Uri.encode(file.path, "/")
        val url = URL("$MODEL_SCOPE_API/models/$MODEL_ID/repo?Revision=master&FilePath=$encodedPath")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = FILE_READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", USER_AGENT)
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")

        try {
            val status = connection.responseCode
            val append = offset > 0 && status == HttpURLConnection.HTTP_PARTIAL
            if (status !in 200..299) error("Ошибка загрузки ${file.path}: HTTP $status")
            if (offset > 0 && !append) {
                partial.delete()
                offset = 0L
            }

            var downloaded = offset
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        checkInterrupted()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded)
                    }
                }
            }
            if (downloaded != file.size) {
                error("Файл ${file.path} скачан не полностью")
            }
            if (file.sha256.isNotBlank() && !sha256(partial).equals(file.sha256, true)) {
                partial.delete()
                error("Не совпала контрольная сумма ${file.path}; повторите загрузку")
            }
            if (!partial.renameTo(target)) error("Не удалось сохранить файл ${file.path}")
        } catch (error: InterruptedIOException) {
            throw InterruptedException("Загрузка остановлена")
        } finally {
            connection.disconnect()
        }
    }

    private fun destination(file: ModelFile): File {
        val target = File(modelDirectory, file.path).canonicalFile
        if (!target.toPath().startsWith(modelDirectory.canonicalFile.toPath())) {
            error("Путь к файлу модели некорректен")
        }
        return target
    }

    private fun hasRequiredFiles(directory: File) =
        File(directory, "llm").isDirectory &&
            listOf(
                "llm/config.json",
                "llm/meta_queries.mnn",
                "connector.mnn",
                "projector.mnn",
                "transformer.mnn",
                "vae_decoder.mnn",
                "vae_encoder.mnn"
            ).all { File(directory, it).isFile }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                checkInterrupted()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun notifyProgress(listener: Listener, downloaded: Long, total: Long, file: String) {
        mainHandler.post { listener.onProgress(downloaded, total, file) }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Загрузка остановлена")
    }

    private fun formatBytes(bytes: Long): String =
        String.format(Locale.getDefault(), "%.1f ГБ", bytes / 1024.0 / 1024.0 / 1024.0)

    private data class ModelFile(val path: String, val size: Long, val sha256: String)

    interface Listener {
        fun onProgress(downloaded: Long, total: Long, currentFile: String)
        fun onComplete(modelDirectory: File)
        fun onCancelled()
        fun onError(message: String)
    }

    private companion object {
        const val MODEL_ID = "MNN/MNN-Sana-Edit-V2"
        const val MODEL_SCOPE_API = "https://modelscope.cn/api/v1"
        const val MODEL_MARKER = ".download-complete"
        const val CONNECT_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 90_000
        const val FILE_READ_TIMEOUT_MS = 180_000
        const val USER_AGENT = "MyCamera/1.0"
    }
}
