package org.nanolytica.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NanolyticaValidationTest {

    @Test
    fun `event name: valid names pass`() {
        Nanolytica.validateEventName("signup")
        Nanolytica.validateEventName("my_event-1")
    }

    @Test
    fun `event name: empty rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("")
        }
    }

    @Test
    fun `event name: special chars rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("bad name!")
        }
    }

    @Test
    fun `event name: reserved prefix rejected`() {
        assertThrows(Nanolytica.Error.ReservedPrefix::class.java) {
            Nanolytica.validateEventName("nanolytica_outbound")
        }
    }

    @Test
    fun `event name: too long rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("a".repeat(65))
        }
    }

    @Test
    fun `props: valid props pass`() {
        val r = Nanolytica.validateProps(mapOf("plan" to "pro"))
        assertEquals("pro", r!!["plan"])
    }

    @Test
    fun `props: too many rejected`() {
        val too = (0 until 11).associate { "k$it" to "v" }
        assertThrows(Nanolytica.Error.TooManyProps::class.java) {
            Nanolytica.validateProps(too)
        }
    }

    @Test
    fun `props: bad key rejected`() {
        assertThrows(Nanolytica.Error.InvalidPropKey::class.java) {
            Nanolytica.validateProps(mapOf("bad key" to "v"))
        }
    }

    @Test
    fun `props: long value rejected`() {
        assertThrows(Nanolytica.Error.InvalidPropValue::class.java) {
            Nanolytica.validateProps(mapOf("k" to "a".repeat(257)))
        }
    }
}
