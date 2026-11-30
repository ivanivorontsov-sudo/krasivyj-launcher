package org.ivanivorontsov.launcher.stop

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * Reads only Android's global screen/keyguard transitions. It deliberately does not retain
 * package names or application-activity events.
 */
internal object ScreenUsageTracker {
    private const val LOOKBACK_MS = 48L * 60L * 60L * 1000L

    fun hasAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return runCatching {
            val appOps = context.getSystemService(AppOpsManager::class.java)
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            ) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    /**
     * Returns null when Usage Access is unavailable or Android cannot supply an event stream.
     * The caller runs this on Dispatchers.IO; queryEvents is a system-service/binder operation.
     */
    fun readUnlockedScreenMs(
        context: Context,
        begin: Long,
        end: Long,
        fallbackInteractive: Boolean,
        fallbackKeyguardLocked: Boolean,
    ): Long? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !hasAccess(context)) return null
        if (end <= begin) return 0L

        return runCatching {
            val manager = context.getSystemService(UsageStatsManager::class.java)
            val queryBegin = (begin - LOOKBACK_MS).coerceAtLeast(0L)
            val usage = if (Build.VERSION.SDK_INT >= 35) {
                // Android 15+: ask the system only for the four global state transitions we use.
                manager.queryEvents(
                    android.app.usage.UsageEventsQuery.Builder(queryBegin, end)
                        .setEventTypes(
                            UsageEvents.Event.SCREEN_INTERACTIVE,
                            UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                            UsageEvents.Event.KEYGUARD_SHOWN,
                            UsageEvents.Event.KEYGUARD_HIDDEN
                        )
                        .build()
                )
            } else {
                manager.queryEvents(queryBegin, end)
            } ?: return null

            val selected = ArrayList<ScreenUsageCalc.Event>()
            val event = UsageEvents.Event()
            while (usage.hasNextEvent()) {
                usage.getNextEvent(event)
                val type = event.eventType
                if (type == UsageEvents.Event.SCREEN_INTERACTIVE ||
                    type == UsageEvents.Event.SCREEN_NON_INTERACTIVE ||
                    type == UsageEvents.Event.KEYGUARD_SHOWN ||
                    type == UsageEvents.Event.KEYGUARD_HIDDEN
                ) {
                    selected += ScreenUsageCalc.Event(event.timeStamp, type)
                }
            }

            if (selected.isEmpty() && fallbackInteractive && !fallbackKeyguardLocked) {
                // A just-granted Usage Access permission can have no readable history yet.
                return null
            }

            ScreenUsageCalc.totalMs(
                events = selected,
                begin = begin,
                end = end,
                fallbackInteractive = fallbackInteractive,
                fallbackKeyguardLocked = fallbackKeyguardLocked
            )
        }.getOrNull()
    }
}

/** Pure interval calculator, kept separate so screen-time accounting is unit-testable. */
internal object ScreenUsageCalc {
    data class Event(val timestamp: Long, val type: Int)

    const val SCREEN_INTERACTIVE = 15
    const val SCREEN_NON_INTERACTIVE = 16
    const val KEYGUARD_SHOWN = 17
    const val KEYGUARD_HIDDEN = 18

    fun totalMs(
        events: List<Event>,
        begin: Long,
        end: Long,
        fallbackInteractive: Boolean = false,
        fallbackKeyguardLocked: Boolean = true,
    ): Long {
        if (end <= begin) return 0L

        val ordered = events
            .filter { it.timestamp <= end }
            .sortedBy { it.timestamp }

        val beforeBegin = ordered.filter { it.timestamp < begin }
        val fromBegin = ordered.filter { it.timestamp >= begin }

        val previousScreen = beforeBegin.lastOrNull {
            it.type == SCREEN_INTERACTIVE || it.type == SCREEN_NON_INTERACTIVE
        }
        val firstScreen = fromBegin.firstOrNull {
            it.type == SCREEN_INTERACTIVE || it.type == SCREEN_NON_INTERACTIVE
        }
        val previousKeyguard = beforeBegin.lastOrNull {
            it.type == KEYGUARD_SHOWN || it.type == KEYGUARD_HIDDEN
        }
        val firstKeyguard = fromBegin.firstOrNull {
            it.type == KEYGUARD_SHOWN || it.type == KEYGUARD_HIDDEN
        }

        // If Android has no transition before the requested period, infer the state immediately
        // before the first in-period transition (e.g. SCREEN_NON_INTERACTIVE means it had been on).
        var interactive = when (previousScreen?.type) {
            SCREEN_INTERACTIVE -> true
            SCREEN_NON_INTERACTIVE -> false
            else -> when (firstScreen?.type) {
                SCREEN_NON_INTERACTIVE -> true
                SCREEN_INTERACTIVE -> false
                else -> fallbackInteractive
            }
        }
        var keyguardLocked = when (previousKeyguard?.type) {
            KEYGUARD_SHOWN -> true
            KEYGUARD_HIDDEN -> false
            else -> when (firstKeyguard?.type) {
                KEYGUARD_HIDDEN -> true
                KEYGUARD_SHOWN -> false
                else -> fallbackKeyguardLocked
            }
        }

        var cursor = begin
        var total = 0L

        for (item in ordered) {
            if (item.timestamp < begin) {
                when (item.type) {
                    SCREEN_INTERACTIVE -> interactive = true
                    SCREEN_NON_INTERACTIVE -> interactive = false
                    KEYGUARD_SHOWN -> keyguardLocked = true
                    KEYGUARD_HIDDEN -> keyguardLocked = false
                }
                continue
            }

            val at = item.timestamp.coerceIn(begin, end)
            if (interactive && !keyguardLocked && at > cursor) {
                total += at - cursor
            }
            cursor = at

            when (item.type) {
                SCREEN_INTERACTIVE -> interactive = true
                SCREEN_NON_INTERACTIVE -> interactive = false
                KEYGUARD_SHOWN -> keyguardLocked = true
                KEYGUARD_HIDDEN -> keyguardLocked = false
            }
        }

        if (interactive && !keyguardLocked && end > cursor) {
            total += end - cursor
        }
        return total.coerceIn(0L, end - begin)
    }
}
