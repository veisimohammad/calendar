package com.example.notifications

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.R
import com.example.core.calendar.JalaliDate
import com.example.core.calendar.PersianCalendarMath
import com.example.data.db.PersonalEventEntity
import com.example.data.db.RecurrenceType
import java.util.Calendar

object ReminderScheduler {

    const val CHANNEL_ID = "persian_calendar_reminders"
    const val EXTRA_EVENT_ID = "extra_event_id"
    const val EXTRA_EVENT_TITLE = "extra_event_title"
    const val EXTRA_EVENT_DESC = "extra_event_desc"

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.notification_channel_description)
                    enableVibration(true)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    /**
     * Computes the next trigger timestamp (in epoch millis) for [event] strictly after [nowMillis],
     * accounting for recurrence (none, daily, weekly, monthly, yearly) and reminder offset.
     */
    fun computeNextTriggerMillis(
        event: PersonalEventEntity,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? {
        if (!event.reminderEnabled) return null

        val offsetMillis = if (event.isAllDay) 0L else event.reminderMinutesBefore.coerceAtLeast(0).toLong() * 60_000L
        val thresholdCalendar = Calendar.getInstance().apply { timeInMillis = nowMillis + offsetMillis }
        val threshold = PersianCalendarMath.gregorianToJalali(
            thresholdCalendar.get(Calendar.YEAR),
            thresholdCalendar.get(Calendar.MONTH) + 1,
            thresholdCalendar.get(Calendar.DAY_OF_MONTH)
        )
        var candidate = nextOccurrenceOnOrAfter(event, threshold) ?: return null
        var trigger = triggerMillisForDate(event, candidate)
        if (trigger <= nowMillis + 1_000L) {
            candidate = nextOccurrenceAfter(event, candidate) ?: return null
            trigger = triggerMillisForDate(event, candidate)
        }
        return trigger.takeIf { it > nowMillis + 1_000L }
    }

    /** Calculates the next recurrence directly, independent of the event's age. */
    private fun nextOccurrenceOnOrAfter(event: PersonalEventEntity, fromDate: JalaliDate): JalaliDate? {
        val base = event.toJalaliDate()
        return when (event.recurrenceType()) {
            RecurrenceType.NONE -> base.takeIf { it >= fromDate }
            RecurrenceType.DAILY -> if (base >= fromDate) base else fromDate
            RecurrenceType.WEEKLY -> {
                if (base >= fromDate) base else {
                    val diff = fromDate.toJulianDay() - base.toJulianDay()
                    base.plusDays((diff + 6) / 7 * 7)
                }
            }
            RecurrenceType.MONTHLY -> {
                val monthDiff = ((fromDate.year - base.year) * 12 + fromDate.month - base.month).coerceAtLeast(0)
                var month = base.plusMonths(monthDiff)
                var candidate = JalaliDate(month.year, month.month, event.jalaliDay.coerceAtMost(month.monthLength()))
                if (candidate < fromDate) {
                    month = month.plusMonths(1)
                    candidate = JalaliDate(month.year, month.month, event.jalaliDay.coerceAtMost(month.monthLength()))
                }
                candidate
            }
            RecurrenceType.YEARLY -> {
                var year = maxOf(base.year, fromDate.year)
                var candidate = JalaliDate(year, event.jalaliMonth, event.jalaliDay.coerceAtMost(PersianCalendarMath.jalaliMonthLength(year, event.jalaliMonth)))
                if (candidate < fromDate) {
                    year++
                    candidate = JalaliDate(year, event.jalaliMonth, event.jalaliDay.coerceAtMost(PersianCalendarMath.jalaliMonthLength(year, event.jalaliMonth)))
                }
                candidate
            }
        }
    }

    private fun nextOccurrenceAfter(event: PersonalEventEntity, current: JalaliDate): JalaliDate? =
        when (event.recurrenceType()) {
            RecurrenceType.NONE -> null
            RecurrenceType.DAILY -> current.plusDays(1)
            RecurrenceType.WEEKLY -> current.plusDays(7)
            RecurrenceType.MONTHLY -> {
                val next = current.plusMonths(1)
                JalaliDate(next.year, next.month, event.jalaliDay.coerceAtMost(next.monthLength()))
            }
            RecurrenceType.YEARLY -> {
                val year = current.year + 1
                JalaliDate(year, event.jalaliMonth, event.jalaliDay.coerceAtMost(PersianCalendarMath.jalaliMonthLength(year, event.jalaliMonth)))
            }
        }
    private fun triggerMillisForDate(event: PersonalEventEntity, date: JalaliDate): Long {
        val greg = date.toGregorian()
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, greg.year)
            set(Calendar.MONTH, greg.month - 1)
            set(Calendar.DAY_OF_MONTH, greg.day)
            set(Calendar.HOUR_OF_DAY, if (event.isAllDay) 8 else event.startHour)
            set(Calendar.MINUTE, if (event.isAllDay) 0 else event.startMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val offsetMillis = if (event.isAllDay) 0L else event.reminderMinutesBefore.coerceAtLeast(0).toLong() * 60_000L
        return cal.timeInMillis - offsetMillis
    }

    fun schedule(context: Context, event: PersonalEventEntity) {
        if (!event.reminderEnabled || event.id <= 0L) {
            cancel(context, event.id)
            return
        }
        val triggerAt = computeNextTriggerMillis(event) ?: run {
            cancel(context, event.id)
            return
        }

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = buildPendingIntent(context, event)

        try {
            if (canScheduleExactAlarms(context)) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pendingIntent
            )
        }
    }

    fun cancel(context: Context, eventId: Long) {
        if (eventId <= 0L) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ReminderReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            eventId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    private fun buildPendingIntent(context: Context, event: PersonalEventEntity): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(EXTRA_EVENT_ID, event.id)
            putExtra(EXTRA_EVENT_TITLE, event.title)
            putExtra(EXTRA_EVENT_DESC, event.description)
        }
        return PendingIntent.getBroadcast(
            context,
            event.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
