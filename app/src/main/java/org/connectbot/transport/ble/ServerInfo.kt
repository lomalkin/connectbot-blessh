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

import java.util.Locale

/**
 * A blessh server's INFO characteristic (blessh docs/protocol.md, "GATT
 * service" and "Reading INFO"): `key=value` pairs separated by `;`. Unknown
 * keys are ignored, and a value this app does not understand counts as an
 * absent key.
 */
data class ServerInfo(
    val name: String?,
    /** PSMs of the server's L2CAP channels, in the order to try them. */
    val psms: List<Int>,
    /** Versions of the L2CAP transport the server speaks; empty without channels. */
    val channelVersions: Set<Int>,
    /** Versions of the GATT stream the server speaks; empty if it does not serve it. */
    val streamVersions: Set<Int>,
    /** True while another device holds the GATT stream (`busy=1`). */
    val busy: Boolean,
    /** `s2c_sdu`: the server may stall towards a phone without LE Data Length Extension. */
    val mayStall: Boolean,
) {
    /** The transports to use with an app that speaks [ours], as "Versions" there chooses them. */
    fun transports(ours: Versions): Transports {
        val channel = channelVersions.intersect(ours.channel).maxOrNull()
        val stream = streamVersions.intersect(ours.stream).maxOrNull()
        if (channel != null || stream != null) return Transports.Usable(channel, stream)
        val shared = shared(ours)
        if (shared.isEmpty()) return Transports.NotOffered
        return Transports.NoCommonVersion(
            when {
                shared.all { (theirs, own) -> theirs.min() > own.max() } -> Side.APP
                shared.all { (theirs, own) -> theirs.max() < own.min() } -> Side.SERVER
                else -> null
            },
        )
    }

    /** Whether the server speaks a version above those of the app, of a transport both have. */
    fun isNewerThan(ours: Versions): Boolean = shared(ours).any { (theirs, own) -> theirs.max() > own.max() }

    /** The versions of the server and of the app, for each transport both have. */
    private fun shared(ours: Versions) = listOf(channelVersions to ours.channel, streamVersions to ours.stream)
        .filter { (theirs, own) -> theirs.isNotEmpty() && own.isNotEmpty() }

    companion object {
        /** A client need not try more channels than this; INFO is not authenticated. */
        private const val MAX_CHANNELS = 4

        fun parse(value: String): ServerInfo {
            val keys = HashMap<String, String>()
            for (pair in value.split(';')) {
                val i = pair.indexOf('=')
                // Of a key that occurs twice the first counts.
                if (i > 0) keys.getOrPut(pair.substring(0, i)) { pair.substring(i + 1) }
            }
            val psms = numbers(keys["psm"], 128..255).take(MAX_CHANNELS)
            return ServerInfo(
                name = keys["name"]?.takeIf { ServerNames.isValid(it) },
                psms = psms,
                channelVersions = if (psms.isEmpty()) emptySet() else numbers(keys["chan"], VERSIONS).toSet(),
                streamVersions = if (number(keys["gatt"]) == 0) emptySet() else numbers(keys["gatt"], VERSIONS).toSet().ifEmpty { setOf(1) },
                busy = keys["busy"] == "1",
                mayStall = (number(keys["s2c_sdu"]) ?: 0) >= 23,
            )
        }

        private val VERSIONS = 1..255

        private fun number(value: String?): Int? = value
            ?.takeIf { v -> v.length in 1..5 && v.all { it in '0'..'9' } }
            ?.toInt()?.takeIf { it <= 0xFFFF }

        private fun numbers(list: String?, range: IntRange): List<Int> = list.orEmpty().split(',').mapNotNull { number(it) }.filter { it in range }.distinct()
    }
}

/** The versions of each transport the app speaks; none of one the phone lacks. */
data class Versions(val channel: Set<Int>, val stream: Set<Int>)

/** Which side of a connection is the older one. */
enum class Side { APP, SERVER }

sealed class Transports {
    /** The version of each transport to use; null for one that cannot be used. */
    data class Usable(val channel: Int?, val stream: Int?) : Transports()

    /** The server offers no transport that the phone has. */
    data object NotOffered : Transports()

    /** There is one, but no version of it that both speak; [update] is the side to update, if one is the older. */
    data class NoCommonVersion(val update: Side?) : Transports()
}

/**
 * What a scan for the server named [wanted] has heard. Only a server with
 * that name is connected to; the others are for the message.
 */
class NameScan(private val wanted: String) {
    private val heard = LinkedHashMap<String, String?>()
    private val others = HashSet<String>()

    /** Whether the server at [address] is the one; [name] is null while its name was not heard. */
    @Synchronized
    fun matches(address: String, name: String?): Boolean {
        if (address in others) return false
        val valid = name?.takeIf { ServerNames.isValid(it) }
        if (valid != null || address !in heard) heard[address] = valid
        return valid != null && ServerNames.same(valid, wanted)
    }

    /** The server at [address] says in INFO that it is [name]. */
    @Synchronized
    fun isOther(address: String, name: String) {
        others += address
        heard[address] = name
    }

    @Synchronized
    fun notFound(): String {
        val named = heard.values.filterNotNull()
        val unnamed = heard.filterValues { it == null }.keys
        return "No blessh server named \"$wanted\" found nearby" +
            (if (named.isEmpty()) "" else ". In range: ${named.joinToString()}") +
            (if (unnamed.isEmpty()) "" else ". In range, name not heard: ${unnamed.joinToString()} (try again, or save the host with this address)")
    }
}

/**
 * [text] of a server for the screen: it comes from a device that is not
 * authenticated, so control characters and those that change the direction
 * of text are replaced.
 */
internal fun printable(text: String): String = text.map { if (it.isISOControl() || it.category in UNPRINTABLE) '\uFFFD' else it }.joinToString("")

private val UNPRINTABLE = setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)

/** Server names (blessh docs/protocol.md, "Names"). */
object ServerNames {
    /** Longest name: what fits the scan response of a legacy advertisement. */
    const val MAX_LEN = 29

    /** Whether [name] is a valid server name: host name rules, at most [MAX_LEN] bytes. */
    fun isValid(name: String): Boolean {
        if (name.isEmpty() || name.toByteArray().size > MAX_LEN) return false
        return name.split('.').all { label ->
            label.isNotEmpty() &&
                label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } &&
                !label.startsWith('-') &&
                !label.endsWith('-')
        }
    }

    /** Whether two names are the same server: ASCII case-insensitive, a trailing dot ignored. */
    fun same(a: String, b: String): Boolean = a.removeSuffix(".").lowercase(Locale.US) == b.removeSuffix(".").lowercase(Locale.US)
}
