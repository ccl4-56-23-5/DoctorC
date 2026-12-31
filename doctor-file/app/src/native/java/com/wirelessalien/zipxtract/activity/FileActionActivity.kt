package com.wirelessalien.zipxtract.activity

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.wirelessalien.zipxtract.App
import com.wirelessalien.zipxtract.R
import com.wirelessalien.zipxtract.constant.BroadcastConstants
import com.wirelessalien.zipxtract.constant.ServiceConstants as S
import com.wirelessalien.zipxtract.helper.AppEvent
import com.wirelessalien.zipxtract.helper.ArchiveSafety
import com.wirelessalien.zipxtract.helper.EventBus
import com.wirelessalien.zipxtract.helper.ExtractionMode
import com.wirelessalien.zipxtract.helper.FileOperationsDao
import com.wirelessalien.zipxtract.lan.*
import com.wirelessalien.zipxtract.nativeui.*
import com.wirelessalien.zipxtract.service.NativeFileService
import com.wirelessalien.zipxtract.service.SafeArchiveService
import com.wirelessalien.zipxtract.service.SafeExtractionService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.io.File
import java.util.Locale

/** The browser and full-screen search run the same file-operation dialogs and services. */
abstract class FileActionActivity : Activity() {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected val colors by lazy { Palette(this) }
    protected val openDialogs = mutableSetOf<Dialog>()
    protected val popups by lazy { NativePopups(this) }
    internal val directoryBookmarks by lazy { DirectoryBookmarks(getSharedPreferences("native_ui", MODE_PRIVATE)) }

    protected abstract fun storageRoots(): List<File>
    protected abstract fun onFileOperationStarted()

    override fun onDestroy() {
        popups.dismiss()
        openDialogs.toList().forEach { if (it is MotionDialog) it.dispose() else it.dismiss() }
        scope.cancel()
        super.onDestroy()
    }

    protected fun fileOperation(action: String, start: File, paths: List<String>) {
        if (paths.isEmpty()) return
        folderPicker(start) { startFileJob(action, paths, it) }
    }

    private var stationMovePending = false

