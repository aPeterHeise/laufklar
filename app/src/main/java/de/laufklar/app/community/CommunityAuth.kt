package de.laufklar.app.community

import de.laufklar.app.BuildConfig
import de.laufklar.app.Vault
import io.github.kikin81.atproto.oauth.AtOAuth
import io.github.kikin81.atproto.oauth.OAuthSession
import io.github.kikin81.atproto.oauth.OAuthSessionStore
import io.github.kikin81.atproto.oauth.PendingAuth
import io.github.kikin81.atproto.oauth.PendingAuthStore
import io.github.kikin81.atproto.runtime.XrpcClient
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.json.JSONObject

internal class CommunityAuth(vault: Vault, http: HttpClient) {
    private val sessions = object : OAuthSessionStore {
        override suspend fun load(): OAuthSession? = withContext(Dispatchers.IO) {
            vault.read("community-oauth")?.let { Json.decodeFromString<OAuthSession>(it.toString()) }
        }
        override suspend fun save(session: OAuthSession) = withContext(Dispatchers.IO) {
            vault.write("community-oauth", JSONObject(Json.encodeToString(OAuthSession.serializer(), session)))
        }
        override suspend fun clear() = withContext(Dispatchers.IO) { vault.delete("community-oauth") }
    }

    private val pending = object : PendingAuthStore {
        override suspend fun load(): PendingAuth? = withContext(Dispatchers.IO) {
            vault.read("community-pending")?.let { Json.decodeFromString<PendingAuth>(it.toString()) }
        }
        override suspend fun save(pending: PendingAuth) = withContext(Dispatchers.IO) {
            vault.write("community-pending", JSONObject(Json.encodeToString(PendingAuth.serializer(), pending)))
        }
        override suspend fun clear() = withContext(Dispatchers.IO) { vault.delete("community-pending") }
    }

    private val oauth = AtOAuth(
        clientMetadataUrl = SocialSchema.clientId,
        redirectUri = SocialSchema.redirect,
        sessionStore = sessions,
        pendingStore = pending,
        httpClient = http,
        scope = BuildConfig.OAUTH_SCOPE,
    )

    suspend fun begin(handle: String): String = oauth.beginLogin(handle)

    suspend fun complete(url: String): Account {
        require(url.substringBefore('?') == SocialSchema.redirect)
        oauth.completeLogin(url)
        return checkNotNull(account())
    }

    suspend fun account(): Account? = sessions.load()?.let {
        val did = it.did ?: return@let null
        Account(did, it.handle ?: did)
    }

    suspend fun client(): XrpcClient = oauth.createClient()

    suspend fun runningLibrary(owner: Account): de.pheise.vibemarket.VibeMarket {
        check(account()?.did == owner.did)
        return client().runningLibrary(owner)
    }

    suspend fun logout() {
        try {
            oauth.logout()
        } finally {
            pending.clear()
            sessions.clear()
        }
    }
}
