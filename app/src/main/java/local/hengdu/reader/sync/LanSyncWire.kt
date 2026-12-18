package local.hengdu.reader.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class LanSyncWire(secret: ByteArray, deviceId: String) {
    private val random = SecureRandom()
    private val deviceTag = digest(deviceId.encodeToByteArray()).copyOf(DEVICE_TAG_SIZE)
    private val proofKey = SecretKeySpec(deriveKey(secret, "proof"), "HmacSHA256")
    private val recordKey = SecretKeySpec(deriveKey(secret, "record"), "AES")
    private val cachedSnapshot = AtomicReference(Snapshot(ByteArray(0), NO_DIGEST))

    private val nameEncoder = Base64.getUrlEncoder().withoutPadding()
    val servicePrefix = "Yiman-${nameEncoder.encodeToString(deriveKey(secret, "discovery").copyOf(12))}-"
    val serviceName = servicePrefix + nameEncoder.encodeToString(deviceTag)

    fun exchange(
        socket: Socket,
        initiated: Boolean,
        currentPayload: () -> ByteArray,
        knownDigest: (String) -> ByteArray?,
    ): Received? {
        val (peerId, records) = authenticate(socket, initiated)
        val known = knownDigest(peerId) ?: NO_DIGEST
        val snapshot = snapshot(currentPayload())
        val remoteOffer: ByteArray
        if (initiated) {
            records.write(snapshot.digest + known, CLIENT, OFFER)
            remoteOffer = records.read(SERVER, OFFER, OFFER_SIZE)
        } else {
            remoteOffer = records.read(CLIENT, OFFER, OFFER_SIZE)
            records.write(snapshot.digest + known, SERVER, OFFER)
        }
        if (remoteOffer.size != OFFER_SIZE) throw IOException("Invalid Wi-Fi sync offer")

        val remoteDigest = remoteOffer.copyOfRange(0, DIGEST_SIZE)
        val remoteKnown = remoteOffer.copyOfRange(DIGEST_SIZE, OFFER_SIZE)
        val sends = snapshot.payload.isNotEmpty() && !MessageDigest.isEqual(remoteKnown, snapshot.digest)
        val receives = !MessageDigest.isEqual(remoteDigest, NO_DIGEST) && !MessageDigest.isEqual(remoteDigest, known)
        val payload = if (initiated) {
            if (sends) records.write(snapshot.payload, CLIENT, SNAPSHOT)
            if (receives) records.read(SERVER, SNAPSHOT, MAX_PAYLOAD_SIZE) else null
        } else {
            val received = if (receives) records.read(CLIENT, SNAPSHOT, MAX_PAYLOAD_SIZE) else null
            if (sends) records.write(snapshot.payload, SERVER, SNAPSHOT)
            received
        }
        if (payload == null) return null
        verify(digest(payload), remoteDigest)
        return Received(peerId, remoteDigest, payload)
    }

    private fun authenticate(socket: Socket, initiated: Boolean): Pair<String, Records> {
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        val nonce = randomBytes(CHALLENGE_SIZE)
        val remoteTag: ByteArray
        val transcript: ByteArray

        // Verify possession of the pairing key before reading a frame or releasing the snapshot.
        if (initiated) {
            output.writeInt(PROTOCOL)
            output.write(deviceTag)
            output.write(nonce)
            output.flush()
            remoteTag = input.readBytesExactly(DEVICE_TAG_SIZE)
            val challenge = input.readBytesExactly(CHALLENGE_SIZE)
            transcript = deviceTag + remoteTag + nonce + challenge
            verify(input.readBytesExactly(DIGEST_SIZE), proof(transcript, SERVER))
            output.write(proof(transcript, CLIENT))
            output.flush()
        } else {
            if (input.readInt() != PROTOCOL) throw IOException("Unsupported Wi-Fi sync protocol")
            remoteTag = input.readBytesExactly(DEVICE_TAG_SIZE)
            val challenge = input.readBytesExactly(CHALLENGE_SIZE)
            transcript = remoteTag + deviceTag + challenge + nonce
            output.write(deviceTag)
            output.write(nonce)
            output.write(proof(transcript, SERVER))
            output.flush()
            verify(input.readBytesExactly(DIGEST_SIZE), proof(transcript, CLIENT))
        }
        if (MessageDigest.isEqual(remoteTag, deviceTag)) throw IOException("Cannot sync with this device")

        val peerId = nameEncoder.encodeToString(remoteTag)
        return peerId to Records(input, output, transcript)
    }

    fun transfer(socket: Socket, receiver: Boolean): Transfer {
        val records = authenticate(socket, receiver).second
        val local = if (receiver) CLIENT else SERVER
        val peer = if (receiver) SERVER else CLIENT
        var sent = 0L
        var received = 0L
        return object : Transfer {
            override fun send(bytes: ByteArray) {
                require(bytes.size <= MAX_BLOCK)
                records.write(bytes, local, MIGRATION, sent++)
            }

            override fun receive(): ByteArray = records.read(peer, MIGRATION, MAX_BLOCK, received++)
        }
    }

    interface Transfer {
        fun send(bytes: ByteArray)
        fun receive(): ByteArray
    }

    private fun snapshot(bytes: ByteArray): Snapshot {
        if (bytes.size > MAX_PAYLOAD_SIZE) throw IOException("Wi-Fi sync snapshot exceeds the size limit")
        val cached = cachedSnapshot.get()
        if (cached.payload === bytes) return cached
        return Snapshot(bytes, if (bytes.isEmpty()) NO_DIGEST else digest(bytes)).also(cachedSnapshot::set)
    }

    private fun proof(transcript: ByteArray, role: Byte): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(proofKey)
        update(role)
        doFinal(transcript)
    }

    private fun verify(actual: ByteArray, expected: ByteArray) {
        if (!MessageDigest.isEqual(actual, expected)) throw GeneralSecurityException("Invalid Wi-Fi sync message")
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    private inner class Records(
        private val input: DataInputStream,
        private val output: DataOutputStream,
        private val transcript: ByteArray,
    ) {
        fun write(bytes: ByteArray, role: Byte, type: Byte, sequence: Long? = null) {
            val nonce = randomBytes(CIPHER_NONCE_SIZE)
            val encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, role, type, sequence).doFinal(bytes)
            output.writeInt(encrypted.size)
            output.write(nonce)
            output.write(encrypted)
            output.flush()
        }

        fun read(role: Byte, type: Byte, limit: Int, sequence: Long? = null): ByteArray {
            val encryptedSize = input.readInt()
            if (encryptedSize !in CIPHER_TAG_SIZE..(limit + CIPHER_TAG_SIZE)) {
                throw IOException("Invalid Wi-Fi sync frame length")
            }
            val nonce = input.readBytesExactly(CIPHER_NONCE_SIZE)
            return cipher(
                Cipher.DECRYPT_MODE,
                nonce,
                role,
                type,
                sequence,
            ).doFinal(input.readBytesExactly(encryptedSize))
        }

        private fun cipher(mode: Int, nonce: ByteArray, role: Byte, type: Byte, sequence: Long?): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, recordKey, GCMParameterSpec(CIPHER_TAG_SIZE * Byte.SIZE_BITS, nonce))
                updateAAD(transcript)
                updateAAD(byteArrayOf(role, type))
                if (sequence != null) updateAAD(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(sequence).array())
            }
    }

    data class Received(val peerId: String, val digest: ByteArray, val payload: ByteArray)

    private data class Snapshot(val payload: ByteArray, val digest: ByteArray)

    companion object {
        const val MAX_PAYLOAD_SIZE = 8 * 1024 * 1024
        private const val PROTOCOL = 0x59494D01
        private const val CHALLENGE_SIZE = 32
        private const val DEVICE_TAG_SIZE = 16
        private const val DIGEST_SIZE = 32
        private const val OFFER_SIZE = 2 * DIGEST_SIZE
        private const val CIPHER_NONCE_SIZE = 12
        private const val CIPHER_TAG_SIZE = 16
        private const val SERVER: Byte = 1
        private const val CLIENT: Byte = 2
        private const val OFFER: Byte = 1
        const val MAX_BLOCK = 256 * 1024
        private const val MIGRATION: Byte = 3
        private const val SNAPSHOT: Byte = 2
        private val NO_DIGEST = ByteArray(DIGEST_SIZE)

        private fun DataInputStream.readBytesExactly(size: Int): ByteArray = ByteArray(size).also(::readFully)

        private fun deriveKey(secret: ByteArray, purpose: String): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal("Yiman Wi-Fi sync v1 $purpose".encodeToByteArray())
        }

        private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
