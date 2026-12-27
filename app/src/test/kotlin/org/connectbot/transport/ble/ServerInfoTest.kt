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
import org.junit.Test

class ServerInfoTest {
    @Test
    fun parsesALinuxServer() {
        val info = ServerInfo.parse("name=my-pi;mtu=517;psm=128,129;chan=1;psm_mtu=1024,64;dle=0")
        assertThat(info).isEqualTo(ServerInfo("my-pi", listOf(128, 129), setOf(1), setOf(1), busy = false, mayStall = false))
    }

    @Test
    fun parsesAMacServer() {
        val info = ServerInfo.parse("name=my-mac;mtu=515;psm=192;chan=1;s2c_sdu=64;gatt=0")
        assertThat(info).isEqualTo(ServerInfo("my-mac", listOf(192), setOf(1), emptySet(), busy = false, mayStall = true))
    }

    @Test
    fun parsesAnOldServerAndIgnoresUnknownKeys() {
        val info = ServerInfo.parse("proto=1;name=pi;mtu=23;busy=1;future=x;novalue")
        assertThat(info).isEqualTo(ServerInfo("pi", emptyList(), emptySet(), setOf(1), busy = true, mayStall = false))
        // A key's value is not mistaken for another key.
        assertThat(ServerInfo.parse("name=busy=1x").busy).isFalse()
    }

    @Test
    fun readsMalformedValuesAsAbsentAndTheFirstOfAKey() {
        assertThat(ServerInfo.parse("name=a;name=b").name).isEqualTo("a")
        assertThat(ServerInfo.parse("busy=1;busy=0").busy).isTrue()
        listOf("", "two words", "-pi", "pi\u001b[2J").forEach { assertThat(ServerInfo.parse("name=$it").name).describedAs(it).isNull() }
        listOf("22", "x", "+64", "65536").forEach { assertThat(ServerInfo.parse("s2c_sdu=$it").mayStall).describedAs(it).isFalse() }
    }

    /** The lists of blessh docs/protocol.md, "Reading INFO". */
    @Test
    fun matchesTheProtocolTestVectorsForLists() {
        mapOf(
            "psm=128,,129;chan=1" to listOf(128, 129),
            "psm=128,x,129;chan=1;psm_mtu=1024,512,64" to listOf(128, 129),
            "psm=128,x,129;chan=1;psm_mtu=1024,64" to listOf(128, 129),
            "psm=128,129;chan=1;psm_mtu=1024,10" to listOf(128, 129),
            "psm=128,x;chan=1;psm_mtu=1024,x" to listOf(128),
            "psm=128,129,128;chan=01" to listOf(128, 129),
            "psm=1,127,128,255,256;chan=1" to listOf(128, 255),
            // "Test vectors for the choice", a client that cannot choose its receive MTU.
            "name=a;psm=128,129;chan=1;psm_mtu=1024,64;dle=0" to listOf(128, 129),
            "name=a;psm=128;chan=1;psm=129" to listOf(128),
            "name=a;psm=128,129,130,131,132;chan=1" to listOf(128, 129, 130, 131),
        ).forEach { (info, psms) ->
            val parsed = ServerInfo.parse(info)
            assertThat(parsed.psms).describedAs(info).isEqualTo(psms)
            assertThat(parsed.channelVersions).describedAs(info).containsExactly(1)
        }
        // Without "psm" or "chan" there is no channel.
        listOf("chan=1", "psm=128", "psm=1;chan=1", "psm=128;chan=0").forEach {
            assertThat(ServerInfo.parse(it).channelVersions).describedAs(it).isEmpty()
        }
    }

