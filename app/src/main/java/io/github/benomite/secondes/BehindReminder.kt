package io.github.benomite.secondes

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** The user's reminder settings: off, or on with the number of empty days that triggers it (10 by default). */
data class ReminderSettings(val enabled: Boolean = true, val threshold: Int = DEFAULT_THRESHOLD) {
    companion object {
        const val DEFAULT_THRESHOLD = 10
    }
}

/** At most one "falling behind" notification per this period. */
val REMINDER_MIN_INTERVAL: Duration = Duration.ofDays(7)

/**
 * The number of empty days to announce, or null when no notification is due: the reminder is off,
 * the journal has fewer empty days than the threshold from its start (see [journalStart]) to the day before [today]
 * — the days before the start, and today, are not missed —, or the last one was sent less than a week before [now].
 * [filled] are the days filled by any member.
 */
fun behindReminderDue(
    settings: ReminderSettings,
    filled: Set<LocalDate>,
    today: LocalDate,
    lastSentAt: Instant?,
    now: Instant,
): Int? {
    if (!settings.enabled || settings.threshold < 1) return null
    if (lastSentAt != null && Duration.between(lastSentAt, now) < REMINDER_MIN_INTERVAL) return null
    val empty = missingDays(filled, journalStart(filled, today), today.minusDays(1)).size
    return empty.takeIf { it >= settings.threshold }
}

/**
 * One run of the daily check: reads [store] and [source], and when a notification is due hands the
 * number of empty days to [notify]. The send time is recorded only when [notify] says it was posted,
 * so a refused permission does not use up the week. Returns the number announced, or null.
 * Unreadable settings, no journal yet, or a journal that cannot be read send nothing.
 */
fun runBehindReminderCheck(
    store: ReminderStore,
    source: FilledDaysSource,
    today: LocalDate,
    now: Instant,
    notify: (emptyDays: Int) -> Boolean,
): Int? = runBehindReminderCheck(store, listOf(source), today, now, notify)

/**
 * The daily check over the open journals of the phone, [sources] (a closed journal is not among them): the journal
 * furthest behind is announced, at most once a week for them all. No open journal, or none that can be read and is
 * far enough behind, sends nothing.
 */
fun runBehindReminderCheck(
    store: ReminderStore,
    sources: List<FilledDaysSource>,
    today: LocalDate,
    now: Instant,
    notify: (emptyDays: Int) -> Boolean,
): Int? {
    val settings = store.settings() ?: return null
    val lastSentAt = store.lastSentAt()
    val empty = sources.mapNotNull { source ->
        source.filledDays()?.let { behindReminderDue(settings, it, today, lastSentAt, now) }
    }.maxOrNull() ?: return null
    if (!notify(empty)) return null
    store.recordSent(now)
    return empty
}
