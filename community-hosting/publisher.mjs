import { Agent } from '@atproto/api'
import { BrowserOAuthClient } from '@atproto/oauth-client-browser'

const clubSetup = location.pathname === '/club-setup.html'
const expectedDid = clubSetup ? 'did:plc:jo4laonbm6b4s663nhz4necr' : 'did:plc:cwjkpii2bsumw4tk3iypqy6d'
const expectedHandle = clubSetup ? 'laeufer-muenchen.groups.grain.social' : 'peterheise.eurosky.social'
const scope = clubSetup
  ? 'atproto space:de.pheise.apps.laufklar.clubRuns?manage=create'
  : 'atproto repo:com.atproto.lexicon.schema?action=create&action=update'
const files = ['friendRuns', 'friendInbox', 'clubRuns', 'activity', 'friendEvent']
const login = document.getElementById('login')
const publish = document.getElementById('publish')
const status = document.getElementById('status')

try {
  const client = await BrowserOAuthClient.load({
    clientId: new URL(
      '/' + (clubSetup ? 'club-setup' : 'schema-publisher') +
      (location.hostname === 'laufklar-community.web.app' ? '-firebase' : '') + '-client.json',
      location.origin,
    ).href,
    handleResolver: 'https://public.api.bsky.app',
  })
  const result = await client.init()
  if (!result || result.session.did !== expectedDid) {
    status.value = clubSetup ? 'Bitte die vorhandene Münchner Gruppe verbinden.' : 'Bitte das im DNS benannte Eurosky-Konto verbinden.'
    login.disabled = false
    login.onclick = async () => {
      login.disabled = true
      try {
        await client.signIn(expectedHandle, { scope })
      } catch {
        status.value = 'Anmeldung fehlgeschlagen. Bitte erneut versuchen.'
        login.disabled = false
      }
    }
  } else {
    const session = result.session
    const agent = new Agent(session)
    status.value = clubSetup ? 'Gruppe verbunden. Der Lauf-Space kann angelegt werden.' : 'Konto verbunden. Die fünf öffentlichen Formate können veröffentlicht werden.'
    publish.disabled = false
    publish.onclick = async () => {
      publish.disabled = true
      try {
        if (clubSetup) {
          const response = await session.fetchHandler('/xrpc/com.atproto.space.createSpace', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              spaceType: 'de.pheise.apps.laufklar.clubRuns',
              skey: 'self',
              policy: {
                $type: 'org.atgrp.policy',
                publicRead: false,
                grants: [
                  { role: 'member', read: true, write: true },
                  { role: 'admin', read: true, write: true },
                ],
              },
            }),
          })
          const result = await response.json()
          if (!response.ok && result.error !== 'SpaceAlreadyExists') throw new Error(result.error)
          status.value = response.ok ? 'Der private Lauf-Space ist angelegt.' : 'Der Lauf-Space existiert bereits.'
          await session.signOut().catch(() => {})
          return
        }
        const schemas = await Promise.all(files.map(async (name) => {
          const response = await fetch('/lexicons/' + name + '.json')
          if (!response.ok) throw new Error('Lexicon-Datei fehlt')
          const schema = await response.json()
          if (schema.id !== 'de.pheise.apps.laufklar.' + name) throw new Error('Unerwarteter Lexicon-Name')
          return schema
        }))
        for (const schema of schemas) {
          status.value = 'Veröffentliche ' + schema.id + ' …'
          await agent.com.atproto.repo.putRecord({
            repo: expectedDid,
            collection: 'com.atproto.lexicon.schema',
            rkey: schema.id,
            record: { $type: 'com.atproto.lexicon.schema', ...schema },
          })
        }
        status.value = 'Alle fünf Laufklar-Schemas sind veröffentlicht.'
        await session.signOut().catch(() => {})
      } catch (error) {
        status.value = 'Aktion unterbrochen. ' + (error?.error ?? error?.message ?? 'Bitte erneut versuchen.')
        publish.disabled = false
      }
    }
  }
} catch {
  status.value = 'Die Anmeldung konnte nicht initialisiert werden.'
}
