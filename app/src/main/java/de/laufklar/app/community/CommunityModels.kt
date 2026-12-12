package de.laufklar.app.community

import de.laufklar.app.Run
import de.laufklar.app.RunMode
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object SocialSchema {
    const val namespace = "de.pheise.apps.laufklar"
    const val activity = "space.for-my.activity"
    const val legacyActivity = "$namespace.activity"
    const val friendRuns = "$namespace.friendRuns"
    const val friendInbox = "$namespace.friendInbox"
    const val friendEvent = "$namespace.friendEvent"
    const val clubRuns = "$namespace.clubRuns"
    const val label = "com.atproto.label.record"
    const val site = "https://laufklar.apps.pheise.de"
    const val clientId = "$site/oauth-client.json"
    const val redirect = "de.pheise.apps.laufklar:/oauth"
    const val signup = "https://portal.eurosky.tech/create-account"

    val scope = listOf(
        "atproto",
        "space:$friendRuns?authority=*&action=read",
        "space:$friendRuns?authority=self&action=create&action=update&action=delete&manage=create&manage=update",
        "space:$friendInbox?authority=self&action=read&manage=create",
        "space:$friendInbox?authority=*&action=create&action=update&action=delete",
        "space:$clubRuns?authority=*&action=read&action=create&action=update&action=delete",
        "include:org.atgrp.authParticipate",
    ).joinToString(" ")
}

internal data class CommunityClub(val city: String, val name: String, val did: String, val handle: String)

internal val munich = CommunityClub(
    "München", "Läufer München", "did:plc:jo4laonbm6b4s663nhz4necr", "laeufer-muenchen.groups.grain.social"
)

internal data class SpaceAddress(val authority: String, val type: String, val key: String = "self") {
    override fun toString() = "at:space/$authority/$type/$key"
}

internal data class Account(val did: String, val handle: String)

internal enum class Friendship { OUTGOING, INCOMING, ACCEPTING, FRIEND, REMOVING, REMOVED }

internal data class Friend(val account: Account, val requestId: String, val status: Friendship)

internal enum class ClubAccess { SIGN_IN, VISITOR, PENDING, CONFIRM, MEMBER }

internal data class ClubView(
    val club: CommunityClub,
    val name: String = club.name,
    val description: String = "Laufcommunity in ${club.city}",
    val access: ClubAccess = ClubAccess.SIGN_IN,
    val runs: List<SharedRun> = emptyList(),
    val incomplete: Boolean = false,
    val inviteOnly: Boolean = false,
)

internal data class SharedRun(
    val uri: String,
    val author: Account,
    val day: LocalDate,
    val meters: Int?,
    val activeSeconds: Long?,
    val modeLabel: String,
)

internal data class SharedSummary(val day: LocalDate, val meters: Int, val activeSeconds: Long, val mode: RunMode) {
    companion object {
        fun from(run: Run): SharedSummary? {
            if (run.ended == null || !run.distance.isFinite() || !run.activeSeconds.isFinite() ||
                run.distance !in 0.5..200_000.0 || run.activeSeconds !in 0.5..21_600.0
            ) return null
            return SharedSummary(
                Instant.ofEpochMilli(run.started).atZone(communityZone).toLocalDate(),
                run.distance.roundToInt(),
                run.activeSeconds.roundToLong(),
                run.mode,
            )
        }
    }
}

internal data class LeaderboardRow(val rank: Int, val author: Account, val meters: Long, val runCount: Int)

internal val communityZone: ZoneId = ZoneId.of("Europe/Berlin")

internal fun weekOf(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

internal fun rankWeek(runs: List<SharedRun>, day: LocalDate): List<LeaderboardRow> {
    val monday = weekOf(day)
    val rows = runs.asSequence().filter { it.meters != null && weekOf(it.day) == monday }.distinctBy { it.uri }
        .groupBy { it.author.did }.values
        .map { entries -> LeaderboardRow(0, entries.first().author, entries.sumOf { requireNotNull(it.meters).toLong() }, entries.size) }
        .sortedWith(compareByDescending<LeaderboardRow> { it.meters }.thenBy { it.author.handle })
    var rank = 0
    return rows.mapIndexed { index, row ->
        if (index == 0 || row.meters != rows[index - 1].meters) rank = index + 1
        row.copy(rank = rank)
    }
}

internal fun stableKey(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }
