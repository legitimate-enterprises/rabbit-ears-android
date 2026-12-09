package enterprises.legitimate.rabbitears.kit

enum class WatchStatus {
    Unwatched,
    Partial,
    Watched,
}

/**
 * The status of [total] titles of which [watched] are watched and [started] have a position but are
 * not watched. A single title is a total of one. Some watched or started but not all watched is
 * partial; a container with nothing in it has nothing left to watch, so it is watched.
 */
fun watchStatus(total: Int, watched: Int, started: Int): WatchStatus =
    when {
        watched >= total -> WatchStatus.Watched
        watched == 0 && started == 0 -> WatchStatus.Unwatched
        else -> WatchStatus.Partial
    }
