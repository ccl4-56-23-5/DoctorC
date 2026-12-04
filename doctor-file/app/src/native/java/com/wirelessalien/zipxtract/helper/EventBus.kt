/*
 *  Copyright (C) 2023  WirelessAlien <https://github.com/WirelessAlien>
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.wirelessalien.zipxtract.helper

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class AppEvent {
    data class ExtractionProgress(val progress: Int) : AppEvent()
    data class ExtractionComplete(val dirPath: String, val removedArchivePath: String? = null) : AppEvent()
    data class ExtractionError(val errorMessage: String, val archivePath: String? = null,
                               val passwordRequired: Boolean = false) : AppEvent()
    data class ExtractionFailure(val path: String, val reason: String, val passwordRequired: Boolean)
    data class ExtractionBatchFinished(val mode: ExtractionMode, val total: Int, val completed: Int,
                                       val failures: List<ExtractionFailure>, val removed: Set<String>,
                                       val cancelled: Boolean) : AppEvent() {
        fun summary(): String = if (cancelled) "已取消，完成 $completed/$total 个压缩包"
            else "已解压 $completed/$total 个压缩包"
    }
    data class ArchiveProgress(val progress: Int, val phase: String? = null) : AppEvent()
    data class ArchiveComplete(val dirPath: String?, val message: String? = null) : AppEvent()
    data class ArchiveEdited(val archivePath: String, val message: String) : AppEvent()
    data class ArchiveError(val errorMessage: String?) : AppEvent()
    /** Process-local filesystem refresh; completion may outlive its originating Activity. */
    data class RenameComplete(val clearSelection: Boolean) : AppEvent()
    data class PhotoTimeSyncComplete(val message: String) : AppEvent()
    data object LanFilesReceived : AppEvent()
}

object EventBus {
    private val _events = MutableSharedFlow<AppEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: Flow<AppEvent> = _events.asSharedFlow()

    fun emit(event: AppEvent) {
        com.wirelessalien.zipxtract.nativeui.ActiveOperation.event(event)
        _events.tryEmit(event)
    }
}
