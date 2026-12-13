package de.laufklar.app.community

import de.pheise.vibemarket.Category
import de.pheise.vibemarket.LibraryPage
import de.pheise.vibemarket.LibraryRecord
import de.pheise.vibemarket.VibeError
import de.pheise.vibemarket.VibeMarket
import io.github.kikin81.atproto.runtime.XrpcClient
import io.github.kikin81.atproto.runtime.XrpcError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

// Keep OAuth, DPoP and refresh in the same signed client as the existing feed.
internal fun XrpcClient.runningLibrary(owner: Account) = VibeMarket(owner.did) { path, body ->
    val url = URI(path)
    require(!url.isAbsolute && url.authority == null && url.path.startsWith("/xrpc/com.atproto."))
    val method = url.path.removePrefix("/xrpc/")
    try {
        val result = if (body == null) {
            val params = url.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to text(URLDecoder.decode(it.substringAfter('='), "UTF-8"))
            }
            queryJson(method, JsonObject(params))
        } else {
            postJson(method, Json.parseToJsonElement(body.toString()) as JsonObject)
        }
        JSONObject(result.toString())
    } catch (e: XrpcError) {
        throw VibeError(e.status, e.errorName)
    }
}

internal enum class LibraryKind(val label: String) {
    MEMBERSHIPS("Öffentliche Clubmitgliedschaften"),
    FRIENDS("Private Kontakte"),
    ACTIVITIES("Private Läufe");

    fun summary(record: LibraryRecord): String? {
        if (this != ACTIVITIES) return record.identity
        val run = record.value
        if (run.optString("sport") != "run") return null
        return listOfNotNull(
            run.optString("startedAt").take(10),
            run.optString("distance").toDoubleOrNull()?.let { "$it m" },
            run.optInt("movingTime").takeIf { it > 0 }?.let { "$it s" },
        ).joinToString(" · ")
    }
}

internal class LibraryList(val kind: LibraryKind, val page: LibraryPage, earlier: List<String> = emptyList()) {
    val entries = earlier + page.records.mapNotNull(kind::summary)
    suspend fun more() = page.next()?.let { LibraryList(kind, it, entries) }
}

internal suspend fun VibeMarket.readLibrary(): List<LibraryList> {
    val library = openLibrary(Category.RUNNING)
    check(library.did == did)
    return listOf(
        LibraryList(LibraryKind.MEMBERSHIPS, library.memberships),
        LibraryList(LibraryKind.FRIENDS, library.friends),
        LibraryList(LibraryKind.ACTIVITIES, library.activities),
    )
}

internal data class People(
    val query: String,
    val matches: List<Account>,
    val cursor: String? = null,
    val names: Map<String, String> = emptyMap(),
)

internal suspend fun VibeMarket.people(query: String, exact: Boolean, previous: People?): People {
    if (exact) {
        val handle = query.trim().removePrefix("@").lowercase()
        return People(query, listOf(Account(resolveHandle(handle, SocialSchema.directory), handle)))
    }
    val page = searchPeople(query, previous?.cursor, SocialSchema.directory)
    val actors = page.getJSONArray("actors")
    val names = previous?.names.orEmpty().toMutableMap()
    val matches = List(actors.length()) {
        val actor = actors.getJSONObject(it)
        val did = actor.getString("did")
        actor.optString("displayName").takeIf { it.isNotBlank() }?.let { name -> names[did] = name }
        Account(did, actor.getString("handle"))
    }
    return People(query, (previous?.matches.orEmpty() + matches).distinctBy(Account::did),
        page.optString("cursor").takeIf { it.isNotBlank() && it != previous?.cursor }, names)
}
