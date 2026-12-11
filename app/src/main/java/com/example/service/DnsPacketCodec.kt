package com.example.service

import java.nio.ByteBuffer

data class ParsedDnsPacket(
    val ipHeaderLen: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val dnsPayload: ByteArray,
    val queryDomain: String?,
    val ipVersion: Int = 4
)

/**
 * Pure-Kotlin IPv4 + IPv6 + UDP + DNS packet parser and response builder
 * for zero-overhead local DNS firewall sinkholing and upstream SafeSearch forwarding.
 */
object DnsPacketCodec {

    fun parseDnsPacket(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        return when (version) {
            4 -> parseIpv4UdpDns(packet, length)
            6 -> parseIpv6UdpDns(packet, length)
            else -> null
        }
    }

    fun parseIpv6UdpDns(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 48) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 6) return null

        val nextHeader = packet[6].toInt() and 0xFF
        if (nextHeader != 17) return null // UDP only

        val ipHeaderLen = 40
        val srcIp = packet.copyOfRange(8, 24)
        val dstIp = packet.copyOfRange(24, 40)

        val srcPort = ((packet[ipHeaderLen].toInt() and 0xFF) shl 8) or (packet[ipHeaderLen + 1].toInt() and 0xFF)
        val dstPort = ((packet[ipHeaderLen + 2].toInt() and 0xFF) shl 8) or (packet[ipHeaderLen + 3].toInt() and 0xFF)
        if (dstPort != 53) return null

        val udpLen = ((packet[ipHeaderLen + 4].toInt() and 0xFF) shl 8) or (packet[ipHeaderLen + 5].toInt() and 0xFF)
        val dnsStart = ipHeaderLen + 8
        val dnsLen = (udpLen - 8).coerceAtMost(length - dnsStart)
        if (dnsLen < 12) return null

        val dnsPayload = packet.copyOfRange(dnsStart, dnsStart + dnsLen)
        val queryDomain = extractDnsQname(dnsPayload)

        return ParsedDnsPacket(
            ipHeaderLen = ipHeaderLen,
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            dnsPayload = dnsPayload,
            queryDomain = queryDomain,
            ipVersion = 6
        )
    }

    fun parseIpv4UdpDns(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 8) return null

        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return null // UDP only

        val srcIp = packet.copyOfRange(12, 16)
        val dstIp = packet.copyOfRange(16, 20)

        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != 53) return null

        val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        val dnsStart = ihl + 8
        val dnsLen = (udpLen - 8).coerceAtMost(length - dnsStart)
        if (dnsLen < 12) return null

        val dnsPayload = packet.copyOfRange(dnsStart, dnsStart + dnsLen)
        val queryDomain = extractDnsQname(dnsPayload)

        return ParsedDnsPacket(
            ipHeaderLen = ihl,
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            dnsPayload = dnsPayload,
            queryDomain = queryDomain
        )
    }

    fun extractDnsQname(dns: ByteArray): String? {
        if (dns.size < 13) return null
        val sb = StringBuilder()
        var idx = 12
        var guard = 0
        while (idx < dns.size && guard < 128) {
            guard++
            val labelLen = dns[idx].toInt() and 0xFF
            if (labelLen == 0) break
            if ((labelLen and 0xC0) == 0xC0) break // Pointer not expected in query QNAME
            idx++
            if (idx + labelLen > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until labelLen) {
                sb.append(dns[idx + i].toInt().toChar())
            }
            idx += labelLen
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }

    /**
     * Synthesizes an instant NXDOMAIN (RCODE = 3) DNS response so blocked adult
     * domains fail immediately with zero network leakage.
     */
    fun buildNxDomainDnsPayload(queryDns: ByteArray): ByteArray {
        val response = queryDns.copyOf()
        if (response.size >= 12) {
            // QR=1 (Response), RD preserved
            val origFlags1 = response[2].toInt() and 0xFF
            response[2] = (origFlags1 or 0x80).toByte()
            // RA=1, RCODE=3 (NXDOMAIN)
            response[3] = 0x83.toByte()
            // ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
            response[6] = 0
            response[7] = 0
            response[8] = 0
            response[9] = 0
            response[10] = 0
            response[11] = 0
        }
        return response
    }

    /** Build an explicit SERVFAIL response instead of silently dropping a DNS request. */
    fun buildServFailDnsPayload(queryDns: ByteArray): ByteArray {
        val response = queryDns.copyOf()
        if (response.size >= 12) {
            val originalFlags = response[2].toInt() and 0xFF
            response[2] = (originalFlags or 0x80).toByte()
            // RA=1, RCODE=2 (SERVFAIL); preserve the request's RD bit.
            response[3] = ((response[3].toInt() and 0xF0) or 0x82).toByte()
            response[6] = 0
            response[7] = 0
            response[8] = 0
            response[9] = 0
            response[10] = 0
            response[11] = 0
        }
        return response
    }

    /**
     * Wraps a DNS response payload into a complete IPv4 or IPv6 + UDP packet addressed back to the local client.
     */
    fun buildDnsResponse(
        request: ParsedDnsPacket,
        dnsResponsePayload: ByteArray
    ): ByteArray {
        return if (request.ipVersion == 6) {
            buildIpv6UdpResponse(request, dnsResponsePayload)
        } else {
            buildIpv4UdpResponse(request, dnsResponsePayload)
        }
    }

    fun buildIpv6UdpResponse(
        request: ParsedDnsPacket,
        dnsResponsePayload: ByteArray
    ): ByteArray {
        val ipHeaderLen = 40
        val udpHeaderLen = 8
        val udpLen = udpHeaderLen + dnsResponsePayload.size
        val totalLen = ipHeaderLen + udpLen

        val out = ByteArray(totalLen)
        val buf = ByteBuffer.wrap(out)

        // IPv6 header (40 bytes)
        buf.put(0x60.toByte()) // Version 6
        buf.put(0x00.toByte())
        buf.put(0x00.toByte())
        buf.put(0x00.toByte())
        buf.putShort(udpLen.toShort()) // Payload length
        buf.put(17.toByte()) // Next header: UDP
        buf.put(64.toByte()) // Hop limit
        buf.put(request.dstIp) // Swapped source IPv6 (16 bytes)
        buf.put(request.srcIp) // Swapped destination IPv6 (16 bytes)

        // UDP header
        buf.putShort(request.dstPort.toShort())
        buf.putShort(request.srcPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0) // Checksum placeholder

        // DNS payload
        buf.put(dnsResponsePayload)

        // Compute mandatory RFC 8200 IPv6 UDP checksum with pseudo-header
        val udpChecksum = computeIpv6UdpChecksum(
            srcIp = request.dstIp,
            dstIp = request.srcIp,
            udpSegment = out,
            udpOffset = ipHeaderLen,
            udpLength = udpLen
        )
        out[ipHeaderLen + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[ipHeaderLen + 7] = (udpChecksum and 0xFF).toByte()
        return out
    }

    private fun computeIpv6UdpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        udpSegment: ByteArray,
        udpOffset: Int,
        udpLength: Int
    ): Int {
        var sum = 0
        for (idx in 0 until 16 step 2) {
            sum += ((srcIp[idx].toInt() and 0xFF) shl 8) or (srcIp[idx + 1].toInt() and 0xFF)
        }
        for (idx in 0 until 16 step 2) {
            sum += ((dstIp[idx].toInt() and 0xFF) shl 8) or (dstIp[idx + 1].toInt() and 0xFF)
        }
        sum += (udpLength ushr 16) and 0xFFFF
        sum += udpLength and 0xFFFF
        sum += 17 // Next header UDP

        var i = udpOffset
        val end = udpOffset + udpLength
        while (i < end - 1) {
            sum += ((udpSegment[i].toInt() and 0xFF) shl 8) or (udpSegment[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (udpSegment[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val result = sum.inv() and 0xFFFF
        return if (result == 0) 0xFFFF else result
    }

    /**
     * Wraps a DNS response payload into a complete IPv4 + UDP packet addressed back to the local client.
     */
    fun buildIpv4UdpResponse(
        request: ParsedDnsPacket,
        dnsResponsePayload: ByteArray
    ): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalLen = ipHeaderLen + udpHeaderLen + dnsResponsePayload.size
        val udpLen = udpHeaderLen + dnsResponsePayload.size

        val out = ByteArray(totalLen)
        val buf = ByteBuffer.wrap(out)

        // IPv4 header
        buf.put(0x45.toByte()) // Version 4, IHL 5 (20 bytes)
        buf.put(0x00.toByte()) // TOS
        buf.putShort(totalLen.toShort())
        buf.putShort(0x1C46.toShort()) // Identification
        buf.putShort(0x4000.toShort()) // Flags: Don't Fragment
        buf.put(64.toByte()) // TTL
        buf.put(17.toByte()) // Protocol: UDP
        buf.putShort(0) // Checksum placeholder
        buf.put(request.dstIp) // Swapped source IP (DNS server)
        buf.put(request.srcIp) // Swapped destination IP (local client)

        // Compute IPv4 header checksum
        val ipChecksum = computeChecksum(out, 0, ipHeaderLen)
        out[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        out[11] = (ipChecksum and 0xFF).toByte()

        // UDP header
        buf.putShort(request.dstPort.toShort()) // Source port (53)
        buf.putShort(request.srcPort.toShort()) // Destination port (client ephemeral)
        buf.putShort(udpLen.toShort())
        buf.putShort(0) // UDP checksum placeholder

        // DNS payload
        buf.put(dnsResponsePayload)

        // Compute RFC 768 IPv4 UDP checksum with pseudo-header
        val udpChecksum = computeUdpChecksum(
            srcIp = request.dstIp,
            dstIp = request.srcIp,
            udpSegment = out,
            udpOffset = ipHeaderLen,
            udpLength = udpLen
        )
        out[ipHeaderLen + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[ipHeaderLen + 7] = (udpChecksum and 0xFF).toByte()
        return out
    }

    private fun computeUdpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        udpSegment: ByteArray,
        udpOffset: Int,
        udpLength: Int
    ): Int {
        var sum = 0
        // IPv4 pseudo-header: srcIp (4) + dstIp (4) + protocol (17) + udpLength (2)
        sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
        sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
        sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
        sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
        sum += 17 // UDP protocol
        sum += udpLength

        var i = udpOffset
        val end = udpOffset + udpLength
        while (i < end - 1) {
            sum += ((udpSegment[i].toInt() and 0xFF) shl 8) or (udpSegment[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (udpSegment[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val result = sum.inv() and 0xFFFF
        return if (result == 0) 0xFFFF else result
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var i = offset
        val end = offset + length
        while (i < end - 1) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }
}
