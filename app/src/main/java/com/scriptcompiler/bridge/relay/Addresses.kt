package com.scriptcompiler.bridge.relay

import java.net.InetAddress

private class Block(val prefix: ByteArray, val bits: Int)

private fun block(cidr: String) =
    Block(InetAddress.getByName(cidr.substringBefore('/')).address, cidr.substringAfter('/').toInt())

private operator fun Block.contains(address: ByteArray): Boolean {
    if (address.size != prefix.size) return false
    val whole = bits / 8
    for (i in 0 until whole) if (address[i] != prefix[i]) return false
    val rest = bits % 8
    if (rest == 0) return true
    val mask = (0xFF shl (8 - rest)) and 0xFF
    return ((address[whole].toInt() xor prefix[whole].toInt()) and mask) == 0
}

private val PRIVATE_V4 = listOf(
    "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
    "192.0.0.0/24", "192.0.2.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24",
    "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
).map(::block)

private val GLOBAL_V6 = block("2000::/3")

private val PRIVATE_V6 = listOf("2001::/23", "2001:db8::/32", "2002::/16", "3fff::/20").map(::block)

private val EMBEDDED_V4 = listOf(Block(ByteArray(16).also { it[10] = -1; it[11] = -1 }, 96), block("64:ff9b::/96"))

fun isPublicAddress(address: InetAddress): Boolean = isPublic(address.address)

private fun isPublic(ip: ByteArray): Boolean = when {
    ip.size == 4 -> PRIVATE_V4.none { ip in it }
    EMBEDDED_V4.any { ip in it } -> isPublic(ip.copyOfRange(12, 16))
    else -> ip in GLOBAL_V6 && PRIVATE_V6.none { ip in it }
}
