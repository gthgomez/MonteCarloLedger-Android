package com.montecarlo.ledger.sync

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultTransportTest {
    @Test fun redirectsStayLocalAndServerTextIsOmitted() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val count = AtomicInteger()
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { exchange ->
            count.incrementAndGet()
            val body = "private fixture".toByteArray()
            val redirect = exchange.requestURI.path.endsWith("/redirect")
            if (redirect) exchange.responseHeaders.add("Location", "$base/other")
            exchange.sendResponseHeaders(if (redirect) 302 else 503, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val client = VaultHttpClient(base)
            for ((id, code) in listOf("redirect" to 302, "error" to 503)) {
                val error = assertThrows(VaultSyncException::class.java) { client.fetchVault(id, "fixture") }
                assertEquals("read HTTP $code", error.message)
            }
            assertEquals(2, count.get())
            assertThrows(IllegalArgumentException::class.java) { VaultHttpClient("$base?secret=value") }
        } finally {
            server.stop(0)
        }
    }
}
