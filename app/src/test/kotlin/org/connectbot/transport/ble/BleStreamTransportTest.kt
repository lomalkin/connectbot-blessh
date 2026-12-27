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

import org.assertj.core.api.Assertions.assertThat
import org.connectbot.sshlib.transport.TransportException
import org.junit.Test
import java.util.UUID

class BleStreamTransportTest {
    @Test
    fun normalizesAddresses() {
        val expected = "AA:BB:CC:DD:EE:0F"
        listOf("aa:bb:cc:dd:ee:0f", "AABBCCDDEE0F", "aa-bb-cc-dd-ee-0f", " AA:BB:CC:DD:EE:0F ").forEach {
            assertThat(BleStreamTransport.normalizeAddress(it)).isEqualTo(expected)
        }
    }

    @Test
    fun rejectsInvalidAddresses() {
        listOf("", "AA:BB:CC:DD:EE", "AA:BB:CC:DD:EE:0F:11", "GG:BB:CC:DD:EE:0F", "rns-3.local").forEach {
            assertThat(BleStreamTransport.normalizeAddress(it)).isNull()
        }
    }

    @Test
    fun retriesOnlyLinkFailures() {
        // The words of a server do not make a refusal.
        assertThat(TransportException("Bluetooth connection failed: Server refused the session").refusal).isNull()
        assertThat(refusal("Server is busy with another client").refusal).isNotNull()
        assertThat(TransportException("wrapped", refusal("Server is busy with another client")).refusal).isNotNull()
        val other = TransportException("AA:BB:CC:DD:EE:0F is now \"a\", not \"b\"", NotThisServer("a"))
        assertThat((other.refusal as NotThisServer).name).isEqualTo("a")
    }

    @Test
    fun saysWhyNoTransportIsLeft() {
        val android11 = BlesshConnector.versions(30)
        val android9 = BlesshConnector.versions(28)
        assertThat(BlesshConnector.noTransport(ServerInfo.parse("psm=192;chan=1;gatt=0"), android9))
            .isEqualTo("Server offers only L2CAP channels, which need Android 10 or later")
        assertThat(BlesshConnector.noTransport(ServerInfo.parse("gatt=0"), android11))
            .isEqualTo("Server offers neither an L2CAP channel nor the GATT stream")
        assertThat(BlesshConnector.noTransport(ServerInfo.parse("psm=192;chan=2,3;gatt=0"), android11))
            .isEqualTo("No protocol version in common with the server (L2CAP channel: the server speaks 2, 3, this app 1). Update this app")
        assertThat(BlesshConnector.noTransport(ServerInfo.parse("psm=192;chan=2;gatt=2"), android9))
            .isEqualTo("No protocol version in common with the server (GATT stream: the server speaks 2, this app 1). Update this app")
    }

    @Test
    fun saysWhyNoChannelIsLeft() {
        val mac = ServerInfo.parse("psm=192;chan=1;s2c_sdu=64;gatt=0")
        assertThat(BlesshConnector.noChannel(mac, "cannot connect", allStalled = false))
            .isEqualTo("No L2CAP channel of the server worked (cannot connect), and it serves no GATT stream")
        assertThat(BlesshConnector.noChannel(mac, "the channel stalled", allStalled = true))
            .startsWith("Every L2CAP channel of the server stalled, and it serves no GATT stream. ")
            .contains("Data Length Extension")
        assertThat(BlesshConnector.noChannel(ServerInfo.parse("psm=128;chan=1;gatt=2"), "x", allStalled = true))
            .isEqualTo("Every L2CAP channel of the server stalled, and this app speaks no version of its GATT stream (2)")
    }

    @Test
    fun missingServiceSaysWhatWasFound() {
        assertThat(BleStreamTransport.missingService("AA:BB:CC:DD:EE:0F", emptyList()))
            .isEqualTo("AA:BB:CC:DD:EE:0F reported no services: not a blessh server, or its Bluetooth did not answer")
        val found = listOf(UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"), UUID.fromString("00001801-0000-1000-8000-00805f9b34fb"))
        assertThat(BleStreamTransport.missingService("AA:BB:CC:DD:EE:0F", found)).isEqualTo(
            "AA:BB:CC:DD:EE:0F did not report the blessh service (2 other services): " +
                "not a blessh server, or its Bluetooth did not answer in full",
        )
    }

    @Test
    fun describesCloseReasons() {
        assertThat(BleStreamTransport.describeClose(BleStreamLink.CLOSE_BUSY, "another client is connected"))
            .isEqualTo("Server is busy with another client: another client is connected")
        assertThat(BleStreamTransport.describeClose(BleStreamLink.CLOSE_NORMAL, "")).isEqualTo("Server closed the session")
        assertThat(BleStreamTransport.describeClose(BleStreamLink.CLOSE_SESSION_UNAVAILABLE, "server is shutting down"))
            .isEqualTo("Server ended the SSH session: server is shutting down")
        assertThat(BleStreamTransport.describeClose(BleStreamLink.CLOSE_NORMAL, "a\u001b[2J")).isEqualTo("Server closed the session: a\uFFFD[2J")
        // Reasons added after v1 are shown generically.
        assertThat(BleStreamTransport.describeClose(9, "x")).isEqualTo("Server closed the link: x")
    }

    @Test
    fun saysWhyItCannotScanForAName() {
        val none: (String) -> Boolean = { false }
        val all: (String) -> Boolean = { true }
        assertThat(BlesshConnector.cannotScan(31, none, true)).contains("Nearby devices permission")
        assertThat(BlesshConnector.cannotScan(31, all, false)).isNull()
        assertThat(BlesshConnector.cannotScan(30, none, true)).contains("location permission")
        assertThat(BlesshConnector.cannotScan(30, all, false)).contains("location is on")
        assertThat(BlesshConnector.cannotScan(30, all, true)).isNull()
    }
}
