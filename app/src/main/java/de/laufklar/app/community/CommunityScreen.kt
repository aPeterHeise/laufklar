package de.laufklar.app.community

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.laufklar.app.CardBlock
import de.laufklar.app.Heading
import de.laufklar.app.Lime
import de.laufklar.app.Metrics
import de.laufklar.app.Muted
import de.laufklar.app.Page
import de.laufklar.app.Peach
import de.laufklar.app.Run
import de.pheise.vibemarket.LibraryStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun CommunityScreen(community: Community) {
    val state by community.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var discover by rememberSaveable { mutableStateOf(false) }
    var handle by remember(state.account?.did) { mutableStateOf("") }
    var newFriend by remember(state.account?.did) { mutableStateOf("") }

    LaunchedEffect(discover, state.account?.did) {
        if (discover) community.loadClub() else if (state.account != null && !state.busy) community.refresh()
    }
    LaunchedEffect(state.inviteHandle, state.account?.did) {
        state.inviteHandle?.let { newFriend = it; discover = false }
    }

    Page {
        Heading("Community")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !discover, onClick = { discover = false }, label = { Text("Freunde") })
            FilterChip(selected = discover, onClick = { discover = true }, label = { Text("Entdecken") })
        }

        if (discover) {
            ClubCard(state.club, state.busy, community)
        }
        if (state.loading) {
            CircularProgressIndicator()
        } else if (state.account == null) {
            CardBlock {
                Text("Mit deinem AT-Protocol-Konto anmelden", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { context.openCommunityUrl(SocialSchema.signup) }) { Text("Vibe ID erstellen") }
                Text("E-Mail mit Google bestätigen, Vibe ID bei ${de.pheise.vibemarket.Providers.VIBE} einrichten und hier mit dem vollständigen Handle anmelden.", color = Muted)
                OutlinedTextField(
                    value = handle, onValueChange = { handle = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text("Handle") },
                    placeholder = { Text("name.example") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Text("Du kannst auch einen Bluesky-Handle oder ein anderes kompatibles Konto verwenden.", color = Muted)
                Text("Leserechte gelten jeweils für den ganzen Space, auch wenn Laufklar nur einzelne Beiträge abruft.", color = Muted)
                Button(enabled = handle.isNotBlank() && !state.busy, onClick = {
                    community.beginLogin(handle) { context.openCommunityUrl(it) }
                }) { Text("Anmelden") }
            }
        } else if (!discover) {
            val owner = checkNotNull(state.account)
            LibraryCard(state, community)
            CardBlock {
                Text("Person finden", style = MaterialTheme.typography.titleMedium)
                Text("Das öffentliche Verzeichnis ${SocialSchema.directory} erhält deine Suche oder den exakten Handle. Es kennt nicht alle Profile.", color = Muted)
                OutlinedTextField(newFriend, { newFriend = it }, label = { Text("Name oder Handle") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = newFriend.isNotBlank() && !state.busy, onClick = {
                        community.search(newFriend, false)
                    }) { Text("Suchen") }
                    OutlinedButton(enabled = newFriend.isNotBlank() && !state.busy, onClick = {
                        community.search(newFriend, true)
                    }) { Text("Exakter Handle") }
                }
                state.people?.takeIf { it.query == newFriend }?.let { people ->
                    PeopleResults(people, owner, state.busy, community)
                }
                TextButton(onClick = { context.shareInvite(owner.handle) }) { Text("Einladungslink") }
                if (!state.feedEnabled) {
                    Text("Für gegenseitige Freigaben braucht Laufklar einen privaten Feed und einen Posteingang für Anfragen.", color = Muted)
                    OutlinedButton(enabled = !state.busy, onClick = community::enableFeed) { Text("Feed und Posteingang anlegen") }
                }
            }
            FriendsList(state, community)
            if (state.feedEnabled) RankedRuns(state.runs, state.feedStatus)
            if (state.shares.isNotEmpty()) {
                CardBlock {
                    Text("Meine Freigaben", style = MaterialTheme.typography.titleMedium)
                    state.shares.sortedByDescending { it.summary.day }.forEach { publication ->
                        PublicationRow(publication, state.busy, community)
                    }
                }
            }
        }
        if (state.account != null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(state.account!!.handle, color = Muted, modifier = Modifier.weight(1f))
                TextButton(enabled = !state.busy, onClick = community::logout) { Text("Abmelden") }
            }
        }
        if (state.busy) Text("Wird geladen …", color = Muted)
        state.message?.let { Text(it, color = Peach) }
    }
}

