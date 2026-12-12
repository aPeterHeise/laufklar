package de.laufklar.app.community

import io.github.kikin81.atproto.runtime.NoXrpcParams
import io.github.kikin81.atproto.runtime.UnitResponseSerializer
import io.github.kikin81.atproto.runtime.XrpcClient
import io.github.kikin81.atproto.runtime.XrpcError
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.math.BigInteger
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

internal fun obj(vararg values: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*values))
internal fun text(value: String) = JsonPrimitive(value)
internal fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.objects(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun JsonObject.field(key: String) = this[key] as? JsonObject
internal fun Throwable.hasError(vararg names: String) = this is XrpcError && errorName in names

internal suspend fun XrpcClient.queryJson(method: String, parameters: JsonObject): JsonObject =
    query(method, parameters, JsonObject.serializer(), JsonObject.serializer())

internal suspend fun XrpcClient.postJson(method: String, input: JsonObject, proxy: String? = null): JsonObject =
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), JsonObject.serializer(), proxy = proxy)

internal suspend fun XrpcClient.sendJson(method: String, input: JsonObject, proxy: String? = null) {
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), UnitResponseSerializer, proxy = proxy)
}

internal class SpaceTransport(private val http: HttpClient) {
    suspend fun identity(handle: String): Account {
        val normalized = handle.trim().removePrefix("@").lowercase(java.util.Locale.ROOT)
        require(handlePattern.matches(normalized)) { "Gib einen vollständigen AT-Protocol-Handle ein." }
        val discovery = XrpcClient("https://public.api.bsky.app", http)
        val did = checkNotNull(discovery.queryJson("com.atproto.identity.resolveHandle", obj("handle" to text(normalized))).string("did"))
        val doc = document(did)
        require("at://$normalized" in doc.aliases) { "Der Handle konnte nicht bestätigt werden." }
        return Account(did, normalized)
    }

    suspend fun account(did: String): Account = document(did).let { Account(did, it.aliases.firstOrNull()?.removePrefix("at://") ?: did) }

    suspend fun pds(did: String): String = document(did).endpoint

