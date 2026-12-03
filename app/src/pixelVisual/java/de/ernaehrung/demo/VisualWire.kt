package de.ernaehrung.demo

import android.net.LocalServerSocket
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal data class ImageFrame(val id: String, val jpeg: ByteArray)

internal interface VisualEndpoint {
    fun checkSession()
    fun frame(): ImageFrame?
    fun navigate(command: List<String>): Boolean
}

internal fun randomId(): String = ByteArray(16).also { rng.nextBytes(it) }.hex()
private val rng = SecureRandom()
private val hexDigits = "0123456789abcdef"
private val nonce = Regex("[0-9a-f]{32}")
private val proof = Regex("[0-9a-f]{64}")
private val coordinate = Regex("0|[1-9][0-9]{0,3}")

private fun ByteArray.hex() = buildString(size * 2) {
    for (value in this@hex) {
        append(hexDigits[(value.toInt() and 255) ushr 4])
        append(hexDigits[value.toInt() and 15])
    }
}
internal fun decodeKey(input: String): ByteArray {
    require(proof.matches(input)) { "Invalid session key" }
    return ByteArray(32) { input.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
private fun mac(key: ByteArray, message: String): String = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(key, "HmacSHA256"))
    doFinal(message.toByteArray(Charsets.US_ASCII)).hex()
}
private fun InputStream.line(): String {
    val result = StringBuilder()
    while (result.length <= 160) {
        val b = read()
        if (b == 10) return result.toString()
        if (b < 0) throw EOFException()
        require(b in 32..126)
        result.append(b.toChar())
    }
    throw IllegalArgumentException("Invalid control line")
}
private fun OutputStream.line(message: String) {
    write((message + "\n").toByteArray(Charsets.US_ASCII))
    flush()
}

internal fun serveVisual(socketId: String, key: ByteArray, endpoint: VisualEndpoint, onReady: () -> Unit) {
    check(nonce.matches(socketId))
    // The timer also interrupts blocked writes and clients that dribble their handshake.
    val deadlines = Executors.newSingleThreadScheduledExecutor()
    val server = LocalServerSocket("egvisual_$socketId")
    try {
        val listener = StructPollfd().apply {
            fd = server.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        endpoint.checkSession()
        onReady()
        while (true) {
            endpoint.checkSession()
            if (Os.poll(arrayOf(listener), 200) == 0) continue
            check(listener.revents.toInt() and OsConstants.POLLIN != 0)
            server.accept().use { client ->
                val kill = deadlines.schedule({
                    runCatching { Os.shutdown(client.fileDescriptor, OsConstants.SHUT_RDWR) }
                }, 3, TimeUnit.SECONDS)
                try {
                    // In a production Pixel build the adb forward peer is adbd (shell).
                    if (client.peerCredentials.uid != 2000) return@use
                    client.soTimeout = 1500
                    val input = client.inputStream.buffered()
                    val output = client.outputStream
                    val greeting = input.line().split(' ')
                    if (greeting.size != 2 || greeting[0] != "EGV1" || !nonce.matches(greeting[1])) return@use
                    val challenge = greeting[1] + " " + randomId()
                    output.line("EGV1 " + challenge.substringAfter(' ') + " " + mac(key, "device $challenge"))
                    val received = input.line()
                    if (!proof.matches(received) || !MessageDigest.isEqual(received.toByteArray(Charsets.US_ASCII),
                            mac(key, "host $challenge").toByteArray(Charsets.US_ASCII))) return@use
                    val parts = input.line().split(' ')
                    endpoint.checkSession()
                    when {
                        parts == listOf("END") -> { output.line("OK"); return }
                        parts == listOf("FRAME") -> {
                            val image = endpoint.frame()
                            if (image == null) output.line("STALE") else {
                                check(image.jpeg.size in 1..2_097_152)
                                endpoint.checkSession()
                                output.line("FRAME ${image.id} ${image.jpeg.size}")
                                output.write(image.jpeg)
                                output.flush()
                            }
                        }
                        ((parts.size == 4 && parts[0] == "TAP") ||
                         (parts.size == 6 && parts[0] == "SWIPE")) &&
                            nonce.matches(parts[1]) && parts.drop(2).all(coordinate::matches) -> {
                            output.line(if (endpoint.navigate(parts)) "OK" else "STALE")
                        }
                        else -> output.line("STALE")
                    }
                } catch (_: java.io.IOException) {
                    // A client may close mid-request. The next iteration rechecks the full scope.
                } catch (_: IllegalArgumentException) {
                    // Malformed unauthenticated input receives no diagnostic information.
                } finally {
                    kill.cancel(false)
                }
            }
        }
    } finally {
        server.close()
        deadlines.shutdownNow()
        key.fill(0)
    }
}
