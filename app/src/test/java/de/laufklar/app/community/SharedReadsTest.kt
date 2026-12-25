package de.laufklar.app.community

import de.laufklar.app.RunMode
import de.pheise.vibemarket.LibraryStatus
import de.pheise.vibemarket.MembershipState
import de.pheise.vibemarket.group
import de.pheise.vibemarket.VibeError
import de.pheise.vibemarket.VibeMarket
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.util.Base64

class SharedReadsTest {
    private val a = Account("did:plc:aaaaaaaaaaaaaaaaaaaaaaaa", "a.example")
    private val b = Account("did:plc:bbbbbbbbbbbbbbbbbbbbbbbb", "b.example")
    private val origin = "https://pds.example"
    private val day = LocalDate.parse("2026-12-07")

    private fun token(kind: String, did: String, space: String, key: String? = null): String {
        fun encode(obj: JSONObject) = Base64.getUrlEncoder().withoutPadding().encodeToString(obj.toString().toByteArray())
        val header = JSONObject().put("typ", "atproto-space-$kind+jwt").put("kid", "#atproto")
        val now = Instant.now().epochSecond
        val body = JSONObject().put("iss", did).put("sub", space).put("iat", now).put("exp", now + 60)
        if (key == null) body.put("aud", space.split('/')[1] + "#atproto_pds")
        else body.put("cnf", JSONObject().put("kid", key))
        return encode(header) + "." + encode(body) + ".test"
    }

    private fun session(
        owner: Account,
        personal: (String, JSONObject?) -> JSONObject = { path, _ -> error("Unexpected XRPC $path") },
        read: (String) -> JSONObject,
    ) = SpaceFixture.offline(
        VibeMarket(owner.did) { path, body ->
            if (!path.startsWith("/xrpc/com.atproto.space.getDelegationToken?space="))
                return@VibeMarket personal(path, body)
            assertNull(body)
            val space = URLDecoder.decode(path.substringAfter("space="), "UTF-8")
            JSONObject().put("token", token("delegation", owner.did, space))
        }, origin,
    ) { url, headers, body, _ ->
        when {
            url.startsWith("https://plc.directory/") -> JSONObject().put("id", url.substringAfterLast('/'))
                .put("service", JSONArray().put(JSONObject().put("id", "#atproto_pds")
                    .put("type", "AtprotoPersonalDataServer").put("serviceEndpoint", origin)))
            url.endsWith(".authorizeSpaceSync") -> {
                val space = body.getString("space")
                JSONObject().put("credential", token("credential", space.split('/')[1], space, body.getString("credentialKey")))
            }
            else -> {
                assertTrue(headers.containsKey("Signature"))
                read(URLDecoder.decode(url, "UTF-8"))
            }
        }
    }

    private fun runs(next: Boolean): JSONObject {
        val record = if (next) ActivityRecord("older", null) else ActivityRecord("3jzfcijpj2z2a", Instant.now())
        val value = record.encode(SharedSummary(day, 5000, 1500, RunMode.OUTDOOR))
        val row = JSONObject().put("collection", record.collection).put("rkey", record.key).put("value", JSONObject(value.toString()))
        return JSONObject().put("records", JSONArray().put(row)).put("cursor", if (next) null else "more")
    }

    @Test
    fun signedReadFindsBothFormatsAndDiscardsRevokedRows() = runBlocking {
        HttpClient(CIO).use { http ->
            val protocol = CommunityProtocol(http)
            var denied = false
            session(a) { url ->
                assertTrue("repo=" + a.did in url && "collection=" !in url)
                if (denied && "cursor=more" in url) throw VibeError(403, "NotAuthorized")
                runs("cursor=more" in url)
            }.use {
                val result = protocol.friendRuns(it, a, emptyList())
                assertEquals(LibraryStatus.OK, result.status)
                assertEquals(10000L, rankWeek(result.entries, day).single().meters)
                denied = true
                val revoked = protocol.friendRuns(it, a, emptyList())
                assertEquals(LibraryStatus.DENIED, revoked.status)
                assertTrue(revoked.entries.isEmpty())
            }
        }
    }