@Composable
private fun LibraryCard(state: CommunityState, community: Community) {
    var create by remember(state.account?.did) { mutableStateOf(false) }
    CardBlock {
        Text("Meine Daten", style = MaterialTheme.typography.titleMedium)
        Text(checkNotNull(state.account).did, color = Muted)
        for (list in state.library) {
            Text(list.kind.label, style = MaterialTheme.typography.titleSmall)
            ReadStatus(list.page.status)
            if (list.page.status == LibraryStatus.OK && list.entries.isEmpty() && !list.page.hasMore) Text("Keine Einträge", color = Muted)
            list.entries.forEach { Text(it, color = Muted) }
            if (list.page.hasMore) TextButton(enabled = !state.busy, onClick = { community.more(list) }) { Text("Weitere laden") }
        }
        if (state.library.any { it.page.status == LibraryStatus.MISSING_SPACE }) {
            OutlinedButton(enabled = !state.busy, onClick = { create = true }) { Text("Persönlichen Space einrichten") }
        }
        OutlinedButton(enabled = !state.busy, onClick = community::refresh) { Text("Aktualisieren") }
    }
    if (create) AlertDialog(
        onDismissRequest = { create = false }, title = { Text("Privaten Space anlegen?") },
        text = { Text("Nur wenn noch keiner besteht. Kontakte und Läufe speicherst du danach einzeln bei deinem Kontoanbieter.") },
        confirmButton = { Button(onClick = { create = false; community.createSpace() }) { Text("Anlegen") } },
        dismissButton = { TextButton(onClick = { create = false }) { Text("Abbrechen") } },
    )
}

