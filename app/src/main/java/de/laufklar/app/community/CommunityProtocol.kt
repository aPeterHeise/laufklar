package de.laufklar.app.community

import de.pheise.vibemarket.LibraryStatus
import de.pheise.vibemarket.SharedSpace
import de.pheise.vibemarket.SharedSpaceSession
import de.pheise.vibemarket.SpaceFilter
import de.pheise.vibemarket.SpacePage
import de.pheise.vibemarket.SpaceRecord
import io.github.kikin81.atproto.runtime.XrpcClient
import io.github.kikin81.atproto.runtime.XrpcError
import io.ktor.client.HttpClient
import io.ktor.client.request.headers
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

internal class CommunityProtocol(private val http: HttpClient) {
    private val spaces = SpaceTransport(http)

    suspend fun verify(account: Account) = spaces.verify(account)

    suspend fun ensureOwnSpaces(client: XrpcClient, owner: Account) {
        create(client, SpaceAddress(owner.did, SocialSchema.friendRuns), false)
        create(client, SpaceAddress(owner.did, SocialSchema.friendInbox), true)
    }

    private suspend fun create(client: XrpcClient, address: SpaceAddress, inbox: Boolean) {
        try {
            client.postJson("com.atproto.space.createSpace", obj(
                "spaceType" to text(address.type), "skey" to text(address.key),
                "policy" to obj(
                    "\$type" to text("com.atproto.memberspace.policy"), "publicRead" to JsonPrimitive(false),
                    "publicWrite" to JsonPrimitive(inbox),
                ),
            ))
        } catch (e: XrpcError) {
            if (!e.hasError("SpaceAlreadyExists")) throw e
        }
    }

    suspend fun grant(client: XrpcClient, owner: Account, friend: Account) {
        client.sendJson("com.atproto.memberspace.putMembers", obj(
            "space" to text(SpaceAddress(owner.did, SocialSchema.friendRuns).toString()),
            "members" to JsonArray(listOf(obj("did" to text(friend.did), "read" to JsonPrimitive(true), "write" to JsonPrimitive(false)))),
        ))
    }

    suspend fun revoke(client: XrpcClient, owner: Account, friend: Account) {
        client.sendJson("com.atproto.memberspace.removeMembers", obj(
            "space" to text(SpaceAddress(owner.did, SocialSchema.friendRuns).toString()),
            "dids" to JsonArray(listOf(text(friend.did))),
        ))
    }

    suspend fun sendFriendEvent(client: XrpcClient, owner: Account, friend: Friend, event: String) {
        val space = SpaceAddress(friend.account.did, SocialSchema.friendInbox)
        put(client, owner, space, SocialSchema.friendEvent, stableKey("${friend.requestId}/$event"), obj(
            "\$type" to text(SocialSchema.friendEvent), "requestId" to text(friend.requestId),
            "event" to text(event), "recipient" to text(friend.account.did), "createdAt" to text(Instant.now().toString()),
        ))
    }

    suspend fun friendEvents(session: SharedSpaceSession, owner: Account): Snapshot<FriendEvent> {
        val page = session.openSharedSpace(owner.did, SocialSchema.friendInbox).records(setOf(SocialSchema.friendEvent)).allPages()
        // Acting on an incomplete history could grant access after a missing removal.
        if (page.status != LibraryStatus.OK) return Snapshot(emptyList(), page.status)
        val profiles = mutableMapOf<String, Account>()
        val events = page.visibleRecords.mapNotNull { row ->
            val value = row.value
            val id = value.optString("requestId")
            val event = value.optString("event")
            if (row.authorDid == owner.did || value.optString("recipient") != owner.did ||
                id.length != 36 || runCatching { java.util.UUID.fromString(id).toString() }.getOrNull() != id ||
                event !in setOf("request", "accept", "confirm", "remove")
            ) return@mapNotNull null
            val createdAt = runCatching { Instant.parse(value.optString("createdAt")) }.getOrNull() ?: return@mapNotNull null
            FriendEvent(profiles.getOrPut(row.authorDid) { spaces.account(row.authorDid) }, id, event, createdAt)
        }
        return Snapshot(events, page.status)
    }

