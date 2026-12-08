package com.ywr.waypoint.feature.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ywr.waypoint.core.files.OpMonitor
import com.ywr.waypoint.core.files.OperationCancelledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 一个后台文件操作（复制/移动/删除/压缩/解压/上传下载）在界面上的样子。 */
class FileTask internal constructor(val title: String) {
    sealed interface Status {
        data object Running : Status
        data class Done(val summary: String) : Status
        data class Failed(val message: String) : Status
        data object Cancelled : Status
    }

    var status by mutableStateOf<Status>(Status.Running)
        internal set
    var detail by mutableStateOf("")
        private set
    var doneBytes by mutableLongStateOf(0L)
        private set

    /** 总字节数；-1 表示还不知道（进度条显示为不确定）。 */
    var totalBytes by mutableLongStateOf(-1L)
        private set

    private val cancelFlag = AtomicBoolean()
    private val bytes = AtomicLong()
    @Volatile private var currentItem = ""
    @Volatile private var pendingTotal = -1L

    /** 交给后端的进度口子：回调都在 IO 线程上，只动原子变量；界面状态由 [publish] 定时搬运。 */
    val monitor: OpMonitor = object : OpMonitor {
        override val cancelled: Boolean get() = cancelFlag.get()
        override fun onBytes(delta: Long) {
            bytes.addAndGet(delta)
        }

        override fun onItem(path: String) {
            currentItem = path
        }
    }

    fun setTotal(total: Long) {
        pendingTotal = total
    }

    fun cancel() = cancelFlag.set(true)

    internal fun publish() {
        doneBytes = bytes.get()
        totalBytes = pendingTotal
        detail = currentItem
    }
}

class FileTaskRunner(private val scope: CoroutineScope) {
    val tasks = mutableStateListOf<FileTask>()

    val running: Boolean get() = tasks.any { it.status == FileTask.Status.Running }

    /**
     * 在 IO 线程跑 [work]，返回值是完成后显示的一句话。
     * 抛 [OperationCancelledException] 记为取消，其它异常记为失败（消息直接给用户看）。
     */
    fun launch(title: String, onFinished: () -> Unit = {}, work: suspend (FileTask) -> String): FileTask {
        val task = FileTask(title)
        tasks += task
        scope.launch {
            val ticker = launch {
                while (isActive) {
                    task.publish()
                    delay(100)
                }
            }
            task.status = try {
                FileTask.Status.Done(withContext(Dispatchers.IO) { work(task) })
            } catch (_: OperationCancelledException) {
                FileTask.Status.Cancelled
            } catch (e: CancellationException) {
                task.cancel()
                throw e
            } catch (e: Exception) {
                FileTask.Status.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                ticker.cancel()
                task.publish()
            }
            onFinished()
            // 成功/取消的自己消失；失败的留着等用户看
            if (task.status !is FileTask.Status.Failed) {
                delay(2500)
                tasks -= task
            }
        }
        return task
    }

    fun dismiss(task: FileTask) {
        if (task.status == FileTask.Status.Running) task.cancel() else tasks -= task
    }
}
