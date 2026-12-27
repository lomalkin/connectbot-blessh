/*
 * ConnectBot: simple, powerful, open-source SSH client for Android
 * Copyright 2026 Kenny Root
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.connectbot.transport.ble

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class ChannelHandshakeTest {
    private fun hex(s: String): ByteArray = s.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    /** The test vectors of blessh docs/protocol.md, "Channel handshake". */
    @Test
    fun matchesTheProtocolTestVectors() {
        assertThat(ChannelHandshake.hello("abcd".toByteArray())).isEqualTo(hex("42 4c 53 48 01 00 04 00 00 00 61 62 63 64"))
        val accepted = ChannelHandshake.parseHeader(hex("42 4c 53 48 01 00 04 00 00 00"))
        assertThat(accepted).isEqualTo(ChannelHandshake.Header(version = 1, status = 0, probeLen = 4, optionsLen = 0))
        val refused = hex("42 4c 53 48 01 01 00 00 06 00 01 04 62 75 73 79")
        val header = ChannelHandshake.parseHeader(refused)
        assertThat(header.status).isEqualTo(1)
        assertThat(ChannelHandshake.reason(refused.copyOfRange(10, 10 + header.optionsLen))).isEqualTo("busy")
    }

    private fun answerTo(reply: String) = runBlocking {
        ChannelHandshake.run(hex(reply).inputStream(), ByteArrayOutputStream(), {}, Dispatchers.IO, probeLen = 4)
    }

    /** The replies among these vectors, and what a client does then. */
    @Test
    fun actsOnTheRangeOfAStatus() {
        val echo = ChannelHandshake.probe(4).joinToString(" ") { "%02x".format(it) }
        assertThat(answerTo("42 4c 53 48 01 00 04 00 03 00 c8 01 78 $echo")).isEqualTo(ChannelHandshake.Result.Accepted(1))
        assertThat(answerTo("42 4c 53 48 01 01 00 00 06 00 01 04 62 75 73 79")).isEqualTo(ChannelHandshake.Result.Refused("busy"))
        assertThat(answerTo("42 4c 53 48 01 01 00 00 00 00")).isEqualTo(ChannelHandshake.Result.Refused("no reason given"))
        assertThat(answerTo("42 4c 53 48 01 40 00 00 04 00 01 02 6e 6f")).isEqualTo(ChannelHandshake.Result.Declined(64, "no"))
        assertThat(answerTo("42 4c 53 48 01 80 00 00 06 00 01 04 62 75 73 79")).isEqualTo(ChannelHandshake.Result.NotNow("busy"))
        assertThat(answerTo("42 4c 53 48 01 c0 00 00 00 00")).isEqualTo(ChannelHandshake.Result.Declined(192, "no reason given"))
        // The probe length of such a reply means nothing.
        assertThat(answerTo("42 4c 53 48 01 01 ff ff 00 00")).isEqualTo(ChannelHandshake.Result.Refused("no reason given"))
        listOf(1, 63).forEach { assertThat(ChannelHandshake.declined(it, "x")).isEqualTo(ChannelHandshake.Result.Refused("x")) }
        listOf(128, 129, 191).forEach { assertThat(ChannelHandshake.declined(it, "x")).isEqualTo(ChannelHandshake.Result.NotNow("x")) }
        listOf(64, 127, 192, 255).forEach { assertThat(ChannelHandshake.declined(it, "x")).isEqualTo(ChannelHandshake.Result.Declined(it, "x")) }
        assertThat(ChannelHandshake.declined(1, "a\u001b[2J")).isEqualTo(ChannelHandshake.Result.Refused("a\uFFFD[2J"))
    }

    @Test
    fun skipsUnknownOptionsAndRejectsTruncatedOnes() {
        assertThat(ChannelHandshake.reason(hex("09 01 ff 01 02 6f 6b"))).isEqualTo("ok")
        // Of a reason that occurs twice the first counts.
        assertThat(ChannelHandshake.reason(hex("01 02 6f 6b 01 02 6e 6f"))).isEqualTo("ok")
        assertThat(ChannelHandshake.reason(ByteArray(0))).isNull()
        assertThatThrownBy { ChannelHandshake.reason(hex("01 05 61")) }.isInstanceOf(ChannelHandshake.ProtocolException::class.java)
    }

    @Test
    fun rejectsOtherProtocolsAndVersions() {
        assertThatThrownBy { ChannelHandshake.parseHeader("SSH-2.0-Op".toByteArray()) }.isInstanceOf(ChannelHandshake.ProtocolException::class.java)
        // A refusal, too, has to come in the version of the hello.
        listOf("42 4c 53 48 00 00 04 00 00 00", "42 4c 53 48 02 00 04 00 00 00", "42 4c 53 48 02 81 00 00 04 00 01 02 76 31").forEach {
            assertThatThrownBy { ChannelHandshake.parseHeader(hex(it)) }.describedAs(it).isInstanceOf(ChannelHandshake.ProtocolException::class.java)
        }
    }

    @Test
    fun acceptsAChannelThatEchoesTheProbe() = runBlocking<Unit> {
        val out = ByteArrayOutputStream()
        val probe = ChannelHandshake.probe(64)
        val reply = ChannelHandshake.header(1, ChannelHandshake.STATUS_ACCEPTED, 64, ByteArray(0)) + probe
        val result = ChannelHandshake.run(reply.inputStream(), out, {}, Dispatchers.IO, probeLen = 64)
        assertThat(result).isEqualTo(ChannelHandshake.Result.Accepted(1))
        assertThat(out.toByteArray()).isEqualTo(ChannelHandshake.hello(probe))
    }

    @Test
    fun rejectsAWrongEcho() {
        val reply = ChannelHandshake.header(1, ChannelHandshake.STATUS_ACCEPTED, 4, ByteArray(0)) + "abcd".toByteArray()
        assertThatThrownBy { runBlocking { ChannelHandshake.run(reply.inputStream(), ByteArrayOutputStream(), {}, Dispatchers.IO, probeLen = 4) } }
            .isInstanceOf(ChannelHandshake.ProtocolException::class.java)
    }

    /** Delivers [data], then blocks until closed, as a channel that stopped. */
    private class StallingInput(private val data: ByteArray) : InputStream() {
        private var pos = 0
        private val lock = Object()

        @Volatile
        private var closed = false

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos < data.size) {
                val n = minOf(len, data.size - pos)
                System.arraycopy(data, pos, b, off, n)
                pos += n
                return n
            }
            synchronized(lock) {
                while (!closed) lock.wait()
            }
            throw IOException("closed")
        }

        override fun close() {
            closed = true
            synchronized(lock) { lock.notifyAll() }
        }
    }

    @Test
    fun findsAStalledChannel() = runBlocking<Unit> {
        val probe = ChannelHandshake.probe(64)
        val partial = ChannelHandshake.header(1, ChannelHandshake.STATUS_ACCEPTED, 64, ByteArray(0)) + probe.copyOf(20)
        val input = StallingInput(partial)
        val result = ChannelHandshake.run(input, ByteArrayOutputStream(), { input.close() }, Dispatchers.IO, probeLen = 64, stallMs = 200)
        assertThat(result).isEqualTo(ChannelHandshake.Result.Stalled(echoed = 20, expected = 64))
    }

    /** Delivers a byte now and then: no stall, but no end either. */
    private class DrippingInput(private val data: ByteArray) : InputStream() {
        private var pos = 0

        @Volatile
        var closed = false

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            Thread.sleep(20)
            if (closed) throw IOException("closed")
            b[off] = data[pos++ % data.size]
            return 1
        }
    }

    @Test
    fun limitsTheHandshakeAsAWhole() {
        val input = DrippingInput(ChannelHandshake.header(1, ChannelHandshake.STATUS_ACCEPTED, 2048, ByteArray(0)) + ChannelHandshake.probe(2048))
        assertThatThrownBy {
            runBlocking { ChannelHandshake.run(input, ByteArrayOutputStream(), { input.closed = true }, Dispatchers.IO, stallMs = 5_000, totalMs = 1_000) }
        }.isInstanceOf(IOException::class.java).hasMessage("not finished in 1 s")
    }
}
