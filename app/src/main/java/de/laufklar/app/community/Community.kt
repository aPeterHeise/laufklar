package de.laufklar.app.community

import android.content.Context
import de.laufklar.app.Vault
import de.pheise.vibemarket.LibraryStatus
import de.pheise.vibemarket.MembershipResult
import de.pheise.vibemarket.MembershipState
import de.pheise.vibemarket.SharedSpaceSession
import de.pheise.vibemarket.VibeError
import de.pheise.vibemarket.group
import io.github.kikin81.atproto.runtime.XrpcClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal data class CommunityState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val account: Account? = null,
    val friends: List<Friend> = emptyList(),
    val runs: List<SharedRun> = emptyList(),
    val feedStatus: LibraryStatus = LibraryStatus.OK,
    val club: ClubView = ClubView(munich),
    val shares: List<Publication> = emptyList(),
    val message: String? = null,
    val library: List<LibraryList> = emptyList(),
    val people: People? = null,
    val feedEnabled: Boolean = false,
    val inviteHandle: String? = null,
)

internal enum class ShareTarget(val label: String) { FRIENDS("Freunde"), MUNICH("Läufer München") }
internal enum class Delivery { SHARING, SHARED, WITHDRAWING }

internal data class Publication(
    val runId: String,
    val target: ShareTarget,
    val state: Delivery,
    val summary: SharedSummary,
    val record: ActivityRecord,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("runId", runId).put("target", target.name).put("state", state.name)
        .put("day", summary.day.toString()).put("meters", summary.meters)
        .put("seconds", summary.activeSeconds).put("mode", summary.mode.name)
        .apply {
            if (record.createdAt != null) put("rkey", record.key).put("createdAt", record.createdAt.toString())
        }

    companion object {
        fun restore(owner: Account, json: JSONObject): Publication {
            val runId = json.getString("runId")
            // Pre-for-my versions computed this key on demand, even for pending operations.
            val record = if (json.has("createdAt")) {
                ActivityRecord(json.getString("rkey"), Instant.parse(json.getString("createdAt")))
            } else {
                ActivityRecord(stableKey("${owner.did}/$runId"), null)
            }
            return Publication(runId, ShareTarget.valueOf(json.getString("target")), Delivery.valueOf(json.getString("state")),
                SharedSummary(LocalDate.parse(json.getString("day")), json.getInt("meters"), json.getLong("seconds"),
                    de.laufklar.app.RunMode.valueOf(json.getString("mode"))), record)
        }
    }
}

