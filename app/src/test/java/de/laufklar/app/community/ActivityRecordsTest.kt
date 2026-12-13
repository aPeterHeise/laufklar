package de.laufklar.app.community

import com.sun.net.httpserver.HttpServer
import de.laufklar.app.RunMode
import io.github.kikin81.atproto.runtime.XrpcClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

class ActivityRecordsTest {
    private val author = Account("did:plc:aaaaaaaaaaaaaaaaaaaaaaaa", "runner.example")
    private val friends = SpaceAddress(author.did, SocialSchema.friendRuns)
    private val club = SpaceAddress(munich.did, SocialSchema.clubRuns)
    private val day = LocalDate.parse("2026-12-07")
    private val summary = SharedSummary(day, 5000, 1500, RunMode.TREADMILL)
    private val activity = ActivityRecord("3jzfcijpj2z2a", Instant.parse("2026-12-10T18:45:00Z"))

    private fun item(record: ActivityRecord, value: JsonObject) = obj(
        "collection" to text(record.collection), "rkey" to text(record.key), "value" to value,
    )

    @Test
    fun onlyPreviewAndPublicationMetadataLeaveTheDevice() {
        val value = activity.encode(summary)
        assertEquals(obj(
            "\$type" to text("space.for-my.activity"),
            "sport" to text("run"),
            "environment" to text("indoor"),
            "startedAt" to text("2026-12-07T12:00:00.000Z"),
            "startedAtPrecision" to text("day"),
            "createdAt" to text("2026-12-10T18:45:00Z"),
            "createdWith" to obj("clientId" to text("https://laufklar.apps.pheise.de/oauth-client.json")),
            "distance" to text("5000"),
            "movingTime" to JsonPrimitive(1500),
        ), value)
        val run = requireNotNull(decodeRun(friends, author, item(activity, value)))
        assertEquals("$friends/${author.did}/space.for-my.activity/3jzfcijpj2z2a", run.uri)
        assertEquals(day, run.day)
        assertEquals("Laufband", run.modeLabel)
        assertEquals(1500L, run.activeSeconds)
    }

    @Test
    fun readsOtherAppsLocalDayAndDecimalMetersWithoutRequiringMovingTime() {
        val value = obj(
            "\$type" to text("space.for-my.activity"), "sport" to text("run"), "discipline" to text("trail"),
            "startedAt" to text("2026-12-06T22:30:00Z"), "utcOffsetMinutes" to JsonPrimitive(120),
            "createdAt" to text("2026-12-08T07:01:00Z"), "distance" to text("5000.5"),
            "elapsedTime" to JsonPrimitive(1940), "polyline" to text("unused"),
        )
        val run = requireNotNull(decodeRun(club, author, item(activity, value)))
        assertEquals(day, run.day)
        assertEquals("Draußen", run.modeLabel)
        assertEquals(5001, run.meters)
        assertNull(run.activeSeconds)
        val old = ActivityRecord("old-key", null)
        val previous = requireNotNull(decodeRun(club, author, item(old, old.encode(summary))))
        val ranking = rankWeek(listOf(run, run, previous), day).single()
        assertEquals(10001L, ranking.meters)
        assertEquals(2, ranking.runCount)
    }

    @Test
    fun unrelatedOrMalformedRecordsDoNotScore() {
        val value = activity.encode(summary)
        fun modified(key: String, replacement: JsonPrimitive) =
            decodeRun(club, author, item(activity, JsonObject(value + (key to replacement))))
        assertNull(modified("sport", text("ride")))
        assertNull(modified("\$type", text("de.pheise.apps.laufklar.activity")))
        assertNull(modified("startedAt", text("2026-12-07T08:30:00Z")))
        assertNull(modified("utcOffsetMinutes", JsonPrimitive(60)))
        assertNull(modified("createdAt", text("yesterday")))
        assertNull(modified("movingTime", JsonPrimitive(21601)))
        assertNull(modified("movingTime", text("1500")))
        assertNull(decodeRun(friends, author, item(activity.copy(key = "not-a-tid"), value)))
        for (invalid in listOf(text("NaN"), text("-1"), text("3e2"), text("200000.01"), JsonPrimitive(5000))) {
            val run = requireNotNull(modified("distance", invalid))
            assertNull(run.meters)
            assertTrue(rankWeek(listOf(run), day).isEmpty())
        }
    }

