package com.example

import com.example.service.DnsPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsFailureResponseTest {

    @Test
    fun servFailResponsePreservesQueryIdAndSetsResponseCode() {
        // DNS header + one question for a.com (A / IN).
        val query = byteArrayOf(
            0x12, 0x34, // transaction ID
            0x01, 0x00, // standard query, recursion desired
            0x00, 0x01, // QDCOUNT
            0x00, 0x00, // ANCOUNT
            0x00, 0x00, // NSCOUNT
            0x00, 0x00, // ARCOUNT
            0x01, 0x61, 0x03, 0x63, 0x6f, 0x6d, 0x00,
            0x00, 0x01, // QTYPE A
            0x00, 0x01  // QCLASS IN
        )

        val response = DnsPacketCodec.buildServFailDnsPayload(query)

        assertEquals(query[0], response[0])
        assertEquals(query[1], response[1])
        assertTrue((response[2].toInt() and 0x80) != 0) // QR=response
        assertEquals(2, response[3].toInt() and 0x0F) // RCODE=SERVFAIL
        assertEquals(0, response[6].toInt() and 0xFF)
        assertEquals(0, response[7].toInt() and 0xFF)
        assertEquals(0, response[8].toInt() and 0xFF)
        assertEquals(0, response[9].toInt() and 0xFF)
    }

    @Test
    fun servFailBuilderDoesNotMutateOriginalQuery() {
        val query = ByteArray(12)
        query[2] = 0x01
        val original = query.copyOf()

        DnsPacketCodec.buildServFailDnsPayload(query)

        assertTrue(query.contentEquals(original))
    }
}