@Composable
private fun PeopleResults(people: People, owner: Account, busy: Boolean, community: Community) {
    var selected by remember(owner.did, people) { mutableStateOf<Account?>(null) }
    if (people.matches.isEmpty()) Text("Keine Treffer")
    for (person in people.matches) {
        TextButton(enabled = !busy && person.did != owner.did, onClick = { selected = person }) {
            Text(listOfNotNull(people.names[person.did], "@${person.handle}", person.did).joinToString("\n"))
        }
    }
    if (people.cursor != null) TextButton(enabled = !busy, onClick = {
        community.search(people.query, false, more = true)
    }) { Text("Weitere Treffer") }
    selected?.let { person ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("DID bestätigen") },
            text = { Column {
                Text("@${person.handle}\n${person.did}")
                Text("Privates Speichern sendet keine Anfrage. Eine separate Laufklar-Anfrage richtet den Feed und Posteingang ein. Bestätigte Freunde sehen deine für Freunde freigegebenen Läufe.")
                TextButton(enabled = !busy, onClick = { selected = null; community.requestFriend(person) }) {
                    Text("Stattdessen Freundschaft anfragen")
                }
            } },
            confirmButton = { Button(enabled = !busy, onClick = { selected = null; community.addContact(person) }) { Text("Privat speichern") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Abbrechen") } })
    }
}

@Composable
private fun FriendsList(state: CommunityState, community: Community) {
    val active = state.friends.filter { it.status != Friendship.REMOVED }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    if (active.isEmpty()) return
    CardBlock {
        Text("Deine Freunde", style = MaterialTheme.typography.titleMedium)
        active.forEach { friend ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(friend.account.handle)
                Text(friend.account.did, color = Muted)
                Text(
                    when (friend.status) {
                        Friendship.INCOMING -> "Möchte sich mit dir verbinden"
                        Friendship.OUTGOING -> "Anfrage ausstehend"
                        Friendship.FRIEND -> "Befreundet"
                        Friendship.ACCEPTING -> "Wartet auf Gegenfreigabe"
                        Friendship.REMOVING -> "Freigabe wird entzogen"
                        Friendship.REMOVED -> ""
                    }, color = Muted
                )
                Row {
                    if (friend.status == Friendship.INCOMING) {
                        TextButton(enabled = !state.busy, onClick = { community.acceptFriend(friend.account) }) { Text("Annehmen") }
                    }
                    if (friend.status in setOf(Friendship.ACCEPTING, Friendship.OUTGOING, Friendship.REMOVING)) {
                        TextButton(enabled = !state.busy, onClick = { community.retryFriend(friend.account) }) { Text("Erneut senden") }
                    }
                    if (friend.status != Friendship.REMOVING) {
                        TextButton(enabled = !state.busy, onClick = { remove = friend.account.did }) {
                            Text(if (friend.status == Friendship.FRIEND) "Entfernen" else "Abbrechen")
                        }
                    }
                }
            }
            HorizontalDivider()
        }
    }
    active.find { it.account.did == remove }?.let { friend ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Verbindung beenden?") },
            text = { Text("Laufklar zieht deine Lesefreigabe für ${friend.account.handle} zurück.") },
            confirmButton = { TextButton(onClick = { remove = null; community.removeFriend(friend.account) }) { Text("Bestätigen") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Zurück") } })
    }
}

@Composable
private fun ClubCard(club: ClubView, busy: Boolean, community: Community) {
    var leave by rememberSaveable { mutableStateOf(false) }
    CardBlock {
        Text(club.name, style = MaterialTheme.typography.headlineSmall)
        Text(club.description, color = Muted)
        if (club.access != ClubAccess.MEMBER) ReadStatus(club.status)
        when (club.access) {
            ClubAccess.UNKNOWN -> Unit
            ClubAccess.SIGN_IN -> Text("Melde dich an, um den Beitritt anzufragen.", color = Muted)
            ClubAccess.VISITOR -> when (club.joinPolicy) {
                "open", "approval" -> Button(enabled = !busy, onClick = community::requestClub) { Text("Beitritt anfragen") }
                "invite" -> Text("Dieser Club nimmt Mitglieder per Einladung auf.", color = Muted)
                else -> Text("Die Beitrittsregeln sind derzeit nicht verfügbar.", color = Muted)
            }
            ClubAccess.CLEANUP -> {
                Text("Du bist ausgetreten. Die Bestätigung in deinem Konto muss noch entfernt werden.", color = Muted)
                TextButton(enabled = !busy, onClick = community::leaveClub) { Text("Bestätigung entfernen") }
            }
            ClubAccess.PENDING -> {
                Text("Deine Beitrittsanfrage wartet auf Freigabe.", color = Muted)
                TextButton(enabled = !busy, onClick = community::cancelClub) { Text("Anfrage zurückziehen") }
            }
            ClubAccess.CONFIRM -> Button(enabled = !busy, onClick = community::confirmClub) { Text("Mitgliedschaft bestätigen") }
            ClubAccess.MEMBER -> {
                Text("Mitglied", color = Lime)
                TextButton(enabled = !busy, onClick = { leave = true }) { Text("Club verlassen") }
            }
        }
        if (club.access != ClubAccess.SIGN_IN) {
            OutlinedButton(enabled = !busy, onClick = community::loadClub) { Text("Aktualisieren") }
        }
    }
    if (club.access == ClubAccess.MEMBER) RankedRuns(club.runs, club.status)
    if (leave) AlertDialog(
        onDismissRequest = { leave = false }, title = { Text("Club verlassen?") },
        text = { Text("Danach brauchst du einen neuen Beitritt, um die Rangliste und Clubbeiträge zu sehen.") },
        confirmButton = { TextButton(onClick = { leave = false; community.leaveClub() }) { Text("Verlassen") } },
        dismissButton = { TextButton(onClick = { leave = false }) { Text("Bleiben") } }
    )
}

@Composable
private fun ReadStatus(status: LibraryStatus) {
    when (status) {
        LibraryStatus.DENIED -> Text("Zugriff verweigert. Anmeldung und Rechte prüfen.", color = Peach)
        LibraryStatus.MISSING_SPACE -> Text("Space fehlt oder ist nicht sichtbar.", color = Muted)
        LibraryStatus.UNAVAILABLE -> Text("Nicht verfügbar. Bitte erneut versuchen.", color = Peach)
        LibraryStatus.PARTIAL -> Text("Unvollständig geladen.", color = Peach)
        LibraryStatus.OK -> Unit
    }
}

@Composable
private fun RankedRuns(runs: List<SharedRun>, status: LibraryStatus) {
    var weekOffset by rememberSaveable { mutableIntStateOf(0) }
    val start = weekOf(LocalDate.now(communityZone)).minusWeeks(weekOffset.toLong())
    val end = start.plusDays(6)
    val formatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMANY)
    val ranking = rankWeek(runs, start)
    CardBlock {
        Text("Wochenrangliste", style = MaterialTheme.typography.titleMedium)
        Text("${start.format(formatter)} – ${end.format(formatter)}", color = Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { weekOffset++ }) { Text("Frühere Woche") }
            TextButton(enabled = weekOffset > 0, onClick = { weekOffset-- }) { Text("Später") }
        }
        ReadStatus(status)
        if (ranking.isEmpty() && status == LibraryStatus.OK) Text("Für diese Woche gibt es keine Läufe mit Distanzangabe.", color = Muted)
        ranking.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${row.rank}.", color = Lime)
                Text(row.author.handle, Modifier.weight(1f))
                Text("${Metrics.km(row.meters.toDouble())} km")
            }
        }
    }
    CardBlock {
        Text("Geteilte Läufe", style = MaterialTheme.typography.titleMedium)
        val weekly = runs.filter { weekOf(it.day) == start }
        if (weekly.isEmpty() && status == LibraryStatus.OK) Text("Für diese Woche gibt es noch keine Beiträge.", color = Muted)
        weekly.forEach {
            Column {
                Text(it.author.handle)
                val details = listOfNotNull(
                    it.day.format(formatter), it.modeLabel,
                    it.meters?.let { meters -> "${Metrics.km(meters.toDouble())} km" },
                    it.activeSeconds?.let { seconds -> Metrics.duration(seconds.toDouble()) },
                )
                Text(details.joinToString(" · "), color = Muted)
            }
        }
    }
}

