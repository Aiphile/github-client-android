package com.aiphile.ghclient

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 轻量下载引擎（仅标准库）：
 *  - 每个任务一个工作线程，HttpURLConnection 流式写盘
 *  - 暂停/继续：连接层断点续传（Range: bytes=已下载-）；服务器不支持 Range 时自动从头下载
 *  - 取消：中断连接并删除半成品；失败：保留已下载部分，可重试续传
 *  - 文件保存在应用专属外部目录 Download/ 下（无需存储权限），通过内置 ContentProvider 授权打开
 */
object DownloadStore {

    const val RUNNING = 1
    const val PENDING = 2
    const val PAUSED = 3
    const val DONE = 4
    const val FAILED = 5

    class Task(
        val id: Long,
        val url: String,
        val name: String,
        val file: File,
        val ua: String?,
        val cookie: String?,
        val mime: String?
    ) {
        @Volatile var total: Long = -1L
        @Volatile var done: Long = 0L
        @Volatile var status: Int = PENDING
        @Volatile var error: String? = null
        @Volatile var runId: Int = 0
        @Volatile var conn: HttpURLConnection? = null
        @Volatile var cancelRequested: Boolean = false

        fun percent(): Int {
            if (status == DONE) return 100
            if (total <= 0) return 0
            return ((done * 100) / total).toInt().coerceIn(0, 99)
        }
    }

    private val tasks = CopyOnWriteArrayList<Task>()
    private var nextId = 1L

    fun ensureDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun list(): List<Task> = tasks.sortedByDescending { it.id }

    fun activeCount(): Int = tasks.count { it.status == RUNNING || it.status == PENDING || it.status == PAUSED }

    fun enqueue(context: Context, url: String, rawName: String, ua: String?, cookie: String?, mime: String?): Task {
        val name = uniqueName(context, sanitize(rawName))
        val task = Task(synchronized(this) { nextId++ }, url, name, File(ensureDir(context), name), ua, cookie, mime)
        task.status = PENDING
        tasks.add(task)
        start(context.applicationContext, task)
        return task
    }

    private fun start(ctx: Context, task: Task) {
        val gen = synchronized(task) { task.runId++; task.runId }
        task.cancelRequested = false
        task.status = PENDING
        task.error = null
        val th = Thread({ run(ctx, task, gen) }, "dl-${task.id}")
        th.isDaemon = true
        th.start()
    }

    private fun run(ctx: Context, task: Task, gen: Int) {
        if (task.cancelRequested || task.runId != gen) return
        task.status = RUNNING
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(task.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", task.ua ?: "Mozilla/5.0 (Linux; Android) GitHubClient/3.0")
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Referer", "https://github.com/")
                if (!task.cookie.isNullOrBlank()) setRequestProperty("Cookie", task.cookie)
                if (task.mime != null) setRequestProperty("Accept", task.mime)
            }
            task.conn = conn
            val resumeFrom = task.done
            if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=$resumeFrom-")
            val code = conn.responseCode
            if (code == 416) {
                // 服务器认为已全部下载
                if (task.runId == gen) {
                    task.total = task.done
                    task.status = DONE
                }
                return
            }
            if (code !in 200..299) throw IOException("HTTP $code")
            val append = code == 206 && resumeFrom > 0
            val contentLen = conn.contentLengthLong
            if (!append) {
                synchronized(task) { task.done = 0; task.file.parentFile?.mkdirs() }
                task.file.delete()
            }
            task.total = when {
                append && contentLen > 0 -> resumeFrom + contentLen
                !append && contentLen > 0 -> contentLen
                else -> -1L
            }
            val offset = if (append) resumeFrom else 0L
            conn.inputStream.use { input ->
                RandomAccessFile(task.file, "rw").use { raf ->
                    raf.setLength(offset)
                    raf.seek(offset)
                    var written = offset
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (task.runId != gen || task.status == PAUSED || task.cancelRequested) break
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            raf.write(buf, 0, n)
                            written += n
                            if (task.runId == gen) task.done = written
                        }
                    }
                }
            }
            if (task.cancelRequested) {
                cleanupCanceled(task, gen)
                return
            }
            if (task.runId != gen || task.status == PAUSED) return
            if (task.total > 0 && task.done < task.total) {
                task.status = FAILED
                task.error = "连接提前中断"
                return
            }
            if (task.total <= 0) task.total = task.done
            task.status = DONE
        } catch (e: Exception) {
            if (task.cancelRequested) {
                cleanupCanceled(task, gen)
                return
            }
            if (task.runId == gen && task.status == RUNNING) {
                task.status = FAILED
                task.error = e.message ?: "网络错误"
            }
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
            if (task.conn === conn) task.conn = null
        }
    }

    private fun cleanupCanceled(task: Task, gen: Int) {
        if (task.runId != gen || !task.cancelRequested) return
        try { task.file.delete() } catch (_: Exception) {}
        tasks.remove(task)
    }

    fun pause(id: Long) {
        val task = tasks.firstOrNull { it.id == id } ?: return
        synchronized(task) {
            if (task.status != RUNNING && task.status != PENDING) return
            task.runId++
            task.status = PAUSED
            try { task.conn?.disconnect() } catch (_: Exception) {}
            task.conn = null
        }
    }

    fun resume(context: Context, id: Long) {
        val task = tasks.firstOrNull { it.id == id } ?: return
        synchronized(task) {
            if (task.status != PAUSED && task.status != FAILED) return
        }
        start(context.applicationContext, task)
    }

    fun retry(context: Context, id: Long) {
        val task = tasks.firstOrNull { it.id == id } ?: return
        if (task.status != FAILED && task.status != PAUSED) return
        start(context.applicationContext, task)
    }

    fun cancel(id: Long) {
        val task = tasks.firstOrNull { it.id == id } ?: return
        task.cancelRequested = true
        synchronized(task) {
            task.runId++
            task.status = PAUSED
            try { task.conn?.disconnect() } catch (_: Exception) {}
            task.conn = null
        }
        try { task.file.delete() } catch (_: Exception) {}
        tasks.remove(task)
    }

    /** 仅清除列表里的已完成/失败记录，不删除已下载文件；已有下载中的任务保留 */
    fun clearFinished() {
        tasks.removeAll { it.status == DONE || it.status == FAILED }
    }

    fun discardRecord(id: Long) {
        val t = tasks.firstOrNull { it.id == id } ?: return
        if (t.status == DONE || t.status == FAILED) tasks.remove(t)
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim().trim('.')
        val base = if (cleaned.isEmpty()) "download.bin" else cleaned
        return if (base.length > 120) base.take(base.length - 40) + base.takeLast(40) else base
    }

    private fun uniqueName(context: Context, name: String): String {
        val dir = ensureDir(context)
        if (!File(dir, name).exists()) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (File(dir, "$stem ($i)$ext").exists()) i++
        return "$stem ($i)$ext"
    }

    fun formatBytes(b: Long): String {
        if (b <= 0) return "0 B"
        val kb = b / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
        return String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }
}