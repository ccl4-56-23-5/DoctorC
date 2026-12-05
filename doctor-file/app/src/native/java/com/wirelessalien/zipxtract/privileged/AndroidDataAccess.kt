package com.wirelessalien.zipxtract.privileged

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.util.Log
import android.widget.Toast
import com.wirelessalien.zipxtract.BuildConfig
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList

object AndroidDataAccess {
    enum class Status { UNAVAILABLE, NEEDS_PERMISSION, PERMISSION_DENIED, CONNECTING, CONNECTED, FAILED }

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 7195
    private const val MIN_SHIZUKU_VERSION = 13
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val userId by lazy { AndroidDataPath.userId(Process.myUid()) }
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var currentStatus = Status.UNAVAILABLE
    @Volatile private var remote: IAndroidDataService? = null
    @Volatile private var args: Shizuku.UserServiceArgs? = null
    private var connection: UserServiceConnection? = null

    val connected: Boolean get() = remote?.asBinder()?.isBinderAlive == true

    fun initialize(context: Context) {
        if (Build.VERSION.SDK_INT < 30 || args != null) return
        synchronized(this) {
            if (args != null) return
            args = Shizuku.UserServiceArgs(ComponentName(context.packageName, AndroidDataService::class.java.name))
                .daemon(false)
                .tag("filedoctorc-android-data-$userId")
                .processNameSuffix("android_data")
                .version(BuildConfig.VERSION_CODE)
                .debuggable(BuildConfig.DEBUG)
            Shizuku.addBinderDeadListener({
                resetConnection()
                setStatus(Status.UNAVAILABLE)
            }, main)
            Shizuku.addRequestPermissionResultListener({ requestCode, grant ->
                if (requestCode == REQUEST_CODE) {
                    if (grant == PackageManager.PERMISSION_GRANTED) refreshConnection(true)
                    else setStatus(Status.PERMISSION_DENIED)
                }
            }, main)
            Shizuku.addBinderReceivedListenerSticky({ refreshConnection(true) }, main)
        }
    }

    fun normalizedPath(file: File): String? =
        if (Build.VERSION.SDK_INT >= 30) AndroidDataPath.normalize(file, userId) else null

    fun isRestricted(file: File): Boolean = normalizedPath(file) != null

    fun isAvailable(): Boolean = connected

    fun status(): Status = currentStatus

    fun observe(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    fun observeAccess(listener: () -> Unit): AutoCloseable {
        val unsubscribe = observe(listener)
        return AutoCloseable { unsubscribe() }
    }

    fun statusMessage(): String = when (status()) {
        Status.UNAVAILABLE -> "启动Shizuku后，授权FileDoctorC访问Android/data"
        Status.NEEDS_PERMISSION -> "授权Shizuku后可访问其他应用的Android/data目录"
        Status.PERMISSION_DENIED -> "Shizuku尚未授权，请在Shizuku的授权管理中允许FileDoctorC"
        Status.CONNECTING -> "正在连接Shizuku…"
        Status.CONNECTED -> "Shizuku已连接"
        Status.FAILED -> "无法连接Shizuku，请确认已更新至v13或更高版本，再试一次"
    }

    fun refresh() = main.post { refreshConnection() }

    fun requestPermission() {
        main.post {
            when (queryStatus()) {
                Status.NEEDS_PERMISSION -> requestShizukuPermission()
                Status.CONNECTING, Status.CONNECTED -> refreshConnection(true)
                else -> refreshConnection()
            }
        }
    }

    fun requestAccess(activity: Activity) {
        initialize(activity)
        main.post {
            when (queryStatus()) {
                Status.UNAVAILABLE, Status.PERMISSION_DENIED, Status.FAILED -> openManager(activity)
                Status.NEEDS_PERMISSION -> requestShizukuPermission()
                Status.CONNECTING, Status.CONNECTED -> refreshConnection(true)
            }
        }
    }

    fun stat(file: File): AndroidDataEntry? = withService { service ->
        service.stat(servicePath(file))?.let {
            AndroidDataEntry(
                file, it.getBoolean("directory"), it.getLong("size"), it.getLong("modified"),
                it.getBoolean("readable"), it.getBoolean("writable"), it.getLong("device"), it.getLong("inode"),
                it.getInt("mode"), it.getLong("changed"), it.getLong("changedNanos"),
                it.getLong("modifiedSeconds"), it.getLong("modifiedNanos"), it.getLong("accessedSeconds"), it.getLong("accessedNanos")
            )
        }
    }

    fun list(file: File): List<AndroidDataEntry> = withService { service ->
        val pipe = service.list(servicePath(file))
        DataInputStream(BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(pipe))).use { input ->
            buildList {
                while (input.readBoolean()) {
                    val child = File(file, input.readUTF())
                    add(AndroidDataEntry(
                        child, input.readBoolean(), input.readLong(), input.readLong(),
                        input.readBoolean(), input.readBoolean(), input.readLong(), input.readLong(),
                        input.readInt(), input.readLong(), input.readLong(), input.readLong(), input.readLong(),
                        input.readLong(), input.readLong()
                    ))
                }
            }
        }
    }

    fun mkdir(file: File) = withService { it.mkdir(servicePath(file)) }

    fun createFile(file: File) = open(file, "wx").close()

