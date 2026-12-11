package de.laufklar.app.community

import de.laufklar.app.RunMode
import io.github.kikin81.atproto.runtime.XrpcClient
import io.github.kikin81.atproto.runtime.XrpcError
import io.ktor.client.HttpClient
import io.ktor.client.request.headers
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDate

internal class CommunityProtocol(private val http: HttpClient) {
    private val spaces = SpaceTransport(http)
    private val recordKey = Regex("[A-Za-z0-9._~:-]{1,512}")

    suspend fun find(handle: String) = spaces.identity(handle)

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

    suspend fun friendEvents(client: XrpcClient, owner: Account): Snapshot<FriendEvent> {
        val credential = spaces.credential(SpaceAddress(owner.did, SocialSchema.friendInbox), client)
        return loadWriters(spaces.writers(credential)) { did ->
            if (did == owner.did) return@loadWriters emptyList()
            val profile = spaces.account(did)
            spaces.records(credential, did, SocialSchema.friendEvent).mapNotNull { record ->
                val value = record.field("value") ?: return@mapNotNull null
                val id = value.string("requestId") ?: return@mapNotNull null
                val event = value.string("event") ?: return@mapNotNull null
                if (value.string("\$type") != SocialSchema.friendEvent || value.string("recipient") != owner.did ||
                    id.length != 36 || runCatching { java.util.UUID.fromString(id).toString() }.getOrNull() != id ||
                    event !in setOf("request", "accept", "confirm", "remove")
                ) return@mapNotNull null
                val createdAt = runCatching { Instant.parse(value.string("createdAt")) }.getOrNull() ?: return@mapNotNull null
                FriendEvent(profile, id, event, createdAt)
            }
        }
    }

    suspend fun friendRuns(client: XrpcClient, owner: Account, friends: List<Friend>): Snapshot<SharedRun> =
        loadWriters(listOf(owner) + friends.filter { it.status == Friendship.FRIEND }.map { it.account }) { author ->
            val space = SpaceAddress(author.did, SocialSchema.friendRuns)
            val credential = try {
                spaces.credential(space, client)
            } catch (e: XrpcError) {
                if (author.did != owner.did && e.hasError("SpaceNotFound", "SpaceDeleted", "AccountNotAuthorized", "NotAuthorized")) {
                    return@loadWriters emptyList()
                }
                throw e
            }
            readRuns(credential, author)
        }

    suspend fun clubProfile(club: CommunityClub): ClubView {
        val credential = spaces.credential(SpaceAddress(club.did, "org.atgrp.meta"))
        val about = spaces.record(credential, club.did, "org.atgrp.about", "self")
        val config = spaces.record(credential, club.did, "org.atgrp.config", "self")
        return ClubView(club, about?.string("displayName") ?: club.name,
            about?.string("description") ?: "Laufcommunity in ${club.city}", inviteOnly = config?.string("joinPolicy") == "invite")
    }

    suspend fun clubAccess(client: XrpcClient, owner: Account, club: CommunityClub, requested: Boolean): ClubAccess {
        val members = SpaceAddress(club.did, "org.atgrp.members")
        return try {
            val credential = spaces.credential(members, client)
            if (spaces.record(credential, club.did, "org.atgrp.membership", owner.did) == null) {
                if (requested) ClubAccess.PENDING else ClubAccess.VISITOR
            } else if (spaces.record(credential, owner.did, "org.atgrp.confirmation", "self") == null) {
                ClubAccess.CONFIRM
            } else {
                ClubAccess.MEMBER
            }
        } catch (e: XrpcError) {
            if (!e.hasError("SpaceNotFound", "AccountNotAuthorized", "NotAuthorized", "RecordNotFound")) throw e
            if (requested) ClubAccess.PENDING else ClubAccess.VISITOR
        }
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
        val endpoint = spaces.pds(club.did)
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

    suspend fun clubRuns(client: XrpcClient, club: CommunityClub): Snapshot<SharedRun> {
        val space = SpaceAddress(club.did, SocialSchema.clubRuns)
        val credential = spaces.credential(space, client)
        val moderation = spaces.records(credential, club.did, SocialSchema.label).mapNotNull {
            val label = it.field("value") ?: return@mapNotNull null
            if (label.string("val") == "!takedown" && !label.flag("neg")) label.field("subject")?.string("uri") else null
        }.toSet()
        return loadWriters(spaces.writers(credential).filterNot { it in moderation || "at://$it" in moderation }) { did ->
            readRuns(credential, spaces.account(did)).filterNot { it.uri in moderation }
        }
    }

    private suspend fun readRuns(credential: SpaceCredential, author: Account): List<SharedRun> =
        spaces.records(credential, author.did, SocialSchema.activity).mapNotNull { item ->
            val value = item.field("value") ?: return@mapNotNull null
            if (value.string("\$type") != SocialSchema.activity) return@mapNotNull null
            val rkey = item.string("rkey")?.takeIf(recordKey::matches) ?: return@mapNotNull null
            val uri = "${credential.space}/${author.did}/${SocialSchema.activity}/$rkey"
            val day = runCatching { LocalDate.parse(value.string("day")) }.getOrNull() ?: return@mapNotNull null
            val meters = (value["meters"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..200_000 } ?: return@mapNotNull null
            val time = (value["activeSeconds"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..21_600 } ?: return@mapNotNull null
            val mode = RunMode.entries.firstOrNull { it.name == value.string("mode") } ?: return@mapNotNull null
            SharedRun(uri, author, day, meters, time.toLong(), mode)
        }

    suspend fun share(client: XrpcClient, owner: Account, space: SpaceAddress, key: String, run: SharedSummary) {
        put(client, owner, space, SocialSchema.activity, key, obj(
            "\$type" to text(SocialSchema.activity), "day" to text(run.day.toString()), "meters" to JsonPrimitive(run.meters),
            "activeSeconds" to JsonPrimitive(run.activeSeconds), "mode" to text(run.mode.name),
        ))
    }

    suspend fun withdraw(client: XrpcClient, owner: Account, space: SpaceAddress, key: String) =
        delete(client, owner, space, SocialSchema.activity, key)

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

    private suspend fun <T, R> loadWriters(writers: List<T>, load: suspend (T) -> List<R>): Snapshot<R> {
        val records = mutableListOf<R>()
        var incomplete = false
        for (writer in writers.take(100)) {
            try {
                records += load(writer)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                incomplete = true
            }
        }
        return Snapshot(records, incomplete || writers.size > 100)
    }
}

internal data class FriendEvent(val account: Account, val id: String, val event: String, val createdAt: Instant)
internal data class Snapshot<T>(val entries: List<T>, val incomplete: Boolean)
