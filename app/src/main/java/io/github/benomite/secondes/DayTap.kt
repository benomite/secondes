package io.github.benomite.secondes

/** What a tap on a day of the calendar does. */
enum class DayTap {
    /** This member's own day, whose video is still on this phone: the second picker reopens on it. */
    RESELECT,

    /** The day's second plays, from its clip kept on this phone. */
    WATCH,

    /** A video is picked for the day: an empty day, or a filled one whose clip cannot be read here. */
    FILL,

    /** Nothing happens. */
    NOTHING,
}

/**
 * The rule of a tap on a day. During an import preview nothing happens: the days are being chosen there. A [closed]
 * journal stays readable but takes no more days: a filled day whose clip is readable here plays, whoever filled it, and
 * nothing picks a video or reopens the second picker. In an open journal, this member's own day whose video is still
 * here reopens the picker, another filled day plays, and an empty day or one whose clip cannot be read takes a video.
 */
fun dayTap(
    filled: Boolean,
    closed: Boolean,
    importing: Boolean,
    ownSourceReadable: Boolean,
    clipReadable: Boolean,
): DayTap = when {
    importing -> DayTap.NOTHING
    !filled -> if (closed) DayTap.NOTHING else DayTap.FILL
    !closed && ownSourceReadable -> DayTap.RESELECT
    clipReadable -> DayTap.WATCH
    closed -> DayTap.NOTHING
    else -> DayTap.FILL
}
