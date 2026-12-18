package app.anynear.anmp.core

import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Old entries of the own mailbox are read again when a relay lists it from the start: a holder that is new for the
 * space, or a device that lost its cursors and the IDs it has seen. Steps taken from them are reported once (web app,
 * 18.12.2026: the answer to an introduction and the question to be a contact for calls came back as cards dated now).
 */
class ReadAgainTest {
    private suspend fun World.connect(a: Device, b: Device) {
        b.core.addContact(a.core.ownContactLink())
        eventually { a.core.contactRequests().any { it.person == b.info.personId } }
        assertTrue(a.core.acceptContactRequest(b.info.personId))
        eventually { b.core.sentContactRequests().none { it.deviceId == a.deviceId } }
        eventually { a.core.canWriteTo(b.deviceId) && b.core.canWriteTo(a.deviceId) }
    }

    /** The same installation started again without its key-value store: no cursors, no seen IDs; the state stays. */
    private suspend fun World.startAgainWithoutCursors(d: Device): Device {
        d.core.stop()
        devices -= d
        return device(d.name, secrets = d.secrets)
    }

    @Test
    fun answerToAnIntroductionIsReportedOnce() = world {
        val anna = device("Anna")
        val ben = device("Ben")
        val ilse = device("Ilse")
        connect(anna, ben)
        connect(anna, ilse)
        val before = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val out = assertNotNull(anna.core.introduce(ilse.info.personId, ben.info.personId, "Kontakt: Ilse"))
        val intro = assertNotNull(ben.await<CoreEvent.Message> { it.mid == out.mid }.intro)
        assertIs<AddContactResult.Requested>(ben.core.acceptIntro(intro))
        val first = anna.await<CoreEvent.IntroAccepted> { it.introId == intro.id }
        // Dated with Ben's answer, not with the time it was read.
        assertTrue(first.timestampMillis in (before - 1000)..(before + 60_000), "${first.timestampMillis} vs $before")
        assertFalse(first.history)
        eventually { ilse.core.contactRequests().any { it.person == ben.info.personId } }

        // Anna's mailbox is read from the start again, Ben's answer with it.
        val again = startAgainWithoutCursors(anna)
        val hi = assertNotNull(ben.core.sendDirect(again.info.personId, "Hallo Anna"))
        again.await<CoreEvent.Message> { it.mid == hi.mid }
        assertTrue(again.none<CoreEvent.IntroAccepted>(1.seconds), "reported again")
        assertEquals(1, ilse.core.contactRequests().size)
    }

    @Test
    fun answeredQuestionForCallsIsNotAskedAgain() = world {
        val a = device("Anna")
        val b = device("Ben")
        val c = device("Tom")
        connect(a, b)
        connect(a, c)
        assertTrue(a.core.askSosContacts(emptyList(), listOf(b.info.personId, c.info.personId)))
        b.await<CoreEvent.SosAsked> { it.person == a.info.personId }
        c.await<CoreEvent.SosAsked> { it.person == a.info.personId }
        assertNotNull(c.core.sosAsks().single().id)
        assertTrue(b.core.answerSosAsk(a.info.personId, true))
        assertTrue(c.core.answerSosAsk(a.info.personId, false))
        eventually { a.core.sosContacts().first { it.person == b.info.personId }.state == SosContact.AGREED }
        eventually { a.core.sosContacts().first { it.person == c.info.personId }.state == SosContact.REFUSED }
        val answers = a.all<CoreEvent.SosContactsChanged>().size

        // Both read their mailbox from the start again, Anna's question with it.
        val ben = startAgainWithoutCursors(b)
        val tom = startAgainWithoutCursors(c)
        for (d in listOf(ben, tom)) {
            val hi = assertNotNull(a.core.sendDirect(d.info.personId, "Hallo"))
            d.await<CoreEvent.Message> { it.mid == hi.mid }
        }
        // Tom said no: not asked again. Ben said yes: he does not answer the old question once more.
        assertTrue(tom.none<CoreEvent.SosAsked>(1.seconds), "asked again")
        assertTrue(tom.core.sosAsks().isEmpty() && ben.core.sosAsks().isEmpty())
        assertEquals(listOf(a.info.personId), ben.core.sosAgreed())
        assertEquals(answers, a.all<CoreEvent.SosContactsChanged>().size)
        assertEquals(SosContact.REFUSED, a.core.sosContacts().first { it.person == tom.info.personId }.state)

        // A new question is one: Tom is asked, Ben answers by himself.
        delay(1.seconds)
        assertTrue(a.core.askSosContacts(emptyList(), listOf(b.info.personId, c.info.personId), again = true))
        tom.await<CoreEvent.SosAsked> { it.person == a.info.personId }
        assertEquals(1, tom.core.sosAsks().size)
        eventually { a.core.sosContacts().first { it.person == ben.info.personId }.state == SosContact.AGREED }
        assertTrue(ben.core.sosAsks().isEmpty())
    }
}
