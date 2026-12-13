package de.laufklar.app.community

import de.laufklar.app.RunMode
import de.pheise.vibemarket.Activity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.random.Random

// New shares get a TID at publication time, never from the private run start.
private object ActivityKeys {
    private const val alphabet = "234567abcdefghijklmnopqrstuvwxyz"
    private val clockId = Random.nextLong(1024)
    private var lastMicros = 0L

    @Synchronized
    fun next(now: Instant): String {
        lastMicros = maxOf(lastMicros + 1, now.epochSecond * 1_000_000 + now.nano / 1000)
        val bits = (lastMicros shl 10) or clockId
        return CharArray(13) { alphabet[((bits ushr (60 - it * 5)) and 31).toInt()] }.concatToString()
    }
}

internal fun SharedSummary.privateRun() = Activity.Run(meters, activeSeconds.toInt(), day)

internal data class ActivityRecord(val key: String, val createdAt: Instant?) {
    val collection get() = if (createdAt == null) SocialSchema.legacyActivity else SocialSchema.activity

    companion object {
        fun create(): ActivityRecord {
            val now = Instant.now()
            return ActivityRecord(ActivityKeys.next(now), now)
        }
    }

    fun encode(run: SharedSummary): JsonObject {
        if (createdAt == null) return obj(
            "\$type" to text(collection), "day" to text(run.day.toString()), "meters" to JsonPrimitive(run.meters),
            "activeSeconds" to JsonPrimitive(run.activeSeconds), "mode" to text(run.mode.name),
        )
        val encoded = Json.parseToJsonElement(run.privateRun().encode().toString()) as JsonObject
        // Keep the original creation time on updates and the existing Laufklar mode extension.
        return JsonObject(encoded + mapOf(
            "environment" to text(if (run.mode == RunMode.OUTDOOR) "outdoor" else "indoor"),
            "createdAt" to text(createdAt.toString()),
            "createdWith" to obj("clientId" to text(SocialSchema.clientId)),
        ))
    }
}

private val tid = Regex("[2-7a-j][2-7a-z]{12}")
private val legacyKey = Regex("[A-Za-z0-9._~:-]{1,512}")
private val decimal = Regex("[0-9]+(?:\\.[0-9]+)?")

private fun JsonObject.integer(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

internal fun decodeRun(space: SpaceAddress, author: Account, item: JsonObject): SharedRun? {
    val collection = item.string("collection") ?: return null
    val key = item.string("rkey") ?: return null
    val value = item.field("value") ?: return null
    if (value.string("\$type") != collection) return null
    val uri = "$space/${author.did}/$collection/$key"
    if (collection == SocialSchema.legacyActivity && legacyKey.matches(key)) {
        val day = runCatching { LocalDate.parse(value.string("day")) }.getOrNull() ?: return null
        val meters = value.integer("meters")?.takeIf { it in 1..200_000 } ?: return null
        val seconds = value.integer("activeSeconds")?.takeIf { it in 1..21_600 } ?: return null
        val mode = RunMode.entries.firstOrNull { it.name == value.string("mode") } ?: return null
        return SharedRun(uri, author, day, meters, seconds.toLong(), mode.label)
    }
    if (collection != SocialSchema.activity || !tid.matches(key) || value.string("sport") != "run") return null
    if (value.timestamp("createdAt") == null) return null
    val day = value.activityDay() ?: return null
    val mode = when (value.string("environment")) {
        null, "outdoor" -> RunMode.OUTDOOR.label
        "indoor" -> when {
            value.string("discipline") == "track" -> "Hallenbahn"
            value.field("createdWith")?.string("clientId") == SocialSchema.clientId -> RunMode.TREADMILL.label
            else -> "Indoor"
        }
        "virtual" -> "Virtuell"
        else -> "Lauf"
    }
    // A run can omit either measurement. Only usable distances contribute to rankings.
    val meters = (value["distance"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.length <= 64 && decimal.matches(it) }?.toBigDecimal()
        ?.takeIf { it in BigDecimal("0.5")..BigDecimal(200_000) }?.setScale(0, RoundingMode.HALF_UP)?.toInt()
    val seconds = if ("movingTime" in value) {
        value.integer("movingTime")?.takeIf { it in 0..21_600 }?.toLong() ?: return null
    } else null
    return SharedRun(uri, author, day, meters, seconds, mode)
}

private fun JsonObject.timestamp(key: String): OffsetDateTime? {
    val raw = string(key)?.takeIf { it.length in 20..35 && it.getOrNull(4) == '-' } ?: return null
    return runCatching { OffsetDateTime.parse(raw) }.getOrNull()
}

private fun JsonObject.activityDay(): LocalDate? {
    val raw = string("startedAt")?.takeIf { it.endsWith('Z') } ?: return null
    val start = timestamp("startedAt") ?: return null
    return when (string("startedAtPrecision")) {
        "day" -> {
            if ("utcOffsetMinutes" in this || !raw.endsWith("T12:00:00.000Z")) return null
            start.toLocalDate()
        }
        "exact", null -> {
            val offset = if ("utcOffsetMinutes" in this) {
                integer("utcOffsetMinutes")?.takeIf { it in -720..840 } ?: return null
            } else 0
            start.withOffsetSameInstant(ZoneOffset.ofTotalSeconds(offset * 60)).toLocalDate()
        }
        else -> null
    }
}
