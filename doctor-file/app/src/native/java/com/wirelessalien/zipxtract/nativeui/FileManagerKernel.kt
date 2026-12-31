/* Modified 2026-11-03. GPL-3.0-or-later. */
package com.wirelessalien.zipxtract.nativeui

import com.wirelessalien.zipxtract.helper.ArchiveSafety
import java.io.File
import java.io.IOException

object FileManagerKernel {
    fun validName(value:String):Boolean=value.isNotBlank() && value!="." && value!=".." && value.none{it=='/'||it=='\\'||it=='\u0000'}
    fun rename(file:File,name:String):File {
        require(validName(name)){"名称不能包含路径分隔符"}
        val source=AndroidFolderAccess.file(file)
        val target=AndroidFolderAccess.child(source.parentFile ?: throw IOException("不能重命名根目录"),name)
        if(target.exists())throw IOException("同名文件已存在")
        if(ArchiveSafety.isLink(source)||!source.renameTo(target))throw IOException("无法重命名，请检查权限")
        return target
    }
    fun createFile(parent: File, name: String): File {
        require(validName(name)) { "文件名无效" }
        return AndroidFolderAccess.child(parent, name).apply {
            if (!createNewFile()) throw IOException("已有同名文件或文件夹，未覆盖")
        }
    }
    fun createFolder(parent:File,name:String):File {
        require(validName(name)){"文件夹名称无效"}
        return AndroidFolderAccess.child(parent,name).apply{if(!mkdir())throw IOException("无法创建文件夹，可能同名目录已存在")}
    }
    fun copyOrMove(paths:List<String>,destination:File,move:Boolean,check:()->Unit={},
                   onCreated:(File)->Unit={},progress:(Int)->Unit={}):List<String> {
        val rootDirectory=AndroidFolderAccess.file(destination)
        val plan=ArchiveSafety.capture(paths,check);plan.assertOutputOutsideSources(rootDirectory)
        if(!rootDirectory.isDirectory)throw IOException("目标目录不可用")
        if(plan.roots.map{it.name}.distinct().size!=plan.roots.size)throw IOException("选择项存在同名，请分开操作")
        val targets=plan.roots.associateWith{AndroidFolderAccess.child(rootDirectory,it.name)}
        if(targets.values.any{it.exists()})throw IOException("目标存在同名项目，未覆盖任何文件")
        val stage = AndroidFolderAccess.child(rootDirectory, ".FileDoctorC-copy-" + java.util.UUID.randomUUID())
        if (!stage.mkdir()) throw IOException("无法创建复制临时目录")
        val created = mutableListOf<File>()
        try {
            copyInto(plan, stage, check, { created.add(it); onCreated(it) }, progress)
            check()
            // Publish one verified root at a time. Never replace a late conflict.
            for ((root, dst) in targets) {
                check()
                val ready = AndroidFolderAccess.child(stage, root.name)
                AndroidFolderAccess.move(ready, dst, replace = false)
            }
        } finally {
            // Only remove this job's known temporary entries, never a destination or an unknown subtree.
            for (file in created.asReversed()) runCatching {
                if (file.canonicalFile == file.absoluteFile && !ArchiveSafety.isLink(file)) file.delete()
            }
            runCatching { stage.delete() }
        }
        progress(100)
        return if (move) plan.deleteVerifiedSources(check, retainingOnInterruption = true) else emptyList()
    }

    internal fun copyInto(plan: ArchiveSafety, rootDirectory: File, check: () -> Unit,
                          onCreated: (File) -> Unit = {}, progress: (Int) -> Unit) {
        val targets = plan.roots.associateWith { AndroidFolderAccess.child(rootDirectory, it.name) }
        for((index,entry) in plan.entries.withIndex()){
            check()
            val root=plan.roots.first{entry.file==it||entry.file.path.startsWith(it.path+File.separator)}
            val targetRoot=targets.getValue(root)
            val target=if(entry.file==root)targetRoot else AndroidFolderAccess.child(targetRoot,entry.file.relativeTo(root).path)
            if(entry.directory){
                if(!target.mkdir())throw IOException("无法创建目标目录")
                onCreated(target)
            }
            else {
                val privileged = AndroidFolderAccess.remote(target)
                if (!privileged) {
                    if (!target.createNewFile()) throw IOException("目标文件冲突")
                    onCreated(target)
                }
                AndroidFolderAccess.input(entry.file).use{input->AndroidFolderAccess.output(target, exclusive = privileged).use{output->
                    if (privileged) onCreated(target)
                    val buffer=ByteArray(65536)
                    var remaining = entry.size
                    while (true) {
                        check()
                        val n = input.read(buffer)
                        if (n < 0) break
                        remaining -= n
                        if (remaining < 0) throw ArchiveSafety.SourceReadChanged(entry.file)
                        output.write(buffer, 0, n)
                    }
                    if (remaining != 0L) throw ArchiveSafety.SourceReadChanged(entry.file)
                    output.fd.sync()
                }}
                if(AndroidFolderAccess.input(target).use{ArchiveSafety.digest(it,check)}!=entry.hash)throw IOException("复制校验失败，源文件已保留")
                target.setLastModified(entry.modified)
            }
            progress(((index + 1L) * 95 / plan.entries.size).toInt())
        }
        plan.assertUnchanged(check)
    }
    fun delete(paths:List<String>,check:()->Unit={}):List<String> = ArchiveSafety.capture(paths,check).deleteVerifiedSources(check)
}
