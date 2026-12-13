package de.laufklar.app.community

import io.github.kikin81.atproto.runtime.NoXrpcParams
import io.github.kikin81.atproto.runtime.UnitResponseSerializer
import io.github.kikin81.atproto.runtime.XrpcClient
import io.github.kikin81.atproto.runtime.XrpcError
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun obj(vararg values: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*values))
internal fun text(value: String) = JsonPrimitive(value)
internal fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.field(key: String) = this[key] as? JsonObject
internal fun Throwable.hasError(vararg names: String) = this is XrpcError && errorName in names

internal suspend fun XrpcClient.queryJson(method: String, parameters: JsonObject): JsonObject =
    query(method, parameters, JsonObject.serializer(), JsonObject.serializer())

internal suspend fun XrpcClient.postJson(method: String, input: JsonObject): JsonObject =
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), JsonObject.serializer())

internal suspend fun XrpcClient.sendJson(method: String, input: JsonObject) {
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), UnitResponseSerializer)
}

internal class IdentityLookup(private val http: HttpClient) {
    suspend fun verify(account: Account) {
        require(account.handle in handles(account.did))
    }

    suspend fun account(did: String) = Account(did, handles(did).firstOrNull() ?: did)

    private suspend fun handles(did: String) = (document(did)["alsoKnownAs"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.contentOrNull?.takeIf { uri -> uri.startsWith("at://") }
            ?.removePrefix("at://")?.takeIf(handlePattern::matches)
    }

    private suspend fun document(did: String): JsonObject {
        val url = when {
            plcPattern.matches(did) -> "https://plc.directory/$did"
            did.startsWith("did:web:") -> {
                val origin = "https://" + did.removePrefix("did:web:")
                require(origin in SocialSchema.trustedOrigins)
                "$origin/.well-known/did.json"
            }
            else -> error("Unbekannte AT-Protocol-Identität.")
        }
        val response = http.get(url)
        check(response.status.value in 200..299) { "Kontoserver konnte nicht ermittelt werden." }
        val doc = Json.parseToJsonElement(response.bodyAsText()) as JsonObject
        require(doc.string("id") == did)
        return doc
    }

    private companion object {
        val handlePattern = Regex("(?=.{3,253}$)([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z][a-zA-Z0-9-]{0,62}")
        val plcPattern = Regex("did:plc:[a-z2-7]{24}")
    }
}
