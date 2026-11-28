package enterprises.legitimate.rabbitears.kit

enum class StatusMark {
    Downloaded,
    Shared,
    Smart,
    Ordered,
}

/** The marks a tile or row carries, nearest the corner first, so absent ones leave no gap. */
fun statusMarks(downloaded: Boolean, shared: Boolean, smart: Boolean, ordered: Boolean) =
    listOfNotNull(
        StatusMark.Downloaded.takeIf { downloaded },
        StatusMark.Shared.takeIf { shared },
        StatusMark.Smart.takeIf { smart },
        StatusMark.Ordered.takeIf { ordered },
    )