internal class Community(context: Context) {
    private val vault = Vault(context)
    private val http = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 12_000 }
    }
    private val auth = CommunityAuth(vault, http)
    private val protocol = CommunityProtocol(http)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val operations = Mutex()
    private val mutable = MutableStateFlow(CommunityState())
    val state = mutable.asStateFlow()
    private var requestedClub = false
    private var clubCleanup = false

    init {
        perform { auth.account()?.let { restore(it) } }
    }

    fun beginLogin(handle: String, openBrowser: (String) -> Unit) = perform {
        val normalized = handle.trim().removePrefix("@")
        require(normalized.isNotBlank())
        openBrowser(auth.begin(normalized))
    }

    private var reader: SharedSpaceSession? = null
    private suspend fun shared() = reader ?: sdk().sharedSpaces(SocialSchema.trustedOrigins).also { reader = it }

    private fun clearSession() {
        reader?.close()
        reader = null
        requestedClub = false
        clubCleanup = false
        mutable.value = CommunityState(busy = true, inviteHandle = mutable.value.inviteHandle)
    }

    fun completeLogin(url: String) = perform(accountBound = false) {
        clearSession()
        restore(auth.complete(url))
        refreshAccount()
    }

    fun logout() = perform {
        clearSession()
        auth.logout()
    }

    fun openInvite(handle: String?) {
        if (!handle.isNullOrBlank() && handle.length <= 253) mutable.update { it.copy(inviteHandle = handle) }
    }

    fun dismissMessage() = mutable.update { it.copy(message = null) }

    fun refresh() = perform { refreshAccount() }

    fun loadClub() = perform {
        mutable.update { it.copy(club = guestClub()) }
        val profile = protocol.clubProfile(munich)
        mutable.update { it.copy(club = profile) }
        if (mutable.value.account != null) refreshClub()
    }

    private suspend fun club() = shared().group(munich.did, SocialSchema.groupHost)

    fun requestClub() = perform {
        val result = club().requestJoin()
        result.checkSuccess()
        requestedClub = true
        save(account())
        mutable.update { it.copy(club = it.club.copy(access = result.access(requestedClub), status = result.status)) }
    }

    fun confirmClub() = perform {
        club().confirm().checkSuccess()
        requestedClub = false
        save(account())
        refreshClub()
    }

    fun cancelClub() = perform {
        club().cancelJoinRequest().checkSuccess("JoinRequestNotFound")
        requestedClub = false
        save(account())
        refreshClub()
    }

    fun leaveClub() = perform {
        val group = club()
        val result = if (clubCleanup) group.removeConfirmation() else group.leave()
        if (result.state != MembershipState.CLEANUP_REQUIRED) result.checkSuccess()
        clubCleanup = result.state == MembershipState.CLEANUP_REQUIRED && result.errorCode != "RecordNotFound"
        requestedClub = false
        save(account())
        val access = if (clubCleanup) ClubAccess.CLEANUP else ClubAccess.VISITOR
        mutable.update { it.copy(club = guestClub().copy(access = access,
            status = if (clubCleanup) result.status else LibraryStatus.OK)) }
    }

    private suspend fun sdk() = auth.runningLibrary(account())

    private suspend fun loadLibrary() {
        mutable.update { it.copy(library = emptyList()) }
        val library = sdk().readLibrary()
        mutable.update { it.copy(library = library) }
    }

    fun more(list: LibraryList) = perform {
        if (list !in mutable.value.library) return@perform
        val next = list.more() ?: return@perform
        mutable.update { state -> state.copy(library = state.library.map { if (it === list) next else it }) }
    }

    fun createSpace() = perform {
        val message = try {
            sdk().createPrivateSpace()
            "Persönlicher Space angelegt."
        } catch (e: VibeError) {
            if (e.code != "SpaceAlreadyExists") throw e
            "Persönlicher Space besteht bereits."
        }
        mutable.update { it.copy(message = message) }
        loadLibrary()
    }

    fun search(query: String, exact: Boolean, more: Boolean = false) = perform {
        val previous = if (more) mutable.value.people else null
        mutable.update { it.copy(people = previous) }
        val results = sdk().people(query, exact, previous)
        mutable.update { it.copy(people = results) }
    }

    fun addContact(friend: Account) = perform {
        check(friend in checkNotNull(mutable.value.people).matches)
        val added = sdk().addFriendOnce(friend.did) != null
        mutable.update { it.copy(message = if (added) "Privat gespeichert." else "Bereits privat gespeichert.") }
        loadLibrary()
    }

    fun saveRun(runId: String, summary: SharedSummary) = perform {
        val owner = account()
        val key = "private-run-${stableKey("${owner.did}/$runId")}"
        if (withContext(Dispatchers.IO) { vault.read(key) } != null) {
            mutable.update { it.copy(message = "Dieser Lauf ist bereits privat gespeichert.") }
            return@perform
        }
        sdk().save(summary.privateRun())
        withContext(Dispatchers.IO) { vault.write(key, JSONObject().put("saved", true)) }
        mutable.update { it.copy(message = "Lauf privat gespeichert.") }
    }

    private suspend fun ensureFeed(client: XrpcClient, owner: Account) {
        protocol.ensureOwnSpaces(client, owner)
        mutable.update { it.copy(feedEnabled = true) }
    }

    fun enableFeed() = perform {
        val owner = account()
        ensureFeed(auth.client(), owner)
        save(owner)
        refreshFeed(owner)
    }

    fun requestFriend(friend: Account) = perform {
        val owner = account()
        check(friend in checkNotNull(mutable.value.people).matches)
        protocol.verify(friend)
        require(friend.did != owner.did) { "Das ist dein eigenes Konto." }
        val old = mutable.value.friends.find { it.account.did == friend.did }
        if (old?.status == Friendship.OUTGOING || old == null || old.status == Friendship.REMOVED) {
            val request = old?.takeIf { it.status == Friendship.OUTGOING }
                ?: Friend(friend, UUID.randomUUID().toString(), Friendship.OUTGOING)
            val client = auth.client()
            ensureFeed(client, owner)
            updateFriend(owner, request)
            protocol.sendFriendEvent(client, owner, request, "request")
            mutable.update { it.copy(inviteHandle = null, message = "Freundschaftsanfrage gesendet.") }
        } else {
            mutable.update { it.copy(message = "Für dieses Konto gibt es bereits eine Anfrage oder Freundschaft.") }
        }
    }

    fun acceptFriend(friend: Account) = perform {
        val owner = account()
        val request = checkNotNull(mutable.value.friends.find { it.account.did == friend.did && it.status == Friendship.INCOMING })
        updateFriend(owner, request.copy(status = Friendship.ACCEPTING))
        completeAcceptance(owner, request)
    }

    fun removeFriend(friend: Account) = perform {
        val owner = account()
        val entry = checkNotNull(mutable.value.friends.find { it.account.did == friend.did })
        updateFriend(owner, entry.copy(status = Friendship.REMOVING))
        mutable.update { it.copy(runs = it.runs.filterNot { run -> run.author.did == friend.did }) }
        completeRemoval(owner, entry)
    }

    fun share(runId: String, summary: SharedSummary, targets: Set<ShareTarget>) = perform {
        shareTo(account(), runId, summary, targets)
    }

    private suspend fun shareTo(owner: Account, runId: String, summary: SharedSummary, targets: Set<ShareTarget>) {
        require(ShareTarget.MUNICH !in targets || (!clubCleanup && club().status().access(requestedClub) == ClubAccess.MEMBER)) {
            "Bestätige erst deine Mitgliedschaft in Läufer München."
        }
        if (ShareTarget.FRIENDS in targets) ensureFeed(auth.client(), owner)
        for (target in targets) {
            val existing = mutable.value.shares.find { it.runId == runId && it.target == target }
            val publication = existing?.copy(state = Delivery.SHARING, summary = summary)
                ?: Publication(runId, target, Delivery.SHARING, summary, ActivityRecord.create())
            updatePublication(owner, publication)
            sendPublication(owner, publication)
        }
        mutable.update { it.copy(message = "Laufzusammenfassung geteilt.") }
    }

    fun withdraw(runId: String, target: ShareTarget) = perform {
        val owner = account()
        val existing = checkNotNull(mutable.value.shares.find { it.runId == runId && it.target == target })
        val publication = existing.copy(state = Delivery.WITHDRAWING)
        updatePublication(owner, publication)
        sendPublication(owner, publication)
        mutable.update { it.copy(message = "Freigabe zurückgezogen.") }
    }

    fun retry(publication: Publication) = perform {
        if (publication !in mutable.value.shares) return@perform
        if (publication.state == Delivery.SHARING) shareTo(account(), publication.runId, publication.summary, setOf(publication.target))
        else if (publication.state == Delivery.WITHDRAWING) sendPublication(account(), publication)
    }

    private fun perform(accountBound: Boolean = true, action: suspend () -> Unit) {
        val expectedAccount = mutable.value.account
        scope.launch {
            operations.withLock {
                if (accountBound && expectedAccount !== mutable.value.account) return@withLock
                mutable.update { it.copy(busy = true, message = null) }
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mutable.update { it.copy(message = communityError(e)) }
                } finally {
                    mutable.update { it.copy(loading = false, busy = false) }
                }
            }
        }
    }

    private suspend fun refreshAccount() {
        val owner = mutable.value.account ?: return
        mutable.update { it.copy(runs = emptyList(), feedStatus = LibraryStatus.UNAVAILABLE) }
        loadLibrary()
        if (mutable.value.feedEnabled) refreshFeed(owner)
    }

    private suspend fun refreshFeed(owner: Account) {
        mutable.update { it.copy(runs = emptyList(), feedStatus = LibraryStatus.UNAVAILABLE) }
        val session = shared()
        val inbox = protocol.friendEvents(session, owner)
        for (event in inbox.entries.sortedBy { it.createdAt }) reconcile(owner, event)
        val runs = protocol.friendRuns(session, owner, mutable.value.friends)
        mutable.update { it.copy(runs = runs.entries.sortedByDescending(SharedRun::day),
            feedStatus = if (inbox.status == LibraryStatus.OK) runs.status else inbox.status) }
    }

    private suspend fun refreshClub() {
        mutable.update { it.copy(club = it.club.copy(runs = emptyList(), access = ClubAccess.UNKNOWN, status = LibraryStatus.UNAVAILABLE)) }
        val membership = club().status()
        val access = if (clubCleanup) ClubAccess.CLEANUP else membership.access(requestedClub)
        val runs = if (access == ClubAccess.MEMBER) protocol.clubRuns(shared(), munich) else Snapshot(emptyList(), membership.status)
        mutable.update { it.copy(club = it.club.copy(access = access, status = runs.status,
            runs = runs.entries.sortedByDescending(SharedRun::day))) }
    }

    private suspend fun reconcile(owner: Account, event: FriendEvent) {
        val entry = mutable.value.friends.find { it.account.did == event.account.did }
        if (event.event == "request") {
            val isNew = entry == null || (entry.status == Friendship.REMOVED && entry.requestId != event.id)
            val crossed = entry?.status == Friendship.OUTGOING && event.id < entry.requestId
            if (isNew || crossed) updateFriend(owner, Friend(event.account, event.id, Friendship.INCOMING))
            return
        }
        if (entry == null || entry.requestId != event.id) return
        val client = auth.client()
        when {
            event.event == "accept" && entry.status == Friendship.OUTGOING -> {
                protocol.grant(client, owner, entry.account)
                protocol.sendFriendEvent(client, owner, entry, "confirm")
                updateFriend(owner, entry.copy(status = Friendship.FRIEND))
            }
            event.event == "confirm" && entry.status == Friendship.ACCEPTING -> updateFriend(owner, entry.copy(status = Friendship.FRIEND))
            event.event == "remove" && entry.status != Friendship.REMOVED -> {
                protocol.revoke(client, owner, entry.account)
                updateFriend(owner, entry.copy(status = Friendship.REMOVED))
            }
        }
    }

    fun retryFriend(account: Account) = perform {
        val owner = account()
        val friend = checkNotNull(mutable.value.friends.find { it.account.did == account.did })
        when (friend.status) {
            Friendship.ACCEPTING -> completeAcceptance(owner, friend)
            Friendship.REMOVING -> completeRemoval(owner, friend)
            Friendship.OUTGOING -> protocol.sendFriendEvent(auth.client(), owner, friend, "request")
            else -> Unit
        }
    }

    private suspend fun completeAcceptance(owner: Account, request: Friend) {
        val client = auth.client()
        protocol.grant(client, owner, request.account)
        protocol.sendFriendEvent(client, owner, request, "accept")
        mutable.update { it.copy(message = "Angenommen. Die Gegenfreigabe erscheint beim nächsten Abruf.") }
    }

    private suspend fun completeRemoval(owner: Account, entry: Friend) {
        val client = auth.client()
        protocol.revoke(client, owner, entry.account)
        protocol.sendFriendEvent(client, owner, entry, "remove")
        updateFriend(owner, entry.copy(status = Friendship.REMOVED))
    }

    private suspend fun updateFriend(owner: Account, friend: Friend) {
        mutable.update { it.copy(friends = it.friends.filterNot { existing -> existing.account.did == friend.account.did } + friend) }
        save(owner)
    }

    private suspend fun sendPublication(owner: Account, publication: Publication) {
        val client = auth.client()
        val address = when (publication.target) {
            ShareTarget.FRIENDS -> SpaceAddress(owner.did, SocialSchema.friendRuns)
            ShareTarget.MUNICH -> SpaceAddress(munich.did, SocialSchema.clubRuns)
        }
        if (publication.state == Delivery.WITHDRAWING) {
            protocol.withdraw(client, owner, address, publication.record)
            mutable.update { it.copy(shares = it.shares.filterNot { stored -> stored.runId == publication.runId && stored.target == publication.target }) }
            save(owner)
        } else {
            protocol.share(client, owner, address, publication.record, publication.summary)
            updatePublication(owner, publication.copy(state = Delivery.SHARED))
        }
    }

    private suspend fun updatePublication(owner: Account, publication: Publication) {
        mutable.update {
            it.copy(shares = it.shares.filterNot { p -> p.runId == publication.runId && p.target == publication.target } + publication)
        }
        save(owner)
    }

    private fun account() = checkNotNull(mutable.value.account) { "Bitte zuerst anmelden." }
    private fun guestClub() = mutable.value.club.copy(access = ClubAccess.SIGN_IN, runs = emptyList(), status = LibraryStatus.OK)
    private fun stateKey(account: Account) = "community-${stableKey(account.did)}"

    private suspend fun restore(account: Account) {
        val saved = withContext(Dispatchers.IO) { vault.read(stateKey(account)) } ?: JSONObject()
        requestedClub = saved.optBoolean("requestedClub")
        clubCleanup = saved.optBoolean("clubCleanup")
        val friends = saved.optJSONArray("friends").objects().map {
            Friend(Account(it.getString("did"), it.getString("handle")), it.getString("requestId"), Friendship.valueOf(it.getString("status")))
        }
        val publications = saved.optJSONArray("shares").objects().map { Publication.restore(account, it) }
        val feedEnabled = saved.optBoolean("feedEnabled", friends.isNotEmpty() || publications.isNotEmpty())
        mutable.update { it.copy(account = account, friends = friends, runs = emptyList(), club = guestClub(),
            shares = publications, feedEnabled = feedEnabled, people = null, library = emptyList()) }
    }

    private suspend fun save(account: Account) {
        val current = mutable.value
        val friends = current.friends.map {
            JSONObject().put("did", it.account.did).put("handle", it.account.handle).put("requestId", it.requestId).put("status", it.status.name)
        }
        val shares = current.shares.map(Publication::toJson)
        val json = JSONObject().put("feedEnabled", current.feedEnabled).put("friends", JSONArray(friends)).put("shares", JSONArray(shares)).put("requestedClub", requestedClub).put("clubCleanup", clubCleanup)
        withContext(Dispatchers.IO) { vault.write(stateKey(account), json) }
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { getJSONObject(it) }

internal fun MembershipResult.access(requested: Boolean): ClubAccess = when (status) {
    LibraryStatus.PARTIAL, LibraryStatus.UNAVAILABLE -> ClubAccess.UNKNOWN
    LibraryStatus.DENIED, LibraryStatus.MISSING_SPACE -> if (requested) ClubAccess.PENDING else ClubAccess.VISITOR
    LibraryStatus.OK -> when (state) {
        MembershipState.CONFIRMED -> ClubAccess.MEMBER
        MembershipState.NEEDS_CONFIRMATION -> ClubAccess.CONFIRM
        MembershipState.REQUEST_PENDING -> ClubAccess.PENDING
        MembershipState.NOT_MEMBER -> if (requested) ClubAccess.PENDING else ClubAccess.VISITOR
        else -> ClubAccess.UNKNOWN
    }
}

private fun MembershipResult.checkSuccess(ignoredCode: String? = null) {
    if (status != LibraryStatus.OK && (ignoredCode == null || errorCode != ignoredCode)) {
        throw VibeError(when (status) {
            LibraryStatus.DENIED -> 403
            LibraryStatus.MISSING_SPACE -> 404
            else -> 503
        }, errorCode ?: status.name)
    }
}

private fun communityError(error: Exception): String = when {
    (error is VibeError && error.code == "JoinClosed") || error.hasError("JoinClosed") -> "Für diesen Club brauchst du eine Einladung."
    error is VibeError && error.status in setOf(401, 403) ->
        "Zugriff verweigert. Bitte neu anmelden und Berechtigungen prüfen."
    error is VibeError -> "Dienst nicht verfügbar. Bitte Space und Anbieter prüfen."
    error.hasError("SpaceNotFound") -> "Der Space ist noch nicht verfügbar oder du hast keinen Zugriff. Bitte aktualisieren."
    error.hasError("InvalidToken", "ExpiredToken", "AuthRequired") -> "Die Anmeldung ist abgelaufen. Bitte erneut anmelden."
    error.hasError("InvalidRequest", "LexiconNotFound", "InvalidScope") -> "Der Kontoserver unterstützt diese Community-Aktion noch nicht. Bitte später erneut versuchen."
    error is IllegalArgumentException -> error.message?.takeIf { it in setOf(
        "Gib einen vollständigen AT-Protocol-Handle ein.", "Das ist dein eigenes Konto.", "Bestätige erst deine Mitgliedschaft in Läufer München.",
    ) } ?: "Überprüfe deine Eingabe und versuche es erneut."
    else -> "Die Community-Anfrage konnte nicht abgeschlossen werden. Bitte erneut versuchen."
}