@Composable
internal fun ShareRunCard(run: Run, community: Community, openCommunity: () -> Unit) {
    val state by community.state.collectAsStateWithLifecycle()
    val summary = SharedSummary.from(run) ?: return
    val existing = state.shares.filter { it.runId == run.id }
    var show by remember(run.id, state.account?.did) { mutableStateOf(false) }
    var friends by remember(run.id, state.account?.did) { mutableStateOf(true) }
    var club by remember(run.id, state.account?.did) { mutableStateOf(false) }
    CardBlock {
        Text("Mit der Community teilen", style = MaterialTheme.typography.titleMedium)
        if (state.account == null) {
            OutlinedButton(onClick = openCommunity) { Text("Community öffnen") }
        } else {
            Text("Privat für ${state.account!!.did} · ${summary.day} · ${summary.meters} m · ${summary.activeSeconds} s", color = Muted)
            Button(enabled = !state.busy, onClick = { community.saveRun(run.id, summary) }) { Text("Lauf privat speichern") }
            OutlinedButton(enabled = !state.busy, onClick = {
                friends = existing.isEmpty() || existing.any { it.target == ShareTarget.FRIENDS }
                club = existing.any { it.target == ShareTarget.MUNICH }
                show = true
            }) {
                Text(if (existing.isEmpty()) "Zusammenfassung teilen" else "Freigaben aktualisieren")
            }
            existing.forEach { PublicationRow(it, state.busy, community) }
            state.message?.let { Text(it, color = Peach) }
        }
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text("Lauf teilen") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${summary.day.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))} · ${summary.mode.label} · ${Metrics.km(summary.meters.toDouble())} km · ${Metrics.duration(summary.activeSeconds.toDouble())} aktive Zeit")
                    Text("Bei neuen Freigaben sehen die Empfänger auch, wann du den Lauf mit Laufklar geteilt hast. Die Startzeit bleibt privat.", color = Muted)
                    if (friends && !state.feedEnabled) Text("Dafür richtet Laufklar den privaten Feed und den Posteingang für Freundschaftsanfragen ein.", color = Muted)
                    FilterChip(friends, { friends = !friends }, label = { Text("Bestätigte Freunde") })
                    FilterChip(club, { club = !club }, label = { Text("Mitglieder von Läufer München") })
                }
            },
            confirmButton = {
                Button(enabled = !state.busy && (friends || club), onClick = {
                    val targets = buildSet {
                        if (friends) add(ShareTarget.FRIENDS)
                        if (club) add(ShareTarget.MUNICH)
                    }
                    show = false
                    community.share(run.id, summary, targets)
                }) { Text("Teilen") }
            },
            dismissButton = { TextButton(onClick = { show = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun PublicationRow(publication: Publication, busy: Boolean, community: Community) {
    Text("${publication.target.label} · ${publication.summary.day} · ${Metrics.km(publication.summary.meters.toDouble())} km")
    when (publication.state) {
        Delivery.SHARED -> TextButton(enabled = !busy, onClick = {
            community.withdraw(publication.runId, publication.target)
        }) { Text("Freigabe zurückziehen") }
        Delivery.SHARING, Delivery.WITHDRAWING -> {
            Text(if (publication.state == Delivery.SHARING) "Teilen ausstehend" else "Rücknahme ausstehend", color = Peach)
            TextButton(enabled = !busy, onClick = { community.retry(publication) }) { Text("Erneut versuchen") }
        }
    }
}

private fun Context.openCommunityUrl(url: String) {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}

private fun Context.shareInvite(handle: String) {
    val url = Uri.parse("${SocialSchema.site}/einladung").buildUpon().appendQueryParameter("handle", handle).build().toString()
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    startActivity(Intent.createChooser(intent, "Laufklar-Einladung teilen"))
}
