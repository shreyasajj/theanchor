package com.anchor.integration

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** A clock a test sets and moves, for the app's time windows. */
class MovableClock(private var now: Instant = Instant.EPOCH, private val zone: ZoneId = ZoneOffset.UTC) : Clock() {
    fun at(local: String) { now = LocalDateTime.parse(local).atZone(zone).toInstant() }
    fun plusSeconds(seconds: Long) { now = now.plusSeconds(seconds) }
    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MovableClock(now, zone)
    override fun instant(): Instant = now
}