    @Test
    fun accountSwitchInvalidatesPagesAndDoesNotMaskDenialAsEmpty() = runBlocking {
        val first = session(a) { runs(false) }
        val page = first.openSharedSpace(a.did, SocialSchema.friendRuns).records(setOf(SocialSchema.activity), a.did)
        assertEquals(1, page.visibleRecords.size)
        first.close()
        assertTrue(page.visibleRecords.isEmpty())
        assertNull(page.next())
        assertThrows(CancellationException::class.java) { first.openSharedSpace(a.did, SocialSchema.friendRuns) }
        HttpClient(CIO).use { http ->
            val protocol = CommunityProtocol(http)
            session(b) { throw VibeError(403, "Forbidden") }.use {
                assertEquals(LibraryStatus.DENIED, protocol.friendRuns(it, b, emptyList()).status)
                val denied = it.group(munich.did, origin).status()
                assertEquals(LibraryStatus.DENIED, denied.status)
                assertEquals(ClubAccess.VISITOR, denied.access(false))
                assertEquals(ClubAccess.PENDING, denied.access(true))
            }
            session(a) { JSONObject().put("records", JSONArray()) }.use {
                assertEquals(Snapshot<SharedRun>(emptyList(), LibraryStatus.OK), protocol.friendRuns(it, a, emptyList()))
            }
        }
    }

    @Test
    fun confirmationUsesPersonalDidAndPermitsAnUnknownLexicon() = runBlocking {
        var confirmation: JSONObject? = null
        val members = SpaceAddress(munich.did, "org.atgrp.members").toString()
        val confirmationUri = "$members/" + a.did + "/org.atgrp.confirmation/self"
        session(a, personal = { path, body ->
            when {
                path.contains(".getRecord?") -> confirmation
                    ?: throw VibeError(404, "RecordNotFound")
                path.endsWith(".putRecord") -> {
                    val request = requireNotNull(body)
                    assertFalse(request.has("validate"))
                    assertEquals(a.did, request.getString("repo"))
                    assertEquals(members, request.getString("space"))
                    assertEquals("org.atgrp.confirmation", request.getString("collection"))
                    assertEquals("self", request.getString("rkey"))
                    val value = request.getJSONObject("record")
                    assertEquals("org.atgrp.confirmation", value.getString("\$type"))
                    Instant.parse(value.getString("createdAt"))
                    JSONObject().put("uri", confirmationUri).put("value", value).also { confirmation = it }
                }
                else -> error("Unexpected XRPC $path")
            }
        }) {
            val value = JSONObject().put("\$type", "org.atgrp.membership").put("roles", JSONArray().put("member"))
            val row = JSONObject().put("collection", "org.atgrp.membership").put("rkey", a.did).put("value", value)
            JSONObject().put("records", JSONArray().put(row))
        }.use {
            val group = it.group(munich.did, origin)
            assertEquals(ClubAccess.CONFIRM, group.status().access(false))
            assertEquals(MembershipState.CONFIRMED, group.confirm().state)
            assertEquals(ClubAccess.MEMBER, group.status().access(false))
        }
    }

    @Test
    fun moderationChecksBothSpacesAndFailsClosedBeforeReadingAuthors() = runBlocking {
        HttpClient(CIO).use { http ->
            val seen = mutableListOf<String>()
            session(a) { url ->
                seen += url
                assertTrue("collection=" + SocialSchema.label in url)
                if (SocialSchema.clubRuns in url) throw VibeError(403, "Forbidden")
                JSONObject().put("records", JSONArray())
            }.use {
                val result = CommunityProtocol(http).clubRuns(it, munich)
                assertTrue(result.entries.isEmpty())
                assertEquals(LibraryStatus.UNAVAILABLE, result.status)
                assertEquals(2, seen.size)
                assertTrue("org.atgrp.members" in seen.first())
            }
        }
        val label = JSONObject().put("val", "!takedown").put("uri", b.did)
        assertEquals(b.did, label.takedown())
        assertNull(label.put("neg", true).takedown())
        assertNull(label.put("neg", false).put("exp", "2020-01-01T00:00:00Z").takedown())
    }
}