    /** The test vectors of blessh docs/protocol.md, "Versions". */
    @Test
    fun matchesTheProtocolTestVectorsForVersions() {
        val none = emptySet<Int>()
        val one = setOf(1)
        val both = setOf(1, 2)
        fun check(info: String, channel: Set<Int>, stream: Set<Int>, expected: Transports) {
            assertThat(ServerInfo.parse(info).transports(Versions(channel, stream))).describedAs(info).isEqualTo(expected)
        }
        fun use(channel: Int?, stream: Int?) = Transports.Usable(channel, stream)
        check("name=a;psm=128;chan=1", one, one, use(1, 1))
        check("name=a;psm=128;chan=1,2", one, one, use(1, 1))
        check("name=a;psm=128;chan=1", both, both, use(1, 1))
        check("name=a;psm=128;chan=2,1;gatt=1,2", both, both, use(2, 2))
        check("name=a;psm=128;chan=2,3;gatt=0", both, one, use(2, null))
        check("name=a;psm=128;chan=1,3;gatt=0", both, one, use(1, null))
        check("name=a;psm=128;chan=2", one, one, use(null, 1))
        check("name=a;psm=128;chan=1;gatt=2", one, one, use(1, null))
        check("name=a;psm=128;chan=1,2;gatt=0", none, one, Transports.NotOffered)
        check("name=a;psm=128;chan=2;gatt=0", one, one, Transports.NoCommonVersion(Side.APP))
        check("name=a;psm=128;chan=2;gatt=2", one, one, Transports.NoCommonVersion(Side.APP))
        check("name=a;psm=128;chan=1;gatt=0", setOf(2, 3), one, Transports.NoCommonVersion(Side.SERVER))
        check("name=a;psm=128;chan=1,4;gatt=0", setOf(2, 3), one, Transports.NoCommonVersion(null))
        check("name=a;psm=128;chan=1;gatt=2", setOf(2), one, Transports.NoCommonVersion(null))
        check("name=a;gatt=2", none, one, Transports.NoCommonVersion(Side.APP))
        check("name=a", one, one, use(null, 1))
        check("name=a;gatt=0", one, one, Transports.NotOffered)
        check("name=a;psm=128;chan=1,x,,1,256,0;gatt=0", one, one, use(1, null))
        check("name=a;psm=128;chan=x", one, one, use(null, 1))
        check("name=a;psm=128;chan=0", one, one, use(null, 1))
        check("name=a;gatt=x", one, one, use(null, 1))
        check("name=a;gatt=", one, one, use(null, 1))
        check("name=a;gatt=0,1", one, one, use(null, 1))
        check("name=a;gatt=0;gatt=1", one, one, Transports.NotOffered)
    }

    @Test
    fun noticesANewerServer() {
        val ours = Versions(setOf(1), setOf(1))
        fun newer(info: String, v: Versions = ours) = ServerInfo.parse(info).isNewerThan(v)
        assertThat(newer("psm=128;chan=1,2")).isTrue()
        assertThat(newer("psm=128;chan=1;gatt=1,2")).isTrue()
        assertThat(newer("psm=128;chan=1")).isFalse()
        assertThat(newer("psm=128;chan=1,256")).isFalse()
        // Not for a transport the phone lacks.
        assertThat(newer("psm=128;chan=1,2", Versions(emptySet(), setOf(1)))).isFalse()
    }

    @Test
    fun scanFindsOnlyTheWantedServer() {
        val scan = NameScan("my-pi")
        assertThat(scan.matches("A1", "other")).isFalse()
        assertThat(scan.matches("A2", null)).isFalse()
        assertThat(scan.matches("A3", "two words")).isFalse()
        assertThat(scan.matches("A4", null)).isFalse()
        // The name comes in a packet of its own.
        assertThat(scan.matches("A4", "My-Pi")).isTrue()
        // INFO there says another name: it is not taken again.
        scan.isOther("A4", "elsewhere")
        assertThat(scan.matches("A4", "my-pi")).isFalse()
        assertThat(scan.notFound()).isEqualTo(
            "No blessh server named \"my-pi\" found nearby. In range: other, elsewhere. " +
                "In range, name not heard: A2, A3 (try again, or save the host with this address)",
        )
        assertThat(NameScan("my-pi").notFound()).isEqualTo("No blessh server named \"my-pi\" found nearby")
    }

    @Test
    fun replacesWhatATerminalWouldActOn() {
        assertThat(printable("busy (4 sessions), \u00e9t\u00e9")).isEqualTo("busy (4 sessions), \u00e9t\u00e9")
        assertThat(printable("a\u001b[2J\r\nb\u202ec\u009bd")).isEqualTo("a\uFFFD[2J\uFFFD\uFFFDb\uFFFDc\uFFFDd")
    }

    @Test
    fun checksNamesByHostNameRules() {
        listOf("rns-3", "my-Pi.lan", "a", "x".repeat(29)).forEach { assertThat(ServerNames.isValid(it)).describedAs(it).isTrue() }
        listOf("", "-pi", "pi-", "a..b", "two words", "pi_3", "x".repeat(30), "AA:BB:CC:DD:EE:FF").forEach {
            assertThat(ServerNames.isValid(it)).describedAs(it).isFalse()
        }
    }

    @Test
    fun comparesNamesLikeHostNames() {
        assertThat(ServerNames.same("RNS-3", "rns-3")).isTrue()
        assertThat(ServerNames.same("rns-3.", "rns-3")).isTrue()
        assertThat(ServerNames.same("rns-3", "rns-30")).isFalse()
    }
}
