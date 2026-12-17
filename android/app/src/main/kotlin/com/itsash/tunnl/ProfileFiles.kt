package com.itsash.tunnl

import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * Turns opened files into importable profile texts.
 * - `.ovpn` / `.conf` text: returned as is.
 * - `.zip` bundles from VPN providers: every `.ovpn` / `.conf` inside, with the files they refer
 *   to (`ca ca.crt`, `tls-auth ta.key 1`, `pkcs12 client.p12`, ...) copied inline.
 */
object ProfileFiles {
    data class Item(val name: String, val content: String)

    private const val MAX_ZIP = 8 * 1024 * 1024
    private const val MAX_ENTRIES = 2000

    /** Directives whose argument is a file the profile needs. */
    private val FILE_DIRECTIVES = setOf("ca", "cert", "key", "extra-certs", "tls-auth", "tls-crypt", "tls-crypt-v2", "dh", "pkcs12", "secret", "crl-verify", "http-proxy-user-pass")
    private val BINARY = setOf("pkcs12")

    fun read(name: String, bytes: ByteArray): List<Item> {
        if (isZip(bytes) || name.endsWith(".zip", ignoreCase = true)) return readZip(bytes)
        require(!bytes.take(4096).contains(0.toByte())) { "This is not a VPN profile. Open a .ovpn, .conf or .zip file." }
        return listOf(Item(name, String(bytes)))
    }

    private fun isZip(b: ByteArray) = b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2].toInt() == 3 && b[3].toInt() == 4

    private fun readZip(bytes: ByteArray): List<Item> {
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || e.name.contains("__MACOSX") || e.name.substringAfterLast('/').startsWith(".")) continue
                require(files.size < MAX_ENTRIES) { "This archive has too many files." }
                val data = z.readBytes()
                total += data.size
                require(total <= MAX_ZIP) { "This archive is too large." }
                files[e.name.replace('\\', '/').trimStart('/')] = data
            }
        }
        val profiles = files.keys.filter { it.endsWith(".ovpn", true) || it.endsWith(".conf", true) }
        require(profiles.isNotEmpty()) { "No .ovpn or .conf profile found in this archive." }
        return profiles.map { path ->
            Item(path.substringAfterLast('/'), inline(String(files.getValue(path)), path.substringBeforeLast('/', ""), files))
        }
    }

    /** Copies referenced files into `<directive>` blocks. Unknown references are left as they are. */
    fun inline(text: String, dir: String, files: Map<String, ByteArray>): String {
        fun find(ref: String): ByteArray? {
            val r = ref.trim('"', '\'').replace('\\', '/')
            val base = r.substringAfterLast('/')
            return files[if (dir.isEmpty()) r else "$dir/$r"] ?: files[r]
                ?: files.entries.firstOrNull { it.key.substringAfterLast('/').equals(base, true) }?.value
        }
        val out = StringBuilder()
        text.replace("\r\n", "\n").lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            val d = parts.firstOrNull()?.lowercase().orEmpty()
            val ref = parts.getOrNull(1)
            val data = if (d in FILE_DIRECTIVES && ref != null && ref != "[inline]") find(ref) else null
            when {
                data == null -> out.append(line).append('\n')
                d == "http-proxy-user-pass" -> out.append("<http-proxy-user-pass>\n").append(String(data).trimEnd()).append("\n</http-proxy-user-pass>\n")
                else -> {
                    val body = if (d in BINARY) Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(data) else String(data).trimEnd()
                    out.append('<').append(d).append(">\n").append(body).append("\n</").append(d).append(">\n")
                    // "tls-auth ta.key 1": keep the direction.
                    if (d == "tls-auth" || d == "secret") parts.getOrNull(2)?.let { out.append("key-direction ").append(it).append('\n') }
                }
            }
        }
        return out.toString()
    }

    /** File names the profile still refers to (not inline), e.g. `ca.crt`. */
    fun missingFiles(text: String): List<String> {
        val inlineTags = Regex("<([a-z0-9-]+)>").findAll(text).map { it.groupValues[1] }.toSet()
        return text.lineSequence().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            val d = parts.firstOrNull()?.lowercase() ?: return@mapNotNull null
            val ref = parts.getOrNull(1) ?: return@mapNotNull null
            if (d in FILE_DIRECTIVES && d !in inlineTags && ref != "[inline]" && !line.trimStart().startsWith("#")) ref.trim('"') else null
        }.distinct().toList()
    }
}