    fun delete(file: File) = withService { it.delete(servicePath(file)) }

    fun rename(from: File, to: File, replace: Boolean = false) = withService {
        it.rename(servicePath(from), servicePath(to), replace)
    }

    fun setLastModified(file: File, time: Long) = setTimes(file, Math.floorDiv(time, 1000L), Math.floorMod(time, 1000L) * 1_000_000)

    fun setTimes(file: File, modifiedSeconds: Long, modifiedNanos: Long,
                 accessedSeconds: Long = 0, accessedNanos: Long = -1) = withService {
        it.setTimes(servicePath(file), modifiedSeconds, modifiedNanos, accessedSeconds, accessedNanos)
    }

    fun open(file: File, mode: String): ParcelFileDescriptor = withService { it.open(servicePath(file), mode) }

    fun input(file: File): InputStream = ParcelFileDescriptor.AutoCloseInputStream(open(file, "r"))

    fun output(file: File, exclusive: Boolean = false): OutputStream =
        ParcelFileDescriptor.AutoCloseOutputStream(open(file, if (exclusive) "wx" else "w"))

    private fun servicePath(file: File): String = normalizedPath(file) ?: throw IOException("路径不在本用户的Android/data内")

    private fun queryStatus(): Status = try {
        when {
            args == null || !Shizuku.pingBinder() -> Status.UNAVAILABLE
            Shizuku.isPreV11() || Shizuku.getVersion() < MIN_SHIZUKU_VERSION -> Status.FAILED
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                if (connected) Status.CONNECTED else Status.CONNECTING
            Shizuku.shouldShowRequestPermissionRationale() -> Status.PERMISSION_DENIED
            else -> Status.NEEDS_PERMISSION
        }
    } catch (error: RuntimeException) {
        Log.w("AndroidDataAccess", "Cannot query Shizuku state", error)
        Status.UNAVAILABLE
    }

    private fun refreshConnection(retry: Boolean = false) {
        val state = queryStatus()
        if (state != Status.CONNECTING && state != Status.CONNECTED) {
            resetConnection()
            setStatus(state)
            return
        }
        if (connected) {
            setStatus(Status.CONNECTED)
            return
        }
        val serviceArgs = args ?: return
        if (connection != null || (!retry && currentStatus == Status.FAILED)) return
        val pending = UserServiceConnection()
        connection = pending
        setStatus(Status.CONNECTING)
        try {
            Shizuku.bindUserService(serviceArgs, pending)
            main.postDelayed({
                if (connection === pending && !connected) {
                    resetConnection()
                    setStatus(Status.FAILED)
                }
            }, 10_000)
        } catch (error: RuntimeException) {
            Log.w("AndroidDataAccess", "Cannot start Android/data UserService", error)
            resetConnection()
            setStatus(Status.FAILED)
        }
    }

    private fun requestShizukuPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (error: RuntimeException) {
            Log.w("AndroidDataAccess", "Cannot request Shizuku permission", error)
            setStatus(Status.FAILED)
        }
    }

    private fun openManager(activity: Activity) {
        val intent = activity.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        try {
            activity.startActivity(intent)
        } catch (_: RuntimeException) {
            Toast.makeText(activity, "请安装并启动Shizuku", Toast.LENGTH_LONG).show()
        }
    }

    private fun resetConnection() {
        remote = null
        val old = connection ?: return
        connection = null
        old.unlinkDeathRecipient()
        if (Shizuku.pingBinder()) args?.let { runCatching { Shizuku.unbindUserService(it, old, false) } }
    }

    private fun setStatus(value: Status) {
        if (currentStatus == value) return
        currentStatus = value
        listeners.forEach { it() }
    }

    private inline fun <T> withService(action: (IAndroidDataService) -> T): T {
        val service = remote ?: throw IOException(statusMessage())
        try {
            return action(service)
        } catch (error: DeadObjectException) {
            main.post { if (remote === service) resumeAfterDisconnect() }
            throw IOException("Shizuku连接已中断，请重试", error)
        } catch (error: RemoteException) {
            throw IOException("Shizuku文件操作失败", error)
        } catch (error: IllegalStateException) {
            throw IOException(error.message, error)
        } catch (error: SecurityException) {
            throw IOException(error.message ?: "Shizuku拒绝访问此路径", error)
        }
    }

    private fun resumeAfterDisconnect() {
        resetConnection()
        setStatus(if (Shizuku.pingBinder()) Status.FAILED else Status.UNAVAILABLE)
        refreshConnection(true)
    }

    private class UserServiceConnection : ServiceConnection {
        private var binder: IBinder? = null
        private val deathRecipient = IBinder.DeathRecipient { main.post { if (connection === this) resumeAfterDisconnect() } }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            main.post {
                if (connection !== this) return@post
                try {
                    service.linkToDeath(deathRecipient, 0)
                    binder = service
                    remote = IAndroidDataService.Stub.asInterface(service)
                    setStatus(Status.CONNECTED)
                } catch (_: RemoteException) {
                    resumeAfterDisconnect()
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            main.post { if (connection === this) resumeAfterDisconnect() }
        }

        fun unlinkDeathRecipient() {
            binder?.let { runCatching { it.unlinkToDeath(deathRecipient, 0) } }
            binder = null
        }
    }
}
