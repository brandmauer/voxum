package com.brandmauer.voxum

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.security.spec.PKCS8EncodedKeySpec

private const val CNXN = 0x4e584e43
private const val AUTH = 0x48545541
private const val OPEN = 0x4e45504f
private const val OKAY = 0x59414b4f
private const val CLSE = 0x45534c43
private const val WRTE = 0x45545257

private class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

/** Минимальный клиент ADB по Wi-Fi. Вызывать только из одного фонового потока. */
class AdbClient(context: Context, private val address: String) : Closeable {
    private val keyFile = File(context.filesDir, "adbkey")
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var lastId = 0

    fun shell(command: String, timeout: Int = 8000): String {
        var opened = false
        fun run(): String {
            connect()
            socket?.soTimeout = timeout
            val id = ++lastId
            send(OPEN, id, 0, "shell:$command\u0000".toByteArray())
            val out = ByteArrayOutputStream()
            while (true) {
                val m = read()
                if (m.arg1 != id) continue
                when (m.command) {
                    OKAY -> opened = true
                    WRTE -> {
                        out.write(m.data)
                        send(OKAY, id, m.arg0)
                    }
                    CLSE -> {
                        if (!opened) throw IOException("ТВ отклонил команду")
                        send(CLSE, id, m.arg0)
                        return out.toString("UTF-8")
                    }
                }
            }
        }
        val reused = socket != null
        return try {
            run()
        } catch (e: IOException) {
            close()
            // повтор только если команда ещё не началась, чтобы не нажать дважды
            if (opened || !reused) throw e
            run()
        }
    }

    private fun connect() {
        if (socket != null) return
        val host = address.substringBeforeLast(':')
        val port = address.substringAfterLast(':', "5555").toIntOrNull() ?: 5555
        var stage = "open"
        Progress.step("Подключение к $host:$port…")
        try {
            val s = Socket()
            socket = s
            s.connect(InetSocketAddress(host, port), 4000)
            stage = "hello"
            s.soTimeout = 8000
            input = DataInputStream(s.getInputStream())
            send(CNXN, 0x01000000, 4096, "host::\u0000".toByteArray())
            var m = read()
            if (m.command == AUTH) {
                val (key, open) = keys()
                send(AUTH, 2, 0, sign(key, m.data))
                m = read()
                if (m.command == AUTH) {
                    send(AUTH, 3, 0, publicKey(open))
                    stage = "confirm"
                    Progress.step("На экране ТВ нажмите «Разрешить» (60 с)")
                    s.soTimeout = 60000
                    m = read()
                    s.soTimeout = 8000
                }
            }
            if (m.command == 0x534c5453) throw IOException("ТВ требует TLS: включите «Отладку по сети», не беспроводную")
            if (m.command != CNXN) throw IOException("ТВ отклонил ключ")
            Progress.step("Подключено, выполняю…")
        } catch (e: IOException) {
            close()
            throw IOException(
                when (stage) {
                    "open" -> "$host:$port недоступен. Проверьте IP, Wi-Fi и «Отладку по сети» на ТВ"
                    "confirm" -> "Запрос на ТВ не подтверждён"
                    else -> e.message ?: "ТВ не отвечает"
                }, e
            )
        }
    }

    /** Подпись RSA PKCS#1 без Signature: на старых Android провайдер падает на ключе Conscrypt. */
    private fun sign(key: PrivateKey, token: ByteArray): ByteArray {
        val rsa = key as RSAPrivateKey
        val prefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
        val body = prefix + token
        val size = (rsa.modulus.bitLength() + 7) / 8
        val block = ByteArray(size) { 0xff.toByte() }
        block[0] = 0
        block[1] = 1
        block[size - body.size - 1] = 0
        body.copyInto(block, size - body.size)
        val raw = BigInteger(1, block).modPow(rsa.privateExponent, rsa.modulus).toByteArray()
        val result = ByteArray(size)
        val length = minOf(raw.size, size)
        raw.copyInto(result, size - length, raw.size - length)
        return result
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val buffer = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
        buffer.putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data)
        val out = socket?.getOutputStream() ?: throw IOException("Нет соединения")
        out.write(buffer.array())
        out.flush()
    }

    private fun read(): Message {
        val stream = input ?: throw IOException("Нет соединения")
        val header = ByteArray(24)
        stream.readFully(header)
        val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = h.int
        val arg0 = h.int
        val arg1 = h.int
        val size = h.int
        if (size !in 0..1_048_576) throw IOException("Неверный ответ ADB")
        val data = ByteArray(size)
        stream.readFully(data)
        return Message(command, arg0, arg1, data)
    }

    private fun keys(): Pair<PrivateKey, RSAPublicKey> {
        val pubFile = File(keyFile.path + ".pub")
        if (!keyFile.exists() || !pubFile.exists()) {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            val pair = generator.generateKeyPair()
            keyFile.writeBytes(pair.private.encoded)
            pubFile.writeBytes(pair.public.encoded)
        }
        val factory = KeyFactory.getInstance("RSA")
        return factory.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes())) to
            factory.generatePublic(X509EncodedKeySpec(pubFile.readBytes())) as RSAPublicKey
    }

    /** Открытый ключ в формате Android (524 байта, base64). */
    private fun publicKey(key: RSAPublicKey): ByteArray {
        val n = key.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val buffer = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        fun putNumber(value: BigInteger) {
            for (i in 0 until 64) buffer.putInt(value.shiftRight(32 * i).toInt())
        }
        buffer.putInt(64)
        buffer.putInt(r32.subtract(n.mod(r32).modInverse(r32)).toInt())
        putNumber(n)
        putNumber(BigInteger.ONE.shiftLeft(4096).mod(n))
        buffer.putInt(key.publicExponent.toInt())
        return (Base64.encodeToString(buffer.array(), Base64.NO_WRAP) + " voxum\u0000").toByteArray()
    }

    override fun close() {
        try {
            socket?.close()
        } catch (ignored: IOException) {
        }
        socket = null
        input = null
    }
}