    private suspend fun document(did: String): IdentityDocument {
        val url = when {
            plcPattern.matches(did) -> "https://plc.directory/$did"
            did.startsWith("did:web:") -> {
                val parts = did.removePrefix("did:web:").split(':')
                require(handlePattern.matches(parts.first()) && parts.drop(1).all(segmentPattern::matches))
                if (parts.size == 1) "https://${parts.first()}/.well-known/did.json"
                else "https://${parts.first()}/${parts.drop(1).joinToString("/")}/did.json"
            }
            else -> error("Unbekannte AT-Protocol-Identität.")
        }
        val response = http.get(url)
        check(response.status.value in 200..299) { "Kontoserver konnte nicht ermittelt werden." }
        val doc = Json.parseToJsonElement(response.bodyAsText()) as JsonObject
        require(doc.string("id") == did)
        val service = doc.objects("service").firstOrNull {
            it.string("id") in setOf("#atproto_pds", "$did#atproto_pds") && it.string("type") == "AtprotoPersonalDataServer"
        }
        val endpoint = URI.create(checkNotNull(service?.string("serviceEndpoint")))
        require(endpoint.scheme == "https" && endpoint.host != null && endpoint.rawUserInfo == null &&
            endpoint.rawQuery == null && endpoint.rawFragment == null && endpoint.port in setOf(-1, 443) &&
            (endpoint.rawPath.isEmpty() || endpoint.rawPath == "/"))
        val aliases = (doc["alsoKnownAs"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .filter { it.startsWith("at://") && handlePattern.matches(it.removePrefix("at://")) }
        return IdentityDocument(endpoint.toString().trimEnd('/'), aliases)
    }

    suspend fun credential(space: SpaceAddress, user: XrpcClient? = null): SpaceCredential {
        val host = pds(space.authority)
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val key = compressedDidKey(pair.public as ECPublicKey)
        val arguments = mutableMapOf("space" to text(space.toString()), "credentialKey" to text(key))
        if (user != null) {
            val result = user.queryJson("com.atproto.space.getDelegationToken", obj("space" to text(space.toString())))
            arguments["delegationToken"] = text(checkNotNull(result.string("token")))
        }
        val data = XrpcClient(host, http).postJson("com.atproto.space.authorizeSpaceSync", JsonObject(arguments))
        return SpaceCredential(space, host, checkNotNull(data.string("credential")), pair)
    }

    suspend fun writers(credential: SpaceCredential): List<String> {
        val writers = linkedSetOf<String>()
        paginate { cursor ->
            val response = read(
                credential.host, credential.space.authority, credential, "com.atproto.space.listWriters",
                mapOf("space" to credential.space.toString(), "limit" to "200"), cursor,
            )
            for (record in response.objects("repos")) {
                val did = record.string("repo") ?: continue
                if (record.string("repoRev") != null) writers.add(did) else writers.remove(did)
            }
            response.string("cursor")
        }
        return writers.toList()
    }

    suspend fun records(credential: SpaceCredential, authorDid: String, collection: String? = null): List<JsonObject> {
        val endpoint = if (authorDid == credential.space.authority) credential.host else pds(authorDid)
        val records = mutableListOf<JsonObject>()
        val params = buildMap {
            put("space", credential.space.toString())
            put("repo", authorDid)
            put("limit", "100")
            if (collection != null) put("collection", collection)
        }
        try {
            paginate { cursor ->
                val response = read(endpoint, authorDid, credential, "com.atproto.space.listRecords", params, cursor)
                records += response.objects("records")
                response.string("cursor")
            }
        } catch (e: XrpcError) {
            if (e.errorName != "RepoNotFound" || records.isNotEmpty()) throw e
        }
        return records
    }

    suspend fun record(credential: SpaceCredential, authorDid: String, collection: String, rkey: String): JsonObject? =
        records(credential, authorDid, collection).firstOrNull { it.string("rkey") == rkey }?.field("value")

    private suspend fun read(
        endpoint: String, audience: String, credential: SpaceCredential, method: String,
        params: Map<String, String>, cursor: String? = null,
    ): JsonObject {
        val signed = credential.headers(audience)
        val response = http.get("$endpoint/xrpc/$method") {
            params.forEach { (key, value) -> parameter(key, value) }
            parameter("cursor", cursor)
            headers { signed.forEach { (name, value) -> append(name, value) } }
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            val error = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
            throw XrpcError(error?.string("error") ?: "Unknown", null, response.status.value)
        }
        return Json.parseToJsonElement(body) as JsonObject
    }

    private suspend fun paginate(readPage: suspend (String?) -> String?) {
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        repeat(30) {
            cursor = readPage(cursor)
            val next = cursor ?: return
            check(seen.add(next)) { "Der Server hat die Seite wiederholt." }
        }
        error("Der abgerufene Stand ist unvollständig.")
    }

    private data class IdentityDocument(val endpoint: String, val aliases: List<String>)

    private companion object {
        val handlePattern = Regex("(?=.{3,253}$)([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z][a-zA-Z0-9-]{0,62}")
        val plcPattern = Regex("did:plc:[a-z2-7]{24}")
        val segmentPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    }
}

internal class SpaceCredential(val space: SpaceAddress, val host: String, private val token: String, private val key: KeyPair) {
    fun headers(audience: String): Map<String, String> {
        val auth = "Atproto-Space-Credential $token"
        val params = """("authorization" "atproto-space-audience");tag="atproto-space-credential""""
        val message = """"authorization": $auth""" + "\n" +
            """"atproto-space-audience": $audience""" + "\n" + """"@signature-params": $params"""
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(message.encodeToByteArray())
            ecdsaRaw(sign())
        }
        return mapOf(
            "Authorization" to auth,
            "Atproto-Space-Audience" to audience,
            "Signature-Input" to "sig=$params",
            "Signature" to "sig=:${Base64.getEncoder().encodeToString(signature)}:",
        )
    }
}

private fun BigInteger.bytes32(): ByteArray {
    val bytes = toByteArray()
    val from = (bytes.size - 32).coerceAtLeast(0)
    return ByteArray(32).also { bytes.copyInto(it, 32 - bytes.size + from, from) }
}

internal fun ecdsaRaw(der: ByteArray): ByteArray {
    require(der.size >= 8 && der[0] == 0x30.toByte() && der[2] == 0x02.toByte())
    val rEnd = 4 + der[3].toInt()
    require(rEnd + 2 < der.size && der[rEnd] == 0x02.toByte() && rEnd + 2 + der[rEnd + 1].toInt() == der.size)
    val r = BigInteger(1, der.copyOfRange(4, rEnd))
    val s = BigInteger(1, der.copyOfRange(rEnd + 2, der.size))
    val order = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    return r.bytes32() + minOf(s, order.subtract(s)).bytes32()
}

internal fun compressedDidKey(key: ECPublicKey): String {
    val point = key.w
    val bytes = byteArrayOf(0x80.toByte(), 0x24, if (point.affineY.testBit(0)) 3 else 2) + point.affineX.bytes32()
    val base = BigInteger.valueOf(58L)
    val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    var number = BigInteger(1, bytes)
    val encoded = StringBuilder()
    while (number.signum() > 0) {
        val (quotient, remainder) = number.divideAndRemainder(base)
        encoded.append(alphabet[remainder.toInt()])
        number = quotient
    }
    return "did:key:z${encoded.reverse()}"
}
