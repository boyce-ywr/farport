package com.ywr.farport.session

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.files.AttachmentRunner
import com.ywr.farport.core.files.AttachmentUploader
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.UploadException
import com.ywr.farport.core.files.UploadProgress
import com.ywr.farport.core.files.UploadSource
import com.ywr.farport.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** 终端底部上传浮层画什么。 */
sealed interface UploadUi {
    data object Preparing : UploadUi
    class Running(val progress: UploadProgress) : UploadUi
    class Failed(val message: String, val canRetry: Boolean) : UploadUi
    class Done(val count: Int) : UploadUi
}

/** 一批要传的东西：[prepare] 在 IO 线程上把选中的条目变成上传源（剪贴板图片要先落临时文件）；[cleanup] 收尾删临时文件。 */
class UploadBatch(val prepare: () -> List<UploadSource>, val cleanup: () -> Unit = {})

/**
 * 一个终端会话的附件上传（会话级，不跟界面走：切到别的会话再回来，进度还在）。
 * 上传经 [AttachmentRunner]：同一时间一批、会话没连上不传、**整批校验通过才插入路径**。
 */
class TerminalUploads {
    var ui by mutableStateOf<UploadUi?>(null)
        private set

    /** 正在传时又发起一批：在浮层上提示一句，不打断当前这批。 */
    var hint by mutableStateOf<String?>(null)
        private set

    private val runner = AttachmentRunner()
    private val cancelled = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var retry: (() -> Unit)? = null
    private var pendingCleanup: (() -> Unit)? = null

    fun start(
        batch: UploadBatch,
        backend: () -> FileBackend,
        connected: () -> Boolean,
        dir: () -> String,
        insert: (String) -> Unit,
    ) {
        if (runner.isBusy || ui is UploadUi.Preparing) {
            hint = tx(com.ywr.farport.core.files.R.string.files_upload_busy)
            return
        }
        pendingCleanup?.invoke()
        val attempt = { launch(batch, backend, connected, dir, insert) }
        retry = attempt
        pendingCleanup = batch.cleanup
        attempt()
    }

    private fun launch(batch: UploadBatch, backend: () -> FileBackend, connected: () -> Boolean, dir: () -> String, insert: (String) -> Unit) {
        cancelled.set(false)
        hint = null
        ui = UploadUi.Preparing
        scope.launch {
            var lastUi = 0L
            val result = withContext(Dispatchers.IO) {
                val sources = try {
                    batch.prepare()
                } catch (e: Exception) {
                    return@withContext Result.failure(UploadException(UploadException.Kind.Failed, tx(R.string.attach_open_failed, e.message ?: e.javaClass.simpleName), e))
                }
                var opened: FileBackend? = null
                try {
                    runner.run(
                        connected = connected,
                        uploader = { AttachmentUploader(backend().also { opened = it }) },
                        sources = sources,
                        dirSpec = dir(),
                        onProgress = { p ->
                            val now = SystemClock.uptimeMillis()
                            if (now - lastUi >= 100 || p.finishedCount == p.files.size) {
                                lastUi = now
                                scope.launch { if (ui !is UploadUi.Failed) ui = UploadUi.Running(p) }
                            }
                        },
                        cancelled = cancelled::get,
                        insert = { text -> scope.launch { insert(text) } },
                    )
                } finally {
                    // 只关这次开的 SFTP 通道；SSH 连接是会话的，终端还在用
                    runCatching { opened?.close() }
                }
            }
            result.fold(
                onSuccess = { paths ->
                    batch.cleanup()
                    retry = null
                    pendingCleanup = null
                    val done = UploadUi.Done(paths.size)
                    ui = done
                    delay(DONE_VISIBLE_MS)
                    if (ui === done) ui = null
                },
                onFailure = { e ->
                    val ex = AttachmentUploader.translate(e)
                    if (ex.kind == UploadException.Kind.Cancelled) {
                        batch.cleanup()
                        pendingCleanup = null
                        ui = null
                    } else {
                        ui = UploadUi.Failed(ex.message ?: tx(R.string.attach_failed), ex.canRetry)
                    }
                },
            )
        }
    }

    fun retry() {
        if (ui is UploadUi.Failed) retry?.invoke()
    }

    fun cancel() = cancelled.set(true)

    fun dismiss() {
        if (ui is UploadUi.Running || ui is UploadUi.Preparing) return
        ui = null
        hint = null
        retry = null
        pendingCleanup?.invoke()
        pendingCleanup = null
    }

    private companion object {
        const val DONE_VISIBLE_MS = 4_000L
    }
}
