package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.engine.ContentFilterEngine
import com.example.service.DnsPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Aegis Shield", appName)
    }

    @Test
    fun `content filter blocks adult domains and keywords while allowing safe queries`() {
        assertTrue(ContentFilterEngine.evaluateDomain("pornhub.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("m.xvideos.com").blocked)
        assertTrue(ContentFilterEngine.evaluateDomain("videos.xxx").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("hot xxx video").blocked)
        assertTrue(ContentFilterEngine.evaluateSearchOrUrl("gandi video").blocked)

        // Safe words & platforms must never be false-positived
        assertFalse(ContentFilterEngine.evaluateDomain("google.com").blocked)
        assertFalse(ContentFilterEngine.evaluateDomain("youtube.com").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("classic guitar tutorial").blocked)
        assertFalse(ContentFilterEngine.evaluateSearchOrUrl("android studio assessment").blocked)
    }

    @Test
    fun `dns codec builds valid nxdomain response`() {
        // Minimal 12-byte DNS query header + QNAME for "a.xxx"
        val query = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x01, 'a'.code.toByte(), 0x03, 'x'.code.toByte(), 'x'.code.toByte(), 'x'.code.toByte(), 0x00,
            0x00, 0x01, 0x00, 0x01
        )
        assertEquals("a.xxx", DnsPacketCodec.extractDnsQname(query))
        val nx = DnsPacketCodec.buildNxDomainDnsPayload(query)
        assertEquals(0x83.toByte(), nx[3]) // RA=1, RCODE=3 (NXDOMAIN)
    }
}
