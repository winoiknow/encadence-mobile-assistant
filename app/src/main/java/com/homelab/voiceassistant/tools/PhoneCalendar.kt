package com.homelab.voiceassistant.tools

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The calendars on the phone, whichever app fills them. Needs the calendar permissions. */
internal class PhoneCalendar(private val context: Context, private val zone: ZoneId = ZoneId.systemDefault()) {

    class Event(val title: String, val start: String, val end: String, val allDay: Boolean, val location: String?, val calendar: String?)
    class Target(val id: Long, val name: String)

    /** Everything from the start of [from] through [days] days, in order; at most [limit]. */
    fun events(from: LocalDate, days: Int, limit: Int): List<Event> {
        val until = from.plusDays(days.toLong())
        // All-day events are stored in UTC, so look a little wider and then compare dates.
        val begin = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = until.atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, begin - DAY_MS); ContentUris.appendId(it, end + DAY_MS)
        }.build()
        val out = ArrayList<Event>()
        context.contentResolver.query(
            uri,
            arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION, Instances.CALENDAR_DISPLAY_NAME),
            "${Instances.VISIBLE}=1 AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS}!=${Instances.STATUS_CANCELED}) " +
                "AND (${Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${Instances.SELF_ATTENDEE_STATUS}!=$DECLINED)",
            null, "${Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val b = c.getLong(1); val e = c.getLong(2); val allDay = c.getInt(3) == 1
                val first: String; val last: String
                if (allDay) {
                    val d1 = day(b); val d2 = day(e).minusDays(1).coerceAtLeast(d1)
                    if (d1 >= until || d2 < from) continue
                    first = Requests.stamp(d1); last = Requests.stamp(d2)
                } else {
                    if (b >= end || (e <= begin && b < begin)) continue
                    first = Requests.stamp(local(b)); last = Requests.stamp(local(e))
                }
                out += Event(c.getString(0)?.ifBlank { null } ?: "(no title)", first, last, allDay, c.getString(4)?.ifBlank { null }, c.getString(5))
            }
        }
        return out
    }

    /** Where a new event goes: a calendar that can be changed, the owner's main one if possible. */
    fun target(): Target? = context.contentResolver.query(
        Calendars.CONTENT_URI,
        arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.IS_PRIMARY, Calendars.ACCOUNT_TYPE),
        "${Calendars.VISIBLE}=1 AND ${Calendars.CALENDAR_ACCESS_LEVEL}>=${Calendars.CAL_ACCESS_CONTRIBUTOR}", null, Calendars._ID,
    )?.use { c ->
        val found = ArrayList<Pair<Int, Target>>()
        while (c.moveToNext()) {
            // One that is synced somewhere comes before one that exists only on this phone.
            val synced = c.getString(3) != CalendarContract.ACCOUNT_TYPE_LOCAL
            val rank = (if (synced) 2 else 0) + (if (c.getInt(2) == 1) 1 else 0)
            found += rank to Target(c.getLong(0), c.getString(1) ?: "calendar")
        }
        found.maxByOrNull { it.first }?.second // the first of equals
    }

    /** Add a timed event. Returns false if Android didn't take it. */
    fun add(target: Target, title: String, start: LocalDateTime, minutes: Int, location: String?): Boolean {
        val from = start.atZone(zone).toInstant().toEpochMilli()
        return insert(target, title, from, from + minutes * 60_000L, zone.id, false, location)
    }

    fun add(target: Target, title: String, day: LocalDate, location: String?): Boolean {
        val from = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return insert(target, title, from, from + DAY_MS, "UTC", true, location)
    }

    private fun insert(target: Target, title: String, from: Long, to: Long, zone: String, allDay: Boolean, location: String?): Boolean {
        val row = context.contentResolver.insert(Events.CONTENT_URI, ContentValues().apply {
            put(Events.CALENDAR_ID, target.id)
            put(Events.TITLE, title)
            put(Events.DTSTART, from)
            put(Events.DTEND, to)
            put(Events.EVENT_TIMEZONE, zone)
            put(Events.ALL_DAY, if (allDay) 1 else 0)
            location?.let { put(Events.EVENT_LOCATION, it) }
        }) ?: return false
        // Calendar apps add their own default reminder, but events from elsewhere get none.
        if (!allDay) runCatching {
            context.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                put(Reminders.EVENT_ID, ContentUris.parseId(row))
                put(Reminders.MINUTES, REMIND_MINUTES)
                put(Reminders.METHOD, Reminders.METHOD_ALERT)
            })
        }
        return true
    }

    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
    private fun local(ms: Long): LocalDateTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()

    private companion object {
        const val DAY_MS = 86_400_000L
        const val REMIND_MINUTES = 15
        const val DECLINED = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
    }
}
