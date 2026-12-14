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
import kotlinx.serialization.json.contentOrNull
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

internal fun obj(vararg values: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*values))
internal fun text(value: String) = JsonPrimitive(value)
internal fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.objects(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun JsonObject.field(key: String) = this[key] as? JsonObject
internal fun Throwable.hasError(vararg names: String) = this is XrpcError && errorName in names

internal suspend fun XrpcClient.queryJson(method: String, parameters: JsonObject): JsonObject =
    query(method, parameters, JsonObject.serializer(), JsonObject.serializer())

internal suspend fun XrpcClient.postJson(method: String, input: JsonObject): JsonObject =
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), JsonObject.serializer())

internal suspend fun XrpcClient.sendJson(method: String, input: JsonObject) {
    procedure(method, NoXrpcParams, NoXrpcParams.serializer(), input, JsonObject.serializer(), UnitResponseSerializer)
}

internal class SpaceTransport(private val http: HttpClient) {
    suspend fun verify(account: Account) {
        require(account.handle in handles(account.did))
    }

    suspend fun account(did: String) = Account(did, handles(did).firstOrNull() ?: did)

    private suspend fun handles(did: String) = (document(did)["alsoKnownAs"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.contentOrNull?.takeIf { uri -> uri.startsWith("at://") }
            ?.removePrefix("at://")?.takeIf(handlePattern::matches)
    }

    suspend fun groupHost(did: String): String {
        val service = document(did).objects("service").single {
            it.string("id") in setOf("#atproto_pds", "$did#atproto_pds") && it.string("type") == "AtprotoPersonalDataServer"
        }
        require(service.string("serviceEndpoint")?.removeSuffix("/") == SocialSchema.groupHost)
        return SocialSchema.groupHost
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

    // Anonymous public metadata only. All signed-in Space reads use the SDK.
    suspend fun clubProfile(club: CommunityClub): ClubView {
        val host = groupHost(club.did)
        val space = SpaceAddress(club.did, "org.atgrp.meta").toString()
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val data = XrpcClient(host, http).postJson("com.atproto.space.authorizeSpaceSync", obj(
            "space" to text(space), "credentialKey" to text(compressedDidKey(pair.public as ECPublicKey)),
        ))
        val credential = GuestCredential(checkNotNull(data.string("credential")), pair)
        suspend fun profile(collection: String): JsonObject? {
            val response = http.get("$host/xrpc/com.atproto.space.listRecords") {
                parameter("space", space)
                parameter("repo", club.did)
                parameter("collection", collection)
                headers { credential.headers(club.did).forEach { (name, value) -> append(name, value) } }
            }
            check(response.status.value in 200..299)
            val page = Json.parseToJsonElement(response.bodyAsText()) as JsonObject
            return page.objects("records").singleOrNull { it.string("rkey") == "self" }?.field("value")
        }
        val about = profile("org.atgrp.about")
        val config = profile("org.atgrp.config")
        return ClubView(club, about?.string("displayName") ?: club.name,
            about?.string("description") ?: "Laufcommunity in ${club.city}", inviteOnly = config?.string("joinPolicy") == "invite")
    }

    private companion object {
        val handlePattern = Regex("(?=.{3,253}$)([a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z][a-zA-Z0-9-]{0,62}")
        val plcPattern = Regex("did:plc:[a-z2-7]{24}")
    }
}

internal class GuestCredential(private val token: String, private val key: KeyPair) {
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