    internal fun moveFromStation(items: List<TransferStation.Item>, destination: File): Boolean {
        if (items.isEmpty() || stationMovePending) return false
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return false
        }
        stationMovePending = true
        scope.launch {
            var confirming = false
            try {
                val request = withContext(Dispatchers.IO) { StationFileMove.prepare(items, destination) }
                if (isFinishing || isDestroyed) return@launch
                if (request.conflicts == 0) {
                    startStationMove(items, destination, request)
                } else {
                    val body = label(
                        "目标路径有${request.conflicts}个同名项目。覆盖会替换同名文件或整个同名文件夹。" +
                            "跳过会保留同名原件和中转站条目。类型不符或路径重叠的项目会保留。" +
                            "两种选择都会移动其余可移动项目。",
                        15f, colors.text
                    )
                    body.setLineSpacing(dp(5).toFloat(), 1f)
                    roundedPanel(
                        "目标路径存在同名项目", body, "覆盖同名项目", true, true,
                        action = { startStationMove(items, destination, request.copy(overwrite = true)) },
                        alternate = "跳过同名项目" to { startStationMove(items, destination, request) },
                        dismissed = { stationMovePending = false }
                    )
                    confirming = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!isFinishing && !isDestroyed) notice(error.message ?: "无法移动所选项目")
            } finally {
                if (!confirming) stationMovePending = false
            }
        }
        return true
    }

    private fun startStationMove(items: List<TransferStation.Item>, destination: File, request: StationFileMove.Request) {
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return
        }
        val dao = FileOperationsDao(this)
        val job = try {
            dao.addFilesForJob(items.map(TransferStation.Item::path))
        } catch (error: Exception) {
            notice(error.message ?: "无法登记移动任务")
            return
        }
        val ids = items.mapTo(hashSetOf(), TransferStation.Item::id)
        var started = false
        try {
            if (TransferStation.begin(ids, job, request)) {
                started = startPreparedFileJob("move", job, ids.size, destination)
            } else {
                notice("中转站中的项目已变化，请重新拖动")
            }
        } finally {
            if (!started) {
                TransferStation.finish(job)
                dao.deleteFilesForJob(job)
            }
        }
    }

    private fun isLocalArchivePath(path: String): Boolean =
        CategoryCatalog.matches("压缩包", File(path).name) &&
            runCatching { AndroidFolderAccess.file(path).isFile }.getOrDefault(false)

    protected fun showBatchExtraction(paths: List<String>, onStarted: () -> Unit) {
        if (paths.isEmpty()) return
        val anchor = window.decorView.getTag(R.id.native_menu_anchor) as? View
        scope.launch {
            if (!withContext(Dispatchers.IO) { paths.all(::isLocalArchivePath) }) {
                notice("所选压缩包不可用")
                return@launch
            }
            if (isFinishing || isDestroyed || anchor?.isAttachedToWindow == false) return@launch
            anchor?.menuAnchor()
            popups.showRows("解压 ${paths.size} 个选中项", listOf(
                NativePopups.Row("解压到当前路径"), NativePopups.Row("智能解压")
            )) { choice ->
                val mode = if (choice == 0) ExtractionMode.CURRENT else ExtractionMode.SMART
                if (startBatchExtraction(paths, mode, null)) onStarted()
            }
        }
    }

    private fun startBatchExtraction(paths: List<String>, mode: ExtractionMode, password: String?): Boolean {
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return false
        }
        val dao = FileOperationsDao(this)
        val job = dao.addFilesForJob(paths)
        ActiveOperation.start("解压文件", "${paths.size} 个项目")
        try {
            ContextCompat.startForegroundService(this, Intent(this, SafeExtractionService::class.java)
                .putExtra(S.EXTRA_JOB_ID, job).putExtra(S.EXTRA_PASSWORD, password)
                .putExtra(SafeExtractionService.EXTRA_BATCH, true)
                .putExtra(SafeExtractionService.EXTRA_MODE, mode.name))
        } catch (error: Exception) {
            dao.deleteFilesForJob(job)
            EventBus.emit(AppEvent.ExtractionError(error.message ?: "无法启动解压"))
            return false
        }
        onFileOperationStarted()
        return true
    }

    protected fun showBatchExtractionResult(result: AppEvent.ExtractionBatchFinished) {
        val summary = result.summary()
        if (result.failures.isEmpty()) {
            notice(summary)
            return
        }
        val details = result.failures.take(8).joinToString("\n") { "${File(it.path).name} · ${it.reason}" }
        val more = (result.failures.size - 8).takeIf { it > 0 }?.let { "\n另有 ${it} 个压缩包未完成" }.orEmpty()
        val locked = result.failures.filter { it.passwordRequired }.map { it.path }
        if (locked.isEmpty() || result.cancelled) {
            errorDialog(summary, details + more)
            return
        }
        messagePanel(summary, details + more, "输入密码重试", false) {
            val field = edit("输入压缩包密码").apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            nativePrompt("重试 ${locked.size} 个压缩包", field, "解压") {
                startBatchExtraction(locked, result.mode, field.text.toString())
            }
        }
    }

    protected fun confirmDelete(paths: List<String>, folder: File) {
        if (paths.isEmpty()) return
        messagePanel("删除 ${paths.size} 个项目？", FilePrompts.deletion(paths), "删除", true) {
            startFileJob("delete", paths, folder)
        }
    }

    protected fun addPhotoTimeSyncAction(actions: MutableList<Pair<String, () -> Unit>>, files: List<File>) {
        if (files.none { MediaFacts.isExifPhotoCandidate(it) && !it.isDirectory }) return
        actions += PhotoTimeSync.TITLE to {
            messagePanel(
                PhotoTimeSync.TITLE,
                "用每张照片的 EXIF 拍摄时间更新它的文件修改时间，保留照片内容和 EXIF。\n\n" +
                    "缺少时区时使用手机当前时区。非照片和没有有效拍摄时间的文件会跳过。",
                "同步",
                false
            ) {
                startFileJob(PhotoTimeSync.ACTION, files.map { it.path })
            }
        }
    }

    private val lan by lazy { (application as App).lan }
    private var lanUiResumed = false
    private var foldDetected = false
    private var incomingDialog: MotionDialog? = null
    private var displayedOffer: LanReceiver.Offer? = null
    private var deviceChooser: MotionDialog? = null
    private var chooserVisibility: ((Boolean) -> Unit)? = null
    private var lanStarted = false

    protected fun releaseMigration(file: File) {
        lan.release { BookMigration.discard(file) }
    }

    protected fun transferPanel(): View = LanTransferPanel(this, colors, lan::cancel, lan::dismiss).also { panel ->
        scope.launch {
            combine(lan.sending, lan.receiving, ::Pair).collect { (sending, receiving) ->
                panel.render(sending, receiving)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lan.enter(LanDevice.current(this, foldDetected))
        lanStarted = true
        chooserVisibility?.invoke(true)
    }

    override fun onStop() {
        lanStarted = false
        chooserVisibility?.invoke(false)
        lan.leave()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        AndroidFolderAccess.refreshAccess()
        lanUiResumed = true
        lan.update(LanDevice.current(this, foldDetected))
        showIncoming(lan.pending.value)
    }

    override fun onPause() {
        lanUiResumed = false
        incomingDialog?.dispose()
        incomingDialog = null
        displayedOffer = null
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch { lan.pending.collect { if (lanUiResumed) showIncoming(it) } }
        scope.launch {
            WindowInfoTracker.getOrCreate(this@FileActionActivity).windowLayoutInfo(this@FileActionActivity).collect { info ->
                if (!foldDetected && info.displayFeatures.any { it is FoldingFeature }) {
                    foldDetected = true
                    if (lanUiResumed) lan.update(LanDevice.current(this@FileActionActivity, hasFold = true))
                }
            }
        }
    }

    private fun lanForm(page: DialogPage): LinearLayout {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(22))
        }
        val width = if (resources.configuration.screenWidthDp > 860) dp(860) else -1
        page.body.addView(ScrollView(this).apply {
            isFillViewport = true
            val frame = FrameLayout(this@FileActionActivity)
            frame.addView(content, FrameLayout.LayoutParams(width, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(frame, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -1))
        return content
    }

    private fun LinearLayout.lanRow(view: View) {
        addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private val transferSelection by lazy { lastNonConfigurationInstance as? TransferSelection ?: TransferSelection() }

    override fun onRetainNonConfigurationInstance(): Any = transferSelection

    protected fun bindSelection(saved: List<String>?, refresh: () -> Unit): MutableSet<String> {
        if (lastNonConfigurationInstance == null && saved != null) transferSelection.addAll(saved)
        scope.launch { transferSelection.delivered.collect { refresh() } }
        return transferSelection
    }

    protected fun showLanSend(
        files: List<File>,
        selectedPaths: Collection<String> = emptyList(),
        onRelease: (() -> Unit)? = null
    ) {
        if (isDestroyed || isFinishing) {
            lan.release(onRelease)
            return
        }
        if (files.isEmpty()) {
            lan.release(onRelease)
            errorDialog("局域网传输", "请选择文件或文件夹。")
            return
        }
        if (lan.sending.value?.active == true) {
            lan.release(onRelease)
            notice("已有发送任务正在进行")
            return
        }
        if (deviceChooser != null) {
            lan.release(onRelease)
            notice("正在选择接收设备")
            return
        }
        val onDelivered = transferSelection.receipt(selectedPaths)
        val page = fullDialog("选择接收设备")
        deviceChooser = page.dialog
        val content = lanForm(page)
        var discovery: LanDiscovery? = null
        var dismissed = false
        var chosen = false
        var pendingRelease = onRelease
        var networkPeers = emptyList<LanPeer>()
        var unavailable = false
        var searchRound = 0
        lateinit var startSearch: () -> Unit
        fun retryButton() = primary("重新搜索") {
            if (!dismissed && !chosen) {
                lan.retryDiscovery()
                startSearch()
                notice("正在重新搜索有线和无线设备")
            }
        }
        data class Target(val device: LanDevice, val link: LanLink, val directUsb: Boolean, val send: () -> Boolean)
        fun render() {
            if (dismissed || chosen) return
            content.removeAllViews()
            val usb = lan.usbStatus.value
            val peers = listOfNotNull(usb.peer, lan.desktopPeer.value).map { peer ->
                Target(peer.device, LanLink.WIRED, true) { lan.send(files, peer, pendingRelease, onDelivered) }
            } + networkPeers.map { peer ->
                Target(peer.device, peer.route.link, false) { lan.send(files, peer, pendingRelease, onDelivered) }
            }
            if (peers.isEmpty()) {
                val title = if (unavailable && usb.hint == null) "暂时无法发现设备" else "正在搜索接收设备"
                content.lanRow(emptyState(title, usb.hint ?: "请让两台设备打开 FileDoctorC，连接同一局域网，或通过 USB 数据线连接并授权。", "transferDiscovery"))
                content.lanRow(retryButton())
                return
            }
            usb.hint?.let { content.lanRow(label(it, 13f, colors.secondary)) }
            val columns = (minOf(resources.configuration.screenWidthDp, 860) / 154).coerceIn(1, 5)
            peers.chunked(columns).forEach { group ->
                val row = LinearLayout(this)
                group.forEach { peer ->
                    val button = lanDeviceButton(this, peer.device, peer.link, peer.directUsb) {
                        if (!chosen) {
                            chosen = true
                            val started = peer.send()
                            if (started) pendingRelease = null
                            page.dialog.close { if (!started) notice("已有发送任务正在进行") }
                        }
                    }
                    row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        setMargins(dp(4), 0, dp(4), 0)
                    })
                }
                repeat(columns - group.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
                content.lanRow(row)
            }
            content.lanRow(retryButton())
        }
        startSearch = {
            val token = ++searchRound
            discovery?.close()
            discovery = null
            unavailable = false
            networkPeers = emptyList()
            render()
            scope.launch {
                try {
                    val own = lan.ownFingerprint()
                    if (!dismissed && token == searchRound) discovery = LanDiscovery(this@FileActionActivity, own) { peers ->
                        if (token == searchRound) { networkPeers = peers; render() }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (token == searchRound) { unavailable = true; render() }
                }
            }
        }
        chooserVisibility = { visible ->
            if (visible && !chosen && !dismissed) startSearch()
            else {
                ++searchRound
                discovery?.close()
                discovery = null
            }
        }
        val desktopUpdates = scope.launch { lan.desktopPeer.collect { render() } }
        val usbUpdates = scope.launch { lan.usbStatus.collect { render() } }
        page.dialog.setOnDismissListener {
            dismissed = true
            desktopUpdates.cancel()
            usbUpdates.cancel()
            discovery?.close()
            if (deviceChooser === page.dialog) {
                deviceChooser = null
                chooserVisibility = null
            }
            lan.release(pendingRelease)
            pendingRelease = null
            openDialogs.remove(page.dialog)
        }
        sizeDialog(page)
        page.dialog.show()
        if (lanStarted) startSearch()
    }

    private fun showIncoming(offer: LanReceiver.Offer?) {
        if (displayedOffer === offer) return
        incomingDialog?.dispose()
        incomingDialog = null
        displayedOffer = offer
        if (offer == null || offer.decision.isDone || isFinishing || isDestroyed) return
        val folders = ComputerReceiveFolder(getSharedPreferences("native_ui", MODE_PRIVATE))
        val selection = folders.resolve(storageRoots(), offer.shape)
        folders.autoReceive(offer.shape, selection)?.let { target ->
            if (lan.accept(offer, target)) return
        }
        var folder = selection.folder
        val page = fullDialog("接收 ${offer.description}")
        val content = lanForm(page)
        incomingDialog = page.dialog
        content.lanRow(label("${offer.alias} · ${offer.peer}", 16f, colors.text, true))
        val summary = offer.preview.joinToString("\n") { "${it.name} · ${it.size?.let(::size) ?: "文件夹"}" }
        val more = (offer.rootCount - offer.preview.size).takeIf { it > 0 }?.let { "\n另有 $it 个根项目" }.orEmpty()
        content.lanRow(label(summary + more, 15f, colors.secondary))
        val fromComputer = offer.shape == LanShape.PC
        selection.warning?.let { content.lanRow(label(it, 14f, colors.text, true)) }
        content.lanRow(pathRow(if (fromComputer) "本次保存到" else "保存到", folder) { folder = it })
        if (fromComputer) content.lanRow(label("本次更换目录不会修改电脑接收默认目录。", 13f, colors.secondary))
        val actions = LinearLayout(this)
        val reject = primary("拒绝") { page.dialog.close { offer.decision.complete(null) } }
        val accept = primary("保存到此处并接收") {
            val target = folders.writable(folder, storageRoots())
            if (target == null) {
                notice("目录不可用，请重新选择可写的保存位置")
            } else {
                page.dialog.close {
                    if (lan.accept(offer, target)) folders.rememberAccepted(offer.shape, target)
                }
            }
        }
        actions.addView(reject, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(8) })
        actions.addView(accept, LinearLayout.LayoutParams(0, dp(52), 2f))
        content.lanRow(actions)
        page.dialog.onBackAction = {
            page.dialog.close { offer.decision.complete(null) }
            true
        }
        page.dialog.setOnDismissListener { openDialogs.remove(page.dialog) }
        sizeDialog(page)
        page.dialog.show()
    }

    private fun startFileJob(action: String, paths: List<String>, destination: File? = null) {
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return
        }
        val dao = FileOperationsDao(this)
        val job = dao.addFilesForJob(paths)
        if (!startPreparedFileJob(action, job, paths.size, destination)) dao.deleteFilesForJob(job)
    }

    protected fun startPreparedFileJob(action: String, job: String, count: Int, destination: File?): Boolean {
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return false
        }
        ActiveOperation.start(when (action) {
            "move" -> "移动文件"
            "delete" -> "删除文件"
            PhotoTimeSync.ACTION -> PhotoTimeSync.TITLE
            else -> "复制文件"
        }, "$count 个项目")
        try {
            ContextCompat.startForegroundService(this, Intent(this, NativeFileService::class.java)
                .putExtra("job", job).putExtra("operation", action).putExtra("destination", destination?.path))
        } catch (error: Exception) {
            EventBus.emit(AppEvent.ArchiveError(error.message ?: "无法启动文件操作"))
            return false
        }
        onFileOperationStarted()
        return true
    }

    protected fun showInfoPanel(file: File, onLocation: () -> Unit) {
        fun show(metadata: File) {
            if (isFinishing || isDestroyed) return
            val directory = metadata.isDirectory
            val dialog = FileInfoPanel.show(this, metadata, fileArt(metadata, directory),
                if (directory) "文件夹" else size(metadata.length()), onLocation)
            openDialogs.add(dialog)
            dialog.setOnDismissListener { openDialogs.remove(dialog) }
        }
        if (!AndroidFolderAccess.remote(file)) {
            show(file)
            return
        }
        scope.launch {
            try {
                val metadata = withContext(Dispatchers.IO) { AndroidFolderAccess.statForDisplay(file) }
                if (metadata == null) notice("文件已移动或当前无法读取")
                else show(metadata)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                notice(failure.message ?: "无法读取文件信息")
            }
        }
    }

    protected fun newFile(parent: File, done: () -> Unit) {
        val field = edit("文件名（含扩展名）")
        nativePrompt("新建文件", field, "创建") {
            val name = field.text.toString()
            Thread {
                val outcome = runCatching { FileManagerKernel.createFile(parent, name) }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) outcome.onSuccess { done() }
                        .onFailure { notice(it.message ?: "创建失败") }
                }
            }.start()
        }
    }
    protected fun newFolder(parent:File,done:()->Unit){val field=edit("文件夹名称");nativePrompt("新建文件夹",field,"创建"){runCatching{FileManagerKernel.createFolder(parent,field.text.toString())}.onSuccess{done()}.onFailure{notice(it.message?:"创建失败")}}}

    protected fun cancelTask(){sendBroadcast(Intent(BroadcastConstants.ACTION_CANCEL_OPERATION).setPackage(packageName));notice("正在取消，剩余源文件保留")}
    protected fun fileArt(f:File,directory:Boolean=f.isDirectory)=when{directory->"folder";CategoryCatalog.matches("压缩包",f.name)->"archive";CategoryCatalog.matches("图片",f.name)->"image";CategoryCatalog.matches("视频",f.name)->"video";CategoryCatalog.matches("音乐",f.name)->"music";CategoryCatalog.matches("安装包",f.name)->"apk";else->"document"}
    protected fun size(bytes:Long):String{if(bytes<1024)return "$bytes B";val units=arrayOf("KB","MB","GB","TB");var n=bytes.toDouble()/1024;var i=0;while(n>=1024&&i<units.lastIndex){n/=1024;i++};return String.format(Locale.getDefault(),"%.2f %s",n,units[i])}
    protected fun shareFiles(files:List<File>){scope.launch{
        try{
            val handoff=FileHandoff(this@FileActionActivity)
            fun launchShare(outgoing:Intent){startActivity(Intent.createChooser(outgoing,"分享文件").apply{
                clipData=outgoing.clipData;addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })}
            val outgoing=withContext(Dispatchers.IO){handoff.shareIntent(files)}?:return@launch
            try{launchShare(outgoing)}catch(_:SecurityException){
                withContext(Dispatchers.IO){handoff.shareIntent(files,preferMediaStore=false)}?.let{launchShare(it)}
            }
        }catch(e:Exception){notice(e.message?:"无法分享")}
    }}
    protected fun renameActionDescription(count: Int) = if (count > 1) "批量重命名" else "重命名"

    protected fun renameFiles(files: List<File>, source: View?) {
        if (files.isEmpty()) return
        if (ActiveOperation.busy()) {
            notice("请等待当前任务完成")
            return
        }
        if (files.size == 1) {
            showSingleRename(files.single())
            return
        }
        BatchRenameDialog.show(this, files, source) { result ->
            completeRename(result.locations)
        }
    }

    protected fun showSingleRename(path: File) {
        val file = AndroidFolderAccess.file(path)
        val field = edit("名称").apply {
            setText(file.name)
            setSelection(0, FilePrompts.selectionEnd(file.name, file.isDirectory))
        }
        nativePrompt("重命名", field, "保存") {
            val wanted = field.text.toString()
            if (wanted == file.name) return@nativePrompt
            Thread {
                val outcome = runCatching {
                    if (file.isDirectory) {
                        val target = FileManagerKernel.rename(file, wanted)
                        BatchRenameEngine.Result(true, if (target == file) 0 else 1, "", false,
                            listOf(BatchRenameEngine.Location(file, target, target, false)))
                    } else MediaStoreRename.renameSingle(applicationContext, file, wanted)
                }
                runOnUiThread {
                    outcome.onSuccess { result ->
                        completeRename(result.locations)
                        if (!result.success) errorDialog("重命名", result.message)
                    }.onFailure {
                        if (!isDestroyed && !isFinishing) notice(it.message ?: "重命名失败")
                    }
                }
            }.apply { isDaemon = true; name = "single-rename" }.start()
        }
    }

    protected fun completeRename(locations: List<BatchRenameEngine.Location>) {
        val moves = locations.mapNotNull { location ->
            location.current?.takeIf { it.path != location.source.path }?.let { location.source.path to it.path }
        }
        if (moves.isEmpty()) return
        val prefs = getSharedPreferences("native_ui", MODE_PRIVATE)
        val editor = prefs.edit()
        fun remap(path: String): String {
            val move = moves.firstOrNull { path == it.first || path.startsWith(it.first + "/") }
            return if (move == null) path else move.second + path.removePrefix(move.first)
        }
        for (key in listOf("favorites", "recent")) {
            val paths = prefs.getStringSet(key, emptySet()).orEmpty().map(::remap).toSet()
            editor.putStringSet(key, paths)
        }
        directoryBookmarks.remap(editor, ::remap)
        ComputerReceiveFolder(prefs).remap(editor, ::remap)
        editor.apply()
        EventBus.emit(AppEvent.RenameComplete(true))
    }

    protected fun notice(message:String){Toast.makeText(this,message,Toast.LENGTH_LONG).show()}
    protected fun errorDialog(title:String,message:String){if(!isFinishing&&!isDestroyed)messagePanel(title,message,"好",false){}}
    protected fun menu(title:String,items:List<String>,checked:Int=-1,action:(Int)->Unit){popups.show(title,items,checked,action)}
    protected fun edit(hint:String)=EditText(this).apply{setSingleLine(true);textSize=16f;setTextColor(colors.text);setHintTextColor(colors.secondary);this.hint=hint;setPadding(dp(16),dp(12),dp(16),dp(12));background=colors.background(colors.surface,dp(15).toFloat())}
    protected fun nativePrompt(title:String,field:EditText,button:String,action:()->Unit){roundedPanel(title,field,button,false,true,action)}
    protected fun messagePanel(title:String,message:String,button:String,danger:Boolean,action:()->Unit){
        val text=label(message,15f,colors.text).apply{setLineSpacing(dp(5).toFloat(),1f)}
        roundedPanel(title,text,button,danger,button!="好",action)
    }
    private fun roundedPanel(
        title: String, body: View, button: String, danger: Boolean, cancel: Boolean,
        action: () -> Unit, alternate: Pair<String, () -> Unit>? = null, dismissed: () -> Unit = {}
    ) {
        val d=MotionDialog(this,R.style.NativeTheme);openDialogs.add(d);d.setOnDismissListener{openDialogs.remove(d);dismissed()}
        val width=minOf(resources.displayMetrics.widthPixels-dp(40),dp(380))
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(24),dp(24),dp(24),dp(16));background=colors.background(colors.page,dp(28).toFloat());clipToOutline=true}
        box.addView(label(title,21f,colors.text,true).apply{maxLines=3;ellipsize=TextUtils.TruncateAt.MIDDLE},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(20)})
        body.measure(View.MeasureSpec.makeMeasureSpec(width-dp(48),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        val scroll=ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(body,FrameLayout.LayoutParams(-1,-2))}
        box.addView(scroll,LinearLayout.LayoutParams(-1,minOf(body.measuredHeight,resources.displayMetrics.heightPixels/2)))
        val buttons=LinearLayout(this).apply{gravity=Gravity.END or Gravity.CENTER_VERTICAL}
        if (cancel) buttons.addView(label(alternate?.first ?: "取消", 15f, colors.text, true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            background = colors.pressable(colors.surface, dp(14).toFloat())
            setOnClickListener { d.close(alternate?.second ?: {}) }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        val alert = if (colors.dark) 0xffffb7b0.toInt() else 0xffae2e26.toInt()
        buttons.addView(label(button, 15f, if (danger) alert else colors.onAccent, true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            background = colors.pressable(if (danger) colors.surface else colors.blue, dp(14).toFloat())
            setOnClickListener { d.close(action) }
        }, LinearLayout.LayoutParams(if (cancel) 0 else dp(92), dp(48), if (cancel) 1f else 0f).apply {
            if (cancel) marginStart = dp(8)
        })
        box.addView(buttons,LinearLayout.LayoutParams(-1,dp(56)).apply{topMargin=dp(18)})
        d.showPanel(box,width,dimAmount=.12f)
    }
    protected fun primary(text:String,click:()->Unit)=label(text,16f,colors.onAccent,true).apply{gravity=Gravity.CENTER;background=colors.pressable(colors.blue,dp(16).toFloat());setOnClickListener{click()};minimumHeight=dp(52);isClickable=true;isFocusable=true}
    protected fun emptyState(title: String, description: String, icon: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(28), dp(24), dp(28))
        val discovery = icon == "transferDiscovery"
        addView(ImageView(context).apply {
            if (!discovery) {
                setPadding(dp(13), dp(13), dp(13), dp(13))
                background = colors.background(colors.selected, dp(19).toFloat())
            }
            setImageDrawable(Art.drawable(context, icon))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, if (discovery) LinearLayout.LayoutParams(dp(92), dp(72)) else LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(label(title, 16f, colors.text, true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        if (description.isNotBlank()) addView(label(description, 13f, colors.secondary).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    protected fun section(parent:LinearLayout,text:String){parent.addView(label(text,14f,colors.secondary),LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(8)})}
    protected data class DialogPage(val dialog:MotionDialog,val body:LinearLayout,val outer:LinearLayout)
    protected fun fullDialog(title:String):DialogPage{
        val d=MotionDialog(this,R.style.NativeTheme,true)
        openDialogs.add(d);d.setOnDismissListener{openDialogs.remove(d)}
        val outer=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(colors.page)}
        val head=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),0,dp(18),0)}
        head.addView(iconButton("back","返回"){d.onBackPressed()},LinearLayout.LayoutParams(dp(48),dp(56)))
        head.addView(label(title,20f,colors.text,true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            ViewCompat.setAccessibilityHeading(this, true)
        }, LinearLayout.LayoutParams(0,dp(60),1f).apply { marginStart = dp(6) })
        outer.addView(head);val body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};outer.addView(body,LinearLayout.LayoutParams(-1,0,1f));d.motionContent=outer;d.setContentView(outer)
        return DialogPage(d,body,outer)
    }
    protected fun sizeDialog(d:DialogPage){d.dialog.window?.apply{setLayout(-1,-1);setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));setDimAmount(0f);setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);WindowCompat.setDecorFitsSystemWindows(this,false);WindowCompat.getInsetsController(this,decorView).apply{isAppearanceLightStatusBars=!colors.dark;isAppearanceLightNavigationBars=!colors.dark}}
        ViewCompat.setOnApplyWindowInsetsListener(d.outer){v,insets->if(!d.dialog.layoutFrozen){val a=insets.getInsets(WindowInsetsCompat.Type.systemBars());val ime=insets.getInsets(WindowInsetsCompat.Type.ime());v.setPadding(a.left,a.top,a.right,maxOf(a.bottom,ime.bottom))};insets};ViewCompat.requestApplyInsets(d.outer)
    }
    protected fun pathRow(title:String,initial:File,changed:(File)->Unit):View{
        var current=initial
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(16),dp(14),dp(8),dp(14));background=colors.background(colors.surface,dp(18).toFloat())}
        val words=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};if(title.isNotBlank())words.addView(label(title,15f,colors.text,true))
        val value=label(displayPath(current),15f,colors.secondary).apply{id=R.id.archive_path;maxLines=1;ellipsize=TextUtils.TruncateAt.MIDDLE};words.addView(value,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
        row.addView(words,LinearLayout.LayoutParams(0,-2,1f));row.addView(iconButton("chevron","选择其他路径"){row.performClick()},LinearLayout.LayoutParams(dp(44),dp(44)))
        row.setOnClickListener{folderPicker(current){current=it;value.text=displayPath(it);changed(it)}};return row
    }
    protected fun displayPath(file:File):String{val root=Environment.getExternalStorageDirectory().path;val path=AndroidFolderAccess.displayFile(file).path;return if(path.startsWith(root))"内部存储"+path.removePrefix(root)else path}
    protected fun folderPicker(start:File,chosen:(File)->Unit) =
        browsePicker(start, null) { folder, _ -> chosen(folder) }

    protected fun pickArchiveFiles(start: File, archive: File, chosen: (List<File>) -> Unit) =
        browsePicker(start, archive) { _, files -> chosen(files) }

    private fun browsePicker(start: File, archive: File?, chosen: (File, List<File>) -> Unit) {
        var current = if (AndroidFolderAccess.isProtected(start) || start.isDirectory) AndroidFolderAccess.displayFile(start)
            else Environment.getExternalStorageDirectory()
        val pickingFiles = archive != null
        val selected = linkedSetOf<File>()
        data class PickerEntry(val file: File, val directory: Boolean)
        val dialog=fullDialog(if (pickingFiles) "选择要移入压缩包的文件" else "选择保存位置")
        val path=label(displayPath(current),13f,colors.secondary).apply{id=R.id.picker_path;setPadding(dp(22),dp(10),dp(22),dp(10));maxLines=2}
        dialog.body.addView(path,LinearLayout.LayoutParams(-1,-2))
        val buttons=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(16),0,dp(16),0)}
        val up=label("上一级",14f,colors.blue).apply{gravity=Gravity.CENTER;setPadding(dp(10),0,dp(10),0)}
        val storage=label("存储位置",14f,colors.blue).apply{gravity=Gravity.CENTER;setPadding(dp(10),0,dp(10),0)}
        val create=label("新建文件夹",14f,colors.blue).apply{gravity=Gravity.CENTER;setPadding(dp(10),0,dp(10),0)}
        buttons.addView(up,LinearLayout.LayoutParams(0,dp(48),1f));buttons.addView(storage,LinearLayout.LayoutParams(0,dp(48),1f))
        if (!pickingFiles) buttons.addView(create,LinearLayout.LayoutParams(0,dp(48),1f))
        dialog.body.addView(buttons)
        val status = label("", 13f, colors.secondary).apply { setPadding(dp(22), dp(8), dp(22), dp(8)) }
        dialog.body.addView(status, LinearLayout.LayoutParams(-1, -2))
        val authorize = primary("授权访问Android/data") { AndroidFolderAccess.requestAccess(this) }.apply { visibility = View.GONE }
        dialog.body.addView(authorize, LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(dp(22), 0, dp(22), dp(8)) })
        val list=ListView(this).apply{divider=null;setPadding(dp(12),0,dp(12),0)};dialog.body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        var contents = listOf<PickerEntry>()
        var listing: Job? = null
        var writable = false
        val submit = primary(if (pickingFiles) "移入压缩包" else "选择此文件夹") {
            if ((pickingFiles && selected.isNotEmpty()) || (!pickingFiles && writable)) {
                val folder = AndroidFolderAccess.file(current)
                val files = selected.toList()
                dialog.dialog.close { chosen(folder, files) }
            }
        }.apply { id = R.id.picker_choose; isEnabled = false }
        val adapter = object : BaseAdapter() {
            override fun getCount() = contents.size
            override fun getItem(position: Int) = contents[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, view: View?, parent: ViewGroup): View {
                val (file, folder) = getItem(position)
                return LinearLayout(this@FileActionActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(15), dp(12), dp(15), dp(12))
                    minimumHeight = dp(68)
                    addView(ImageView(context).apply { setImageDrawable(Art.drawable(context, fileArt(file, folder))) },
                        LinearLayout.LayoutParams(dp(40), dp(40)))
                    addView(label(file.name, 17f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })
                    if (!folder) addView(ImageView(context).apply {
                        val checked = file in selected
                        setImageDrawable(Art.drawable(context, if (checked) "check" else "circle"))
                        contentDescription = if (checked) "已选择" else "未选择"
                    }, LinearLayout.LayoutParams(dp(22), dp(22)))
                }
            }
        }
        list.adapter = adapter
        val positions = mutableMapOf<File, Pair<Int, Int>>()
        fun remember() {
            list.getChildAt(0)?.let { positions[current] = list.firstVisiblePosition to it.top }
        }
        fun refresh() {
            listing?.cancel()
            val folder = current
            val roots = storageRoots()
            path.text = displayPath(folder)
            status.text = "正在读取…"
            status.visibility = View.VISIBLE
            authorize.visibility = View.GONE
            writable = false
            create.isEnabled = false
            submit.isEnabled = pickingFiles && selected.isNotEmpty()
            contents = emptyList()
            adapter.notifyDataSetChanged()
            listing = scope.launch {
                val (entries, canWrite, message) = withContext(Dispatchers.IO) {
                    val selectedFolder = AndroidFolderAccess.file(folder)
                    val listResult = runCatching {
                        AndroidFolderAccess.listForDisplay(selectedFolder) ?: throw java.io.IOException("目录不可读取")
                    }
                    val remoteListing = listResult.isSuccess && AndroidFolderAccess.remote(selectedFolder)
                    val rows = listResult.getOrNull().orEmpty().mapNotNull { file ->
                        runCatching {
                            val directory = file.isDirectory
                            if ((directory || pickingFiles && file != archive && file.isFile && !file.name.startsWith('.')) &&
                                (remoteListing || !ArchiveSafety.isLink(file))) PickerEntry(file, directory) else null
                        }.getOrNull()
                    }.toMutableList()
                    if (folder.name == "Android" && roots.any { folder.parentFile == it }) {
                        val data = File(folder, "data")
                        if (AndroidFolderAccess.isProtected(data) && rows.none { it.file == data }) {
                            rows += PickerEntry(data, true)
                        }
                    }
                    val ordered = rows.sortedWith(compareBy<PickerEntry> { !it.directory }.thenBy(com.wirelessalien.zipxtract.nativeui.browserOrder()) { it.file.name })
                    val canWrite = listResult.isSuccess &&
                        runCatching { selectedFolder.isDirectory && selectedFolder.canWrite() }.getOrDefault(false)
                    Triple(ordered, canWrite, listResult.exceptionOrNull()?.message)
                }
                if (folder != current || !dialog.dialog.isShowing) return@launch
                if (list.isAttachedToWindow) UiMotion.enter(list, true)
                contents = entries
                writable = canWrite
                create.isEnabled = writable
                submit.isEnabled = if (pickingFiles) selected.isNotEmpty() else writable
                val canAuthorize = AndroidFolderAccess.isProtected(folder) && !AndroidFolderAccess.isAvailable()
                authorize.visibility = if (canAuthorize) View.VISIBLE else View.GONE
                status.text = if (canAuthorize) AndroidFolderAccess.statusMessage() else message.orEmpty()
                status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
                adapter.notifyDataSetChanged()
                val (index, top) = positions[folder] ?: (0 to 0)
                list.setSelectionFromTop(index.coerceAtMost(contents.lastIndex.coerceAtLeast(0)), top)
            }
        }
        fun go(folder: File) { remember(); current = AndroidFolderAccess.displayFile(folder); refresh() }
        fun goUp():Boolean{val parent=current.parentFile?.takeIf{f->storageRoots().any{f.path==it.path||f.path.startsWith(it.path+"/")}}?:return false;go(parent);return true};up.setOnClickListener{goUp()};dialog.dialog.onBackAction={goUp()}
        storage.setOnClickListener{it.menuAnchor();val roots=storageRoots();menu("存储位置",roots.mapIndexed{i,f->if(i==0)"内部存储"else"存储卡 ${f.name}"}){go(roots[it])}}
        create.setOnClickListener{if(writable)newFolder(AndroidFolderAccess.file(current)){remember();refresh()}}
        list.setOnItemClickListener { _, _, position, _ ->
            val (file, folder) = contents[position]
            if (folder) {
                go(file)
            } else {
                val chosenFile = AndroidFolderAccess.file(file)
                if (!selected.add(chosenFile)) selected.remove(chosenFile)
                submit.isEnabled = selected.isNotEmpty()
                submit.text = if (selected.isEmpty()) "移入压缩包" else "移入 ${selected.size} 个文件"
                adapter.notifyDataSetChanged()
            }
        }
        dialog.body.addView(submit,LinearLayout.LayoutParams(-1,dp(52)).apply{setMargins(dp(22),dp(12),dp(22),dp(20))})
        val observer = AndroidFolderAccess.observeAccess {
            runOnUiThread {
                if (!dialog.dialog.isShowing || isDestroyed || isFinishing) return@runOnUiThread
                if (!AndroidFolderAccess.isAvailable() && selected.removeAll(AndroidFolderAccess::isProtected)) {
                    submit.text = if (selected.isEmpty()) "移入压缩包" else "移入 ${selected.size} 个文件"
                }
                if (AndroidFolderAccess.isProtected(current) || current.name == "Android") refresh()
            }
        }
        dialog.dialog.setOnDismissListener {
            listing?.cancel()
            observer.close()
            openDialogs.remove(dialog.dialog)
        }
        sizeDialog(dialog);dialog.dialog.show();refresh()
    }

    protected fun createArchive(paths:List<String>){
        if(paths.isEmpty())return
        if(ActiveOperation.busy()){notice("请等待当前任务完成");return}
        archiveForm(paths)
    }

    protected fun editArchiveDefaults(saved: () -> Unit) = archiveForm(emptyList(), saved)

    internal fun createSharedArchive(paths: List<String>, batch: SharedFiles, unavailable: () -> Unit) {
        if (ActiveOperation.busy()) { notice("请等待当前任务完成"); return }
        archiveForm(paths, shared = batch, unavailable = unavailable)
    }

    private fun archiveForm(paths:List<String>, onSaved: (() -> Unit)? = null,
                            shared: SharedFiles? = null, unavailable: (() -> Unit)? = null) {
        val defaults = onSaved != null
        val importedSources = shared != null || paths.any { it.startsWith(File(cacheDir, "imports").path + "/") }
        var submitted = false
        val saved=CreationOptions.load(this)
        var format=saved.format
        var tarFormat=saved.format.takeUnless { it in listOf("7Z", "ZIP") } ?: "TAR_ONLY"
        var output = when {
            shared != null -> SharedFiles.archiveFolder(this, storageRoots())
            importedSources || defaults -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            else -> CreationOptions.sourceDirectory(paths)
        }
        val dialog=fullDialog(if(defaults) "压缩默认选项" else "创建压缩包")
        val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(22),dp(2),dp(22),dp(20))}
        val defaultName = if (shared != null) SharedFiles.archiveName(paths)
            else output.name.takeIf(FileManagerKernel::validName) ?: "文件归档"
        val name = edit("压缩包名称").apply {
            id = R.id.archive_name
            setText(defaultName)
            selectAll()
        }
        if (!defaults) { section(content,"压缩包名称");content.addView(name,LinearLayout.LayoutParams(-1,dp(56))) }
        section(content,"压缩格式")
        val formats=LinearLayout(this).apply{background=colors.background(colors.surface,dp(16).toFloat());setPadding(dp(4),dp(4),dp(4),dp(4))}
        val formatButtons=mutableListOf<TextView>()
        val tarType=label("",14f,colors.blue).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(6),dp(8),dp(6))}
        content.addView(formats,LinearLayout.LayoutParams(-1,dp(52)));content.addView(tarType,LinearLayout.LayoutParams(-1,dp(40)))
        if (!defaults) {
            section(content,"保存位置")
            content.addView(pathRow("",output){output=it})
        }
        section(content,"其他选项")
        fun toggleRow(title:String,idValue:Int,initial:Boolean):Pair<LinearLayout,NativeToggle>{
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(3),0,dp(3))}
            row.addView(label(title,16f),LinearLayout.LayoutParams(0,-2,1f));val toggle=NativeToggle(this).apply{id=idValue;isChecked=initial;accessible(title)};row.addView(toggle,LinearLayout.LayoutParams(dp(60),dp(54)));content.addView(row);return row to toggle
        }
        val passwordToggle=toggleRow("设置密码",R.id.archive_password_toggle,saved.passwordEnabled).second
        val passwordRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;visibility=if(saved.passwordEnabled)View.VISIBLE else View.GONE}
        val password=edit("输入密码").apply{id=R.id.archive_password;isSaveEnabled=false;inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;setText(saved.password)}
        passwordRow.addView(password,LinearLayout.LayoutParams(0,dp(54),1f));var reveal=false
        passwordRow.addView(iconButton("eye","显示或隐藏密码"){reveal=!reveal;password.inputType=InputType.TYPE_CLASS_TEXT or if(reveal)InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD;password.setSelection(password.length())},LinearLayout.LayoutParams(dp(48),dp(48)))
        content.addView(passwordRow);passwordToggle.setOnCheckedChangeListener{_,checked->passwordRow.visibility=if(checked)View.VISIBLE else View.GONE}
        val splitPair=toggleRow("分卷（ZIP）",R.id.archive_split_toggle,saved.split)
        val splitValue=edit("分卷大小，MB").apply{id=R.id.archive_split_mb;inputType=InputType.TYPE_CLASS_NUMBER;setText(saved.splitMb.toString())}
        splitValue.setCompoundDrawablesWithIntrinsicBounds(null,null,SuffixDrawable(this,"MB"),null)
        content.addView(splitValue,LinearLayout.LayoutParams(-1,dp(54)))
        splitPair.second.setOnCheckedChangeListener{_,checked->splitValue.visibility=if(format=="ZIP"&&checked)View.VISIBLE else View.GONE}
        val delete=toggleRow("校验后删除源文件",R.id.archive_delete,saved.delete).second
        var startButton:TextView?=null
        fun deletionText(){startButton?.text=if(defaults)"保存" else if(delete.isChecked)"压缩并删除源文件"else"开始压缩"}
        delete.setOnCheckedChangeListener{_,_->deletionText()}
        if(importedSources){delete.isEnabled=false;delete.isChecked=false}
        fun animateOptions(){/* Form visibility is atomic; there is no retained layout-transition overlay. */}
        fun updateFormat(){
            animateOptions()
            formatButtons.forEachIndexed{i,b->val active=when(i){0->format=="7Z";1->format=="ZIP";else->format !in listOf("7Z","ZIP")};b.background=if(active)colors.background(colors.page,dp(12).toFloat())else null;b.setTextColor(if(active)colors.blue else colors.secondary)}
            tarType.text=if(format in listOf("7Z","ZIP"))""else"选择 TAR 类型 · "+formatLabel(format);tarType.visibility=if(format in listOf("7Z","ZIP"))View.GONE else View.VISIBLE
            splitPair.first.visibility=if(format=="ZIP")View.VISIBLE else View.GONE;splitValue.visibility=if(format=="ZIP"&&splitPair.second.isChecked)View.VISIBLE else View.GONE
            passwordToggle.isEnabled=format in listOf("7Z","ZIP");passwordRow.visibility=if(passwordToggle.isEnabled&&passwordToggle.isChecked)View.VISIBLE else View.GONE
        }
        for((i,text) in listOf("7z","ZIP","TAR").withIndex()){
            val button=label(text,16f,colors.text,true).apply{id=listOf(R.id.archive_format_7z,R.id.archive_format_zip,R.id.archive_format_tar)[i];gravity=Gravity.CENTER;setOnClickListener{format=when(i){0->"7Z";1->"ZIP";else->tarFormat};updateFormat()}}
            formatButtons+=button;formats.addView(button,LinearLayout.LayoutParams(0,-1,1f))
        }
        tarType.setOnClickListener{it.menuAnchor();val keys=listOf("TAR_ONLY","gz","xz","bzip2","lzma","zstd");menu("TAR 类型",keys.map{formatLabel(it)},keys.indexOf(format)){tarFormat=keys[it];format=tarFormat;updateFormat()}}
        updateFormat()
        val scroll=ScrollView(this).apply{isFillViewport=false;clipToPadding=false};scroll.addView(content)
        dialog.body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        fun currentOptions() = CreationOptions(
            format, passwordToggle.isChecked, password.text.toString(), splitPair.second.isChecked,
            splitValue.text.toString().toLongOrNull()?.takeIf { it in 1..1048576 } ?: saved.splitMb,
            if (importedSources) saved.delete else delete.isChecked
        )
        val start=primary("开始压缩"){
            val archiveName=name.text.toString().trim()
            if(!defaults && !FileManagerKernel.validName(archiveName)){name.error="名称不能含路径分隔符";return@primary}
            if(passwordToggle.isChecked&&passwordToggle.isEnabled&&password.text.isEmpty()){password.error="请输入密码，或关闭密码选项";return@primary}
            val splitMb=splitValue.text.toString().toLongOrNull()?:0
            if(format=="ZIP"&&splitPair.second.isChecked&&(splitMb<1||splitMb>1048576)){splitValue.error="请输入 1—1048576 MB";return@primary}
            val options=currentOptions()
            if (onSaved != null) {
                runCatching { CreationOptions.save(this, saved, options) }
                    .onSuccess { dialog.dialog.close { onSaved() } }
                    .onFailure { notice("无法保存压缩设置") }
            } else {
                if (shared != null) {
                    if (output == Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        && !output.exists()) runCatching { output.mkdirs() }
                    if (SharedFiles.writable(output, storageRoots()) == null) {
                        unavailable?.invoke()
                        return@primary
                    }
                }
                dialog.dialog.close {
                    submitted = startArchive(paths, archiveName, output,
                        options.copy(delete = !importedSources && delete.isChecked), shared)
                }
            }
        }.apply{id=R.id.archive_start}
        startButton=start;deletionText()
        dialog.body.addView(start,LinearLayout.LayoutParams(-1,dp(54)).apply{setMargins(dp(22),dp(12),dp(22),dp(20))})
        if (!defaults) dialog.dialog.setOnDismissListener {
            if (shared != null && !submitted) lan.release(shared::discardCopies)
            openDialogs.remove(dialog.dialog)
            runCatching { CreationOptions.save(this, saved, currentOptions()) }
                .onFailure { notice("无法保存压缩设置") }
        }
        sizeDialog(dialog);dialog.dialog.show()
    }
    protected fun formatLabel(format:String)=when(format){"7Z"->"7z";"ZIP"->"ZIP";"TAR_ONLY"->"TAR";"bzip2"->"TAR.BZ2";"zstd"->"TAR.ZST";else->"TAR.${format.uppercase()}"}
    private fun startArchive(paths:List<String>,name:String,output:File,options:CreationOptions,
                             shared: SharedFiles? = null): Boolean {
        if(ActiveOperation.busy()){notice("请等待当前任务完成");return false}
        val dao = FileOperationsDao(this)
        val job = runCatching { dao.addFilesForJob(paths) }.getOrElse {
            notice("无法保存压缩任务")
            return false
        }
        shared?.handOffArchive(job)
        ActiveOperation.start("创建 ${if(options.format in listOf("7Z","ZIP"))options.format else formatLabel(options.format)} 压缩包",name)
        val request = Intent(this,SafeArchiveService::class.java).apply {
            putExtra(S.EXTRA_JOB_ID,job);putExtra(S.EXTRA_ARCHIVE_NAME,name);putExtra(S.EXTRA_DESTINATION_PATH,output.path)
            putExtra(SafeArchiveService.EXTRA_FORMAT,options.format);putExtra(SafeArchiveService.EXTRA_DELETE,options.delete)
            putExtra(S.EXTRA_PASSWORD,if(options.passwordEnabled&&options.format in listOf("7Z","ZIP"))options.password else null)
            putExtra(S.EXTRA_SPLIT_SIZE,if(options.format=="ZIP"&&options.split)options.splitMb*1024*1024 else 0)
        }
        try {
            ContextCompat.startForegroundService(this, request)
        } catch (_: Exception) {
            SharedFiles.finishArchive(job)
            runCatching { dao.deleteFilesForJob(job) }
            EventBus.emit(AppEvent.ArchiveError("无法启动压缩任务"))
            return false
        }
        onFileOperationStarted()
        return true
    }
}
