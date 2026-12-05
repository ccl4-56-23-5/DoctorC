package com.wirelessalien.zipxtract.service

import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.wirelessalien.zipxtract.R
import com.wirelessalien.zipxtract.activity.MainActivity
import com.wirelessalien.zipxtract.constant.BroadcastConstants
import com.wirelessalien.zipxtract.constant.ServiceConstants as C
import com.wirelessalien.zipxtract.helper.*
import com.wirelessalien.zipxtract.nativeui.ActiveOperation
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Every UI extraction route shares this service; cancellation waits for decoder/file closure. */
class SafeExtractionService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cancelled = AtomicBoolean()
    private var running = false
    @Volatile private var percent = 0
    private var lastUpdate = 0L
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BroadcastConstants.ACTION_CANCEL_OPERATION) {
                cancelled.set(true)
                getSystemService(NotificationManager::class.java).notify(ID, notification("正在取消并关闭文件…"))
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "解压文件", NotificationManager.IMPORTANCE_LOW))
        ContextCompat.registerReceiver(this, receiver, IntentFilter(BroadcastConstants.ACTION_CANCEL_OPERATION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    private fun notification(text: String = "正在解压 $percent%") = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.art_notification).setContentTitle("解压文件").setContentText(text)
        .setProgress(100, percent, percent == 0).setOngoing(true).setOnlyAlertOnce(true)
        .addAction(R.drawable.art_close, "取消", PendingIntent.getBroadcast(this, ID,
            Intent(BroadcastConstants.ACTION_CANCEL_OPERATION).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val job = intent?.getStringExtra(C.EXTRA_JOB_ID)
        if (running) {
            if (job != null) FileOperationsDao(this).deleteFilesForJob(job)
            return START_NOT_STICKY // Do not emit another task's terminal event or reset its cancel flag.
        }
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, notification())
        if (job == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(startId); return START_NOT_STICKY }
        val destination = intent.getStringExtra(C.EXTRA_DESTINATION_PATH)
        val password = intent.getStringExtra(C.EXTRA_PASSWORD)
        val selected = intent.getStringArrayListExtra(C.EXTRA_ITEMS_TO_EXTRACT)?.toList()
        val mode = intent.getStringExtra(EXTRA_MODE)?.let(ExtractionMode::valueOf) ?: ExtractionMode.FOLDER
        val batch = intent.getBooleanExtra(EXTRA_BATCH, false)
        running = true; cancelled.set(false); percent = 0; lastUpdate = 0
        if (!ActiveOperation.busy()) ActiveOperation.start("解压文件", "")
        scope.launch {
            val dao = FileOperationsDao(this@SafeExtractionService)
            val lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZipDoctorC:Extract")
            var output: File? = null
            var message: String? = null
            var source: File? = null
            var passwordRequired = false
            var batchResult: AppEvent.ExtractionBatchFinished? = null
            try {
                lock.acquire(60 * 60 * 1000L)
                val files = dao.getFilesForJob(job)
                if (batch) {
                    val result = extractBatch(files, password, mode)
                    batchResult = result.first
                    output = result.second
                } else {
                    if (files.size != 1) throw IOException("每次解压需要一个压缩包入口")
                    val archive = AndroidFolderAccess.file(files.single())
                    source = archive
                    output = extractOne(archive, destination, password, selected, mode, ::updateProgress)
                }
            } catch (e: Exception) {
                passwordRequired = !cancelled.get() && SafeExtractionEngine.needsPassword(e)
                message = if (cancelled.get() || e is java.util.concurrent.CancellationException) "解压已取消，原压缩包保留"
                    else e.message ?: "解压失败，请检查压缩包、密码和可用空间"
            } finally {
                dao.deleteFilesForJob(job)
                if (lock.isHeld) lock.release()
            }
            val result = output
            val summary = batchResult
            val terminal = when {
                summary != null -> summary
                result != null && message == null ->
                    AppEvent.ExtractionComplete(result.path, source?.path?.takeIf { mode == ExtractionMode.SMART })
                else -> AppEvent.ExtractionError(message ?: "解压未完成", source?.path, passwordRequired)
            }
            withContext(Dispatchers.Main.immediate) {
                running = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                EventBus.emit(terminal)
                val open = Intent(this@SafeExtractionService, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_OPEN_DIRECTORY
                    putExtra(MainActivity.EXTRA_DIRECTORY_PATH, result?.path)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val description = summary?.summary() ?: message ?: result?.path
                getSystemService(NotificationManager::class.java).notify(ID + 1,
                    NotificationCompat.Builder(this@SafeExtractionService, CHANNEL)
                        .setSmallIcon(R.drawable.art_notification)
                        .setContentTitle(if (message != null || summary?.let { it.cancelled || it.failures.isNotEmpty() } == true)
                            "解压未完成" else "解压完成")
                        .setContentText(description).setStyle(NotificationCompat.BigTextStyle().bigText(description))
                        .setContentIntent(PendingIntent.getActivity(this@SafeExtractionService, ID + 1, open,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                        .setAutoCancel(true).build())
            }
        }
        return START_NOT_STICKY
    }
    private fun updateProgress(value: Int) {
        percent = value
        val now = SystemClock.elapsedRealtime()
        if (now - lastUpdate < 200) return
        lastUpdate = now
        getSystemService(NotificationManager::class.java).notify(ID, notification())
        EventBus.emit(AppEvent.ExtractionProgress(value))
    }

    private fun extractOne(archive: File, destination: String?, password: String?, entries: List<String>?,
                           mode: ExtractionMode, progress: (Int) -> Unit): File {
        val internal = FileUtils.isInternalPath(this, archive.path)
        if (internal && mode == ExtractionMode.SMART)
            throw IOException("请从文件浏览打开原压缩包后使用智能解压")
        val parent = destination?.let(::File) ?: if (internal)
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            else archive.parentFile ?: throw IOException("无法定位压缩包目录")
        val output = SafeExtractionEngine(cancelled::get, progress).extract(archive, parent, password, entries, mode)
        runCatching { FileUtils.scanFiles(this, listOf(output.path, archive.path)) }
        return output
    }

    private fun extractBatch(paths: List<String>, password: String?, mode: ExtractionMode):
        Pair<AppEvent.ExtractionBatchFinished, File?> {
        val archives = paths.map(AndroidFolderAccess::file).map { SafeExtractionEngine.firstVolume(it) }.distinctBy { it.absolutePath }
        if (archives.isEmpty()) throw IOException("没有可解压的压缩包")
        val failures = mutableListOf<AppEvent.ExtractionFailure>()
        val removed = mutableSetOf<String>()
        var completed = 0
        var lastOutput: File? = null
        for ((index, archive) in archives.withIndex()) {
            if (cancelled.get()) break
            try {
                lastOutput = extractOne(archive, null, password, null, mode) { value ->
                    updateProgress(((index * 100L + value) / archives.size).toInt())
                }
                completed++
                if (mode == ExtractionMode.SMART) removed += archive.path
            } catch (error: Exception) {
                if (cancelled.get() || error is java.util.concurrent.CancellationException) break
                failures += AppEvent.ExtractionFailure(archive.path, error.message ?: "解压失败",
                    SafeExtractionEngine.needsPassword(error))
            }
            updateProgress(((index + 1) * 100L / archives.size).toInt())
        }
        return AppEvent.ExtractionBatchFinished(mode, archives.size, completed, failures, removed, cancelled.get()) to lastOutput
    }

    override fun onDestroy() { cancelled.set(true); scope.cancel(); unregisterReceiver(receiver); super.onDestroy() }
    companion object {
        const val EXTRA_BATCH = "safe_extraction_batch"
        const val EXTRA_MODE = "safe_extraction_mode"
        private const val CHANNEL = "safe_extract"
        private const val ID = 181
    }
}
