package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadQuality

enum class StatusMark {
    Downloaded,
    Shared,
    Smart,
}

/** The marks a tile or row carries, nearest the corner first, so absent ones leave no gap. */
fun statusMarks(downloaded: Boolean, shared: Boolean, smart: Boolean) =
    listOfNotNull(
        StatusMark.Downloaded.takeIf { downloaded },
        StatusMark.Shared.takeIf { shared },
        StatusMark.Smart.takeIf { smart },
    )

/** What a mark's icon says of itself, to a screen reader and in a tooltip. */
val StatusMark.label: String
    get() =
        when (this) {
            StatusMark.Downloaded -> "Downloaded"
            StatusMark.Shared -> "Shared"
            StatusMark.Smart -> "Smart Playlist"
        }

/** `Downloaded (1080p)`; a copy kept at its original quality has no resolution to name. */
fun downloadedLabel(quality: DownloadQuality?) =
    if (quality == null || quality == DownloadQuality.original) StatusMark.Downloaded.label
    else "${StatusMark.Downloaded.label} (${quality.value})"
