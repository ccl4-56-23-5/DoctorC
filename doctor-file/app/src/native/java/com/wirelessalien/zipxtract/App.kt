package com.wirelessalien.zipxtract
import android.app.Application
import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import com.wirelessalien.zipxtract.lan.LanForeground
import com.wirelessalien.zipxtract.nativeui.ActiveOperation
import com.wirelessalien.zipxtract.nativeui.TransferScreen
class App:Application(){
    internal val lan by lazy { LanForeground(this) }
    internal val transferScreen = TransferScreen(this)
    override fun onCreate(){
        super.onCreate()
        ActiveOperation.init(this)
        AndroidFolderAccess.initialize(this)
        registerActivityLifecycleCallbacks(transferScreen)
    }
}