    private val activities = setOf(SocialSchema.activity, SocialSchema.legacyActivity)

    suspend fun friendRuns(session: SharedSpaceSession, owner: Account, friends: List<Friend>): Snapshot<SharedRun> {
        val authors = listOf(owner) + friends.filter { it.status == Friendship.FRIEND }.map { it.account }
        var status = if (authors.size > 100) LibraryStatus.PARTIAL else LibraryStatus.OK
        val runs = authors.take(100).flatMap { author ->
            val page = session.openSharedSpace(author.did, SocialSchema.friendRuns).records(activities, author.did).allPages()
            if (page.status != LibraryStatus.OK && status != LibraryStatus.DENIED) status = page.status
            page.visibleRecords.mapNotNull { it.runBy(author) }
        }
        return Snapshot(runs, status)
    }

    suspend fun clubProfile(club: CommunityClub) = spaces.clubProfile(club)

    suspend fun clubAccess(session: SharedSpaceSession, owner: Account, club: CommunityClub, requested: Boolean): Pair<ClubAccess, LibraryStatus> {
        val members = session.openSharedSpace(club.did, "org.atgrp.members")
        val membership = members.records(setOf("org.atgrp.membership"), club.did).allPages()
        if (membership.status == LibraryStatus.UNAVAILABLE || membership.status == LibraryStatus.PARTIAL)
            return ClubAccess.UNKNOWN to membership.status
        if (membership.status != LibraryStatus.OK || membership.visibleRecords.none { it.rkey == owner.did }) {
            return (if (requested) ClubAccess.PENDING else ClubAccess.VISITOR) to membership.status
        }
        val confirmation = members.records(setOf("org.atgrp.confirmation"), owner.did).allPages()
        val access = when {
            confirmation.status != LibraryStatus.OK -> ClubAccess.UNKNOWN
            confirmation.visibleRecords.any { it.rkey == "self" } -> ClubAccess.MEMBER
            else -> ClubAccess.CONFIRM
        }
        return access to confirmation.status
    }

    suspend fun requestJoin(client: XrpcClient, club: CommunityClub): ClubAccess {
        val reply = groupAction(client, club, "org.atgrp.requestJoin")
        return when (reply.string("status")) {
            "admitted" -> ClubAccess.CONFIRM
            "pending" -> ClubAccess.PENDING
            else -> error("Der Gruppenserver meldet einen unbekannten Beitrittsstatus.")
        }
    }

    suspend fun confirmClub(client: XrpcClient, owner: Account, club: CommunityClub) {
        // The account server validates this record if it has the Atmosphere Groups schema installed.
        put(client, owner, SpaceAddress(club.did, "org.atgrp.members"), "org.atgrp.confirmation", "self",
            obj("\$type" to text("org.atgrp.confirmation"), "createdAt" to text(Instant.now().toString())),
            requireKnownLexicon = false)
    }

    suspend fun cancelClub(client: XrpcClient, club: CommunityClub) {
        try {
            groupAction(client, club, "org.atgrp.cancelJoinRequest")
        } catch (e: XrpcError) {
            if (!e.hasError("JoinRequestNotFound")) throw e
        }
    }

    suspend fun leaveClub(client: XrpcClient, owner: Account, club: CommunityClub) {
        groupAction(client, club, "org.atgrp.leaveGroup")
        delete(client, owner, SpaceAddress(club.did, "org.atgrp.members"), "org.atgrp.confirmation", "self")
    }

