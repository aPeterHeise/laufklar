package de.laufklar.app.community

import de.laufklar.app.Run
import de.laufklar.app.RunMode
import de.laufklar.app.Workout
import de.laufklar.app.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.LocalDate

class CommunityModelsTest {
    private val peter = Account("did:plc:peter", "peter.example")
    private val jana = Account("did:plc:jana", "jana.example")
    private val sam = Account("did:plc:sam", "sam.example")
    private val sunday = LocalDate.of(2026, 12, 6)
    private val monday = sunday.plusDays(1)

    @Test
    fun rankingUsesCalendarWeekAuthorDidAndOneContributionPerRecord() {
        val run = SharedRun("peter-run-a", peter, monday, 2_500, 900, RunMode.OUTDOOR.label)
        val rows = rankWeek(listOf(
            run, run,
            run.copy(uri = "peter-run-b", author = peter.copy(handle = "new.example"), meters = 1_500),
            run.copy(uri = "jana-run", author = jana, meters = 4_000),
            run.copy(uri = "sam-run", author = sam, meters = 1_000),
            run.copy(uri = "sunday", day = sunday, meters = 20_000),
        ), monday)
        assertEquals(listOf(1, 1, 3), rows.map { it.rank })
        assertEquals(listOf(4_000L, 4_000L, 1_000L), rows.map { it.meters })
        assertEquals(2, rows.single { it.author.did == peter.did }.runCount)
    }

    @Test
    fun sharingUsesBerlinDateAndCorrectedMeters() {
        val start = Instant.parse("2026-12-06T23:15:00Z").toEpochMilli()
        val run = Run(started = start, ended = start + 60_000, mode = RunMode.TREADMILL,
            workout = Workout.EASY, activeSeconds = 60.0, correctedMeters = 430.4, zoneBounds = Profile().bounds)
        assertEquals(SharedSummary(monday, 430, 60, RunMode.TREADMILL), SharedSummary.from(run))
        assertNull(SharedSummary.from(run.copy(ended = null)))
        assertNull(SharedSummary.from(run.copy(correctedMeters = Double.NaN)))
        assertNull(SharedSummary.from(run.copy(activeSeconds = 0.1)))
    }

    @Test
    fun credentialUsesCompressedP256KeyAndRawHttpSignature() {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val didKey = compressedDidKey(key.public as ECPublicKey)
        assertTrue(didKey.startsWith("did:key:zDna"))
        val raw = ecdsaRaw(Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update("laufklar".encodeToByteArray())
            sign()
        })
        assertEquals(64, raw.size)
        val headers = SpaceCredential(SpaceAddress(peter.did, SocialSchema.friendRuns), "https://example.com", "token", key)
            .headers(jana.did)
        assertEquals(jana.did, headers["Atproto-Space-Audience"])
        assertTrue(headers.getValue("Signature-Input").contains("tag=\"atproto-space-credential\""))
        assertFalse(headers.getValue("Signature").contains("token"))
    }
}
