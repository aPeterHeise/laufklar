package de.laufklar.app.community

import com.sun.net.httpserver.HttpServer
import io.github.kikin81.atproto.runtime.XrpcClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

class ClubConfirmationTest {
    @Test
    fun confirmationWorksWhenTheAccountServerDoesNotHaveTheSchemaInstalled() {
        val owner = Account("did:plc:aaaaaaaaaaaaaaaaaaaaaaaa", "runner.example")
        val request = AtomicReference<JsonObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/xrpc/com.atproto.space.putRecord") { exchange ->
            val input = exchange.requestBody.bufferedReader().use { Json.decodeFromString<JsonObject>(it.readText()) }
            request.set(input)
            val requiresSchema = input["validate"] == kotlinx.serialization.json.JsonPrimitive(true)
            val reply = if (requiresSchema) {
                obj("error" to text("InvalidRequest"), "message" to text("Unknown lexicon type: org.atgrp.confirmation"))
            } else {
                obj("uri" to text("at://${owner.did}/org.atgrp.confirmation/self"), "cid" to text("bafy"), "validationStatus" to text("unknown"))
            }
            val body = reply.toString().encodeToByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (requiresSchema) 400 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            HttpClient(CIO).use { http ->
                val client = XrpcClient("http://127.0.0.1:${server.address.port}", http)
                runBlocking { CommunityProtocol(http).confirmClub(client, owner, munich) }
            }
        } finally {
            server.stop(0)
        }

        val input = request.get()
        assertFalse("Keep default validation for servers that know the schema", "validate" in input)
        assertEquals(owner.did, input.string("repo"))
        assertEquals(SpaceAddress(munich.did, "org.atgrp.members").toString(), input.string("space"))
        assertEquals("org.atgrp.confirmation", input.string("collection"))
        assertEquals("self", input.string("rkey"))
        val record = requireNotNull(input.field("record"))
        assertEquals("org.atgrp.confirmation", record.string("\$type"))
        Instant.parse(record.string("createdAt"))
    }
}
