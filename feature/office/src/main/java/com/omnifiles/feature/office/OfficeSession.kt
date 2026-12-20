package com.omnifiles.feature.office

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Lets the host screen show Save / unsaved-changes UI for whichever document is open. */
@Stable
class OfficeSession {
    var dirty by mutableStateOf(false)
        internal set

    /** Bumped after every successful save so the viewer reloads from the new file. */
    var revision by mutableIntStateOf(0)
        private set

    internal var saver: (suspend () -> Unit)? = null

    suspend fun save() {
        val s = saver ?: return
        s()
        dirty = false
        revision++
    }
}
