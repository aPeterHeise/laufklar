package de.laufklar.app.community

import com.sun.net.httpserver.HttpServer
import de.laufklar.app.RunMode
import de.pheise.vibemarket.LibraryStatus.*
import de.pheise.vibemarket.VibeError
import de.pheise.vibemarket.VibeMarket
import io.github.kikin81.atproto.runtime.XrpcClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

class RunningLibraryTest {
    @Test
    fun signedAdapterPreservesPermissionsCursorsAndAccountBoundaries() {
        val first = Account("did:plc:aaaaaaaaaaaaaaaaaaaaaaaa", "a.example")
        val second = Account("did:plc:bbbbbbbbbbbbbbbbbbbbbbbb", "b.example")
        val space = "at:space/${first.did}/de.pheise.vibemarket.personal/self"
        val reads = CopyOnWriteArrayList<String>()
        val writes = CopyOnWriteArrayList<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/xrpc/") { exchange ->
            val uri = exchange.requestURI
            val query = uri.rawQuery.orEmpty().split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            var status = 200
            val body = JSONObject()
            val records = JSONArray()
            when (uri.path.substringAfterLast('.')) {
                "getSpace" -> if (query["space"] == space) {
                    body.put("space", space).put("policy", JSONObject().put("\$type", "com.atproto.personalspace.policy"))
                } else {
                    status = 403
                    body.put("error", "Forbidden")
                }
                "listRecords" -> {
                    reads.add(query.getValue("collection"))
                    if (query["repo"] == first.did && query["collection"] == "de.pheise.vibemarket.membership") {
                        records.put(JSONObject().put("value", JSONObject().put("community", "club-a")))
                        if (query["cursor"] == "a +/&") {
                            records.put(JSONObject().put("value", JSONObject().put("community", "club-b")))
                        } else body.put("cursor", "a +/&")
                    }
                    body.put("records", records)
                }
                "createRecord" -> {
                    writes.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
                    body.put("uri", "at://test").put("cid", "test")
                }
                else -> status = 404
            }
            val bytes = body.toString().encodeToByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            HttpClient(CIO).use { http ->
                val client = XrpcClient("http://127.0.0.1:${server.address.port}", http)
                runBlocking {
                    val sdk = client.runningLibrary(first)
                    val one = sdk.readLibrary().associateBy { it.kind }
                    assertEquals(3, reads.size)
                    assertEquals(3, reads.distinct().size)
                    val clubs = one.getValue(LibraryKind.MEMBERSHIPS)
                    assertTrue(clubs.page.hasMore)
                    assertEquals(listOf("club-a"), clubs.entries)
                    assertEquals(listOf("club-a", "club-b"), clubs.more()?.entries)
                    assertEquals(4, reads.size)
                    assertEquals("de.pheise.vibemarket.membership", reads.last())
                    assertEquals(OK, one.getValue(LibraryKind.FRIENDS).page.status)
                    val two = client.runningLibrary(second).readLibrary()
                    assertEquals(listOf(OK, DENIED, DENIED), two.map { it.page.status })
                    assertTrue(two.all { it.entries.isEmpty() })
                    val again = client.runningLibrary(first.copy(handle = "changed.example")).readLibrary()
                    assertEquals(clubs.entries, again.single { it.kind == LibraryKind.MEMBERSHIPS }.entries)
                    assertTrue(writes.isEmpty())
                    sdk.save(SharedSummary(LocalDate.parse("2026-12-01"), 5000, 1500, RunMode.OUTDOOR).privateRun())
                    val write = writes.single()
                    assertEquals(first.did, write.getString("repo"))
                    assertEquals(space, write.getString("space"))
                    assertEquals("space.for-my.activity", write.getString("collection"))
                    assertEquals(setOf("\$type", "sport", "startedAt", "startedAtPrecision", "distance", "movingTime", "createdAt"),
                        write.getJSONObject("record").keys().asSequence().toSet())
                }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun onlyExplicitSpaceNotFoundAllowsCreation() = runBlocking {
        for ((error, expected) in listOf(
            VibeError(404, "SpaceNotFound") to MISSING_SPACE,
            VibeError(404, "NotFound") to UNAVAILABLE,
            VibeError(401, "AuthRequired") to DENIED,
        )) {
            val sdk = VibeMarket("did:plc:runner") { _, _ -> throw error }
            val library = sdk.readLibrary()
            assertTrue(library.filter { it.kind != LibraryKind.MEMBERSHIPS }.all { it.page.status == expected })
            assertFalse(library.first().page.status == MISSING_SPACE)
        }
    }

    @Test
    fun repeatedCursorKeepsEarlierRunsAndDeduplicatesByKey() = runBlocking {
        val sdk = VibeMarket("did:plc:runner") { path, _ ->
            when {
                "getSpace" in path -> JSONObject().put("space", "at:space/did:plc:runner/de.pheise.vibemarket.personal/self")
                    .put("policy", JSONObject().put("\$type", "com.atproto.personalspace.policy"))
                "space.for-my.activity" in path -> {
                    val keys = if ("cursor=" in path) listOf("a", "b") else listOf("a")
                    val run = JSONObject("""{"sport":"run","startedAt":"2026-12-01T12:00:00.000Z","distance":"5000"}""")
                    JSONObject().put("cursor", "same").put("records", JSONArray(keys.map { JSONObject().put("rkey", it).put("value", run) }))
                }
                else -> JSONObject().put("records", JSONArray())
            }
        }
        val first = sdk.readLibrary().single { it.kind == LibraryKind.ACTIVITIES }
        val next = checkNotNull(first.more())
        assertEquals(first.entries + first.entries, next.entries)
        assertEquals(2, next.entries.size)
        assertEquals(PARTIAL, next.page.status)
        assertFalse(next.page.hasMore)
    }
}
