package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The Downloaded filter the library grids share. Going offline turns it on, and the server's return
 * turns it off again only if that was the app's doing; any choice by hand is kept.
 */
class DownloadedFilter {
    var on by mutableStateOf(false)
        private set

    /** Whether the app, not the person, turned [on]. */
    private var auto = false
    private var offline = false

    fun toggle() {
        on = !on
        auto = false
    }

    /** Told the app's offline state on every change of it; the same state again does nothing. */
    fun offline(now: Boolean) {
        if (now == offline) return
        offline = now
        if (now && !on) {
            on = true
            auto = true
        } else if (!now && auto) on = false
        if (!now) auto = false
    }
}