    @Test
    fun olderPendingSharesKeepTheirOriginalAddressAfterRestart() {
        val saved = JSONObject("""{"runId":"old","target":"FRIENDS","state":"WITHDRAWING",
            "day":"2026-12-07","meters":5000,"seconds":1500,"mode":"TREADMILL"}""")
        val publication = Publication.restore(author, saved)
        assertEquals(Delivery.WITHDRAWING, publication.state)
        assertEquals(stableKey("${author.did}/old"), publication.record.key)
        assertEquals("de.pheise.apps.laufklar.activity", publication.record.collection)
        assertEquals(publication, Publication.restore(author, publication.toJson()))
    }

    @Test
    fun signedReadFindsBothFormatsAcrossPagesInOneSpace() {
        val old = ActivityRecord("older", null)
        val queries = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/xrpc/com.atproto.space.listRecords") { exchange ->
            val query = exchange.requestURI.rawQuery
            queries += query
            val response = if ("cursor=more" in query) {
                obj("records" to JsonArray(listOf(item(old, old.encode(summary)))))
            } else {
                obj("records" to JsonArray(listOf(item(activity, activity.encode(summary)))), "cursor" to text("more"))
            }
            val body = response.toString().encodeToByteArray()
            val signed = exchange.requestHeaders.containsKey("Signature")
            exchange.sendResponseHeaders(if (signed) 200 else 401, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val credential = SpaceCredential(friends, "http://127.0.0.1:${server.address.port}", "test", key)
            HttpClient(CIO).use { http ->
                val items = runBlocking { SpaceTransport(http).records(credential, author.did) }
                val runs = items.mapNotNull { decodeRun(friends, author, it) }
                assertEquals(10000L, rankWeek(runs, day).single().meters)
            }
        } finally {
            server.stop(0)
        }
        assertEquals(2, queries.size)
        assertTrue(queries.all { "collection=" !in it && "space=" in it && "repo=" in it })
    }

    @Test
    fun bothAudiencesUsePrivateSpaceWritesAndReuseTheirOwnTidOnRetryEditAndWithdrawal() {
        val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/xrpc/") { exchange ->
            val input = exchange.requestBody.bufferedReader().use { Json.decodeFromString<JsonObject>(it.readText()) }
            requests += exchange.requestURI.path to input
            val body = "{}".encodeToByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            HttpClient(CIO).use { http ->
                val client = XrpcClient("http://127.0.0.1:${server.address.port}", http)
                val protocol = CommunityProtocol(http)
                runBlocking {
                    for ((target, space) in listOf(ShareTarget.FRIENDS to friends, ShareTarget.MUNICH to club)) {
                        val run = if (target == ShareTarget.FRIENDS) summary else summary.copy(mode = RunMode.OUTDOOR)
                        val pending = Publication("local", target, Delivery.SHARING, run, ActivityRecord.create())
                        protocol.share(client, author, space, pending.record, run)
                        val restored = Publication.restore(author, JSONObject(pending.toJson().toString()))
                        protocol.share(client, author, space, restored.record, restored.summary)
                        protocol.share(client, author, space, restored.record, run.copy(meters = 5123))
                        protocol.withdraw(client, author, space, restored.record)
                    }
                }
            }
        } finally {
            server.stop(0)
        }
        assertEquals(8, requests.size)
        assertTrue(requests.first().second.string("rkey")!! < requests.last().second.string("rkey")!!)
        requests.chunked(4).forEachIndexed { index, operations ->
            val (create, retry, edit, delete) = operations.map { it.second }
            assertEquals(create, retry)
            assertEquals(List(3) { "/xrpc/com.atproto.space.putRecord" } + "/xrpc/com.atproto.space.deleteRecord",
                operations.map { it.first })
            val key = requireNotNull(create.string("rkey"))
            assertTrue(key.matches(Regex("[2-7a-j][2-7a-z]{12}")))
            for ((_, input) in operations) {
                assertEquals(author.did, input.string("repo"))
                assertEquals(listOf(friends, club)[index].toString(), input.string("space"))
                assertEquals("space.for-my.activity", input.string("collection"))
                assertEquals(key, input.string("rkey"))
                assertFalse("validate" in input)
            }
            val value = requireNotNull(create.field("record"))
            assertEquals(listOf("indoor", "outdoor")[index], value.string("environment"))
            assertEquals(JsonObject(value + ("distance" to text("5123"))), edit.field("record"))
            assertFalse("record" in delete)
        }
    }
}