    private suspend fun groupAction(client: XrpcClient, club: CommunityClub, method: String): JsonObject {
        val endpoint = spaces.groupHost(club.did)
        val server = XrpcClient(endpoint, http).queryJson("com.atproto.server.describeServer", obj())
        val audience = checkNotNull(server.string("did"))
        val serviceAuth = client.queryJson("com.atproto.server.getServiceAuth", obj("aud" to text(audience), "lxm" to text(method)))
        val token = checkNotNull(serviceAuth.string("token"))
        val reply = http.post("$endpoint/xrpc/$method") {
            headers { append("Authorization", "Bearer $token") }
            contentType(ContentType.Application.Json)
            setBody(obj("group" to text(club.did)).toString())
        }
        val raw = reply.bodyAsText()
        val result = raw.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) as JsonObject } ?: obj()
        if (reply.status.value !in 200..299) throw XrpcError(result.string("error") ?: "Unknown", null, reply.status.value)
        return result
    }

    suspend fun clubRuns(session: SharedSpaceSession, club: CommunityClub): Snapshot<SharedRun> {
        val board = session.openSharedSpace(club.did, SocialSchema.clubRuns)
        val members = session.openSharedSpace(club.did, "org.atgrp.members")
        val page = board.records(activities) {
            val targets = members.takedowns() + board.takedowns()
            val blocked = targets.map {
                it.removePrefix("at://").removePrefix(members.uri + "/").removePrefix(board.uri + "/")
            }.toSet()
            SpaceFilter(blocked, targets)
        }.allPages()
        val authors = mutableMapOf<String, Account>()
        return Snapshot(page.visibleRecords.mapNotNull { row ->
            row.runBy(authors.getOrPut(row.authorDid) { spaces.account(row.authorDid) })
        }, page.status)
    }

    private suspend fun SharedSpace.takedowns(): Set<String> {
        val page = records(setOf(SocialSchema.label), authorityDid).allPages()
        check(page.status == LibraryStatus.OK)
        return page.visibleRecords.mapNotNullTo(mutableSetOf()) { it.value.takedown() }
    }

    suspend fun share(client: XrpcClient, owner: Account, space: SpaceAddress, record: ActivityRecord, run: SharedSummary) {
        put(client, owner, space, record.collection, record.key, record.encode(run),
            requireKnownLexicon = record.collection == SocialSchema.legacyActivity)
    }

    suspend fun withdraw(client: XrpcClient, owner: Account, space: SpaceAddress, record: ActivityRecord) =
        delete(client, owner, space, record.collection, record.key)

    private suspend fun put(
        client: XrpcClient,
        owner: Account,
        space: SpaceAddress,
        type: String,
        key: String,
        record: JsonObject,
        requireKnownLexicon: Boolean = true,
    ) {
        val input = buildMap {
            put("repo", text(owner.did))
            put("space", text(space.toString()))
            put("collection", text(type))
            put("rkey", text(key))
            put("record", record)
            if (requireKnownLexicon) put("validate", JsonPrimitive(true))
        }
        client.postJson("com.atproto.space.putRecord", JsonObject(input))
    }

    private suspend fun delete(client: XrpcClient, owner: Account, space: SpaceAddress, type: String, key: String) {
        try {
            client.postJson("com.atproto.space.deleteRecord", obj(
                "repo" to text(owner.did), "space" to text(space.toString()), "collection" to text(type), "rkey" to text(key),
            ))
        } catch (e: XrpcError) {
            if (!e.hasError("RecordNotFound")) throw e
        }
    }
}

// Weekly rankings need every page. Only the final snapshot reflects removals and new labels.
private suspend fun SpacePage.allPages(): SpacePage {
    var page = this
    while (page.hasMore) page = checkNotNull(page.next())
    return page
}

internal fun org.json.JSONObject.takedown(now: Instant = Instant.now()): String? {
    if (get("val") as String != "!takedown" || (has("neg") && get("neg") as Boolean)) return null
    if (has("exp") && Instant.parse(getString("exp")) <= now) return null
    val target = opt("uri") ?: getJSONObject("subject").get("uri")
    return (target as String).also { require(it.isNotBlank()) }
}

private fun SpaceRecord.runBy(author: Account) =
    decodeRun(uri, author, collection, rkey, Json.parseToJsonElement(value.toString()) as JsonObject)

internal data class FriendEvent(val account: Account, val id: String, val event: String, val createdAt: Instant)
internal data class Snapshot<T>(val entries: List<T>, val status: LibraryStatus)
