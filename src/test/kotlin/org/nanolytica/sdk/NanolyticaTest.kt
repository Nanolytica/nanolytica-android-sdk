package org.nanolytica.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NanolyticaValidationTest {

    @Test
    fun `event name valid names pass`() {
        Nanolytica.validateEventName("signup")
        Nanolytica.validateEventName("my_event-1")
    }

    @Test
    fun `event name empty rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("")
        }
    }

    @Test
    fun `event name special chars rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("bad name!")
        }
    }

    @Test
    fun `event name reserved prefix rejected`() {
        assertThrows(Nanolytica.Error.ReservedPrefix::class.java) {
            Nanolytica.validateEventName("nanolytica_outbound")
        }
    }

    @Test
    fun `event name too long rejected`() {
        assertThrows(Nanolytica.Error.InvalidEventName::class.java) {
            Nanolytica.validateEventName("a".repeat(65))
        }
    }

    @Test
    fun `props valid props pass`() {
        val r = Nanolytica.validateProps(mapOf("plan" to "pro"))
        assertEquals("pro", r!!["plan"])
    }

    @Test
    fun `props too many rejected`() {
        val too = (0 until 11).associate { "k$it" to "v" }
        assertThrows(Nanolytica.Error.TooManyProps::class.java) {
            Nanolytica.validateProps(too)
        }
    }

    @Test
    fun `props bad key rejected`() {
        assertThrows(Nanolytica.Error.InvalidPropKey::class.java) {
            Nanolytica.validateProps(mapOf("bad key" to "v"))
        }
    }

    @Test
    fun `props long value rejected`() {
        assertThrows(Nanolytica.Error.InvalidPropValue::class.java) {
            Nanolytica.validateProps(mapOf("k" to "a".repeat(257)))
        }
    }
}

class NanolyticaDeliveryTest {
    @Test fun `flush waits and overflow preserves pending events`() = kotlinx.coroutines.runBlocking {
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/collect") { exchange ->
            val path = org.json.JSONObject(exchange.requestBody.bufferedReader().readText()).getString("path")
            paths.add(path)
            if (path == "/first") { started.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            exchange.sendResponseHeaders(204, -1); exchange.close()
        }
        server.start()
        val file = kotlin.io.path.createTempFile().toFile()
        try {
            Nanolytica.optIn()
            Nanolytica.configure("11111111-1111-4111-8111-111111111111", Nanolytica.Options(endpoint = "http://127.0.0.1:${server.address.port}/", bufferSize = 2), file)
            Nanolytica.pageview("/first")
            org.junit.Assert.assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            Nanolytica.pageview("/second"); Nanolytica.pageview("/third"); Nanolytica.pageview("/fourth")
            org.junit.Assert.assertFalse(Nanolytica.flush(30))
            release.countDown()
            org.junit.Assert.assertTrue(Nanolytica.flush(5000))
            assertEquals(listOf("/first", "/third", "/fourth"), paths.toList())
            file.writeText("saved queue")
            Nanolytica.optOut()
            org.junit.Assert.assertFalse(file.exists())
        } finally { release.countDown(); server.stop(0); file.delete(); Nanolytica.optIn() }
    }

    @Test fun `invalid buffers and UTF-8 props are rejected`() {
        val file = kotlin.io.path.createTempFile().toFile()
        try {
            assertThrows(IllegalArgumentException::class.java) {
                Nanolytica.configure("11111111-1111-4111-8111-111111111111", Nanolytica.Options(bufferSize = 0), file)
            }
            assertThrows(Nanolytica.Error.InvalidPropValue::class.java) {
                Nanolytica.validateProps(mapOf("name" to "é".repeat(129)))
            }
        } finally { file.delete() }
    }
}
