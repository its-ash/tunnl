package com.itsash.tunnl

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One imported .ovpn profile. The profile text is in `files/profiles/<id>.ovpn`. */
data class Profile(
    val id: String,
    val name: String,
    val server: String,
    val port: String,
    val proto: String,
    val autologin: Boolean,
    val userlocked: String,
    val staticChallenge: String,
    val staticEcho: Boolean,
    val keyPassword: Boolean,
    val username: String,
    val savedPassword: Boolean,
    val added: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("server", server).put("port", port).put("proto", proto)
        .put("autologin", autologin).put("userlocked", userlocked).put("staticChallenge", staticChallenge)
        .put("staticEcho", staticEcho).put("keyPassword", keyPassword).put("username", username)
        .put("savedPassword", savedPassword).put("added", added)

    fun toMap(): Map<String, Any> = mapOf(
        "id" to id, "name" to name, "server" to server, "port" to port, "proto" to proto,
        "autologin" to autologin, "userlocked" to userlocked, "staticChallenge" to staticChallenge,
        "staticEcho" to staticEcho, "keyPassword" to keyPassword, "username" to username,
        "savedPassword" to savedPassword, "added" to added,
    )

    companion object {
        fun from(o: JSONObject) = Profile(
            id = o.getString("id"), name = o.optString("name"), server = o.optString("server"),
            port = o.optString("port"), proto = o.optString("proto"), autologin = o.optBoolean("autologin"),
            userlocked = o.optString("userlocked"), staticChallenge = o.optString("staticChallenge"),
            staticEcho = o.optBoolean("staticEcho"), keyPassword = o.optBoolean("keyPassword"),
            username = o.optString("username"), savedPassword = o.optBoolean("savedPassword"),
            added = o.optLong("added"),
        )
    }
}

/** Split tunnel mode: every app, only [Settings.apps], or every app except them. */
enum class RouteMode { ALL, ONLY, EXCEPT }

data class Settings(
    val mode: RouteMode,
    val apps: Set<String>,
    val allowLan: Boolean,
    val proto: String, // "" = profile, "udp", "tcp"
    val legacy: Boolean,
) {
    fun toMap(): Map<String, Any> = mapOf(
        "mode" to mode.name.lowercase(), "apps" to apps.sorted(), "allowLan" to allowLan,
        "proto" to proto, "legacy" to legacy,
    )
}

/**
 * Profiles, settings and secrets. Prefs file `tunnl`; passwords are AES-GCM encrypted with a
 * key that never leaves the Android key store.
 */
class Store(context: Context) {
    private val ctx = context.applicationContext
    private val prefs: SharedPreferences = ctx.getSharedPreferences("tunnl", Context.MODE_PRIVATE)
    private val dir = File(ctx.filesDir, "profiles").apply { mkdirs() }

    // ---- profiles ----

    fun profiles(): List<Profile> = runCatching {
        val a = JSONArray(prefs.getString("profiles", "[]"))
        List(a.length()) { Profile.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun profile(id: String): Profile? = profiles().firstOrNull { it.id == id }

    fun content(id: String): String? = File(dir, "$id.ovpn").takeIf { it.isFile }?.readText()

    private fun saveList(list: List<Profile>) {
        prefs.edit().putString("profiles", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    /** Parses and stores a profile. Throws [IllegalArgumentException] with the core's message if it is invalid. */
    fun import(raw: String, fallbackName: String): Profile {
        require(raw.length <= MAX_PROFILE) { "This file is too large to be an OpenVPN profile." }
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        val missing = ProfileFiles.missingFiles(text)
        require(missing.isEmpty()) {
            "This profile needs other files: ${missing.joinToString(", ")}. Open the .zip from your VPN provider (it has the profile and these files), or a profile with the certificates inside it."
        }
        val e = Engine.eval(text)
        if (e["error"] == "1") throw IllegalArgumentException(e["message"].orEmpty().ifBlank { "This is not a valid OpenVPN profile." })
        if (e["externalPki"] == "1") throw IllegalArgumentException("This profile has no client certificate and key inside it. Export it again with the certificate and key inline.")
        val host = e["remoteHost"].orEmpty()
        val name = fallbackName.removeSuffix(".ovpn").removeSuffix(".conf").trim()
            .ifBlank { e["friendlyName"].orEmpty() }.ifBlank { e["profileName"].orEmpty() }.ifBlank { host }.ifBlank { "VPN" }
        val p = Profile(
            id = UUID.randomUUID().toString(), name = name, server = host, port = e["remotePort"].orEmpty(),
            proto = e["remoteProto"].orEmpty(), autologin = e["autologin"] == "1",
            userlocked = e["userlockedUsername"].orEmpty(), staticChallenge = e["staticChallenge"].orEmpty(),
            staticEcho = e["staticChallengeEcho"] == "1", keyPassword = e["privateKeyPasswordRequired"] == "1",
            username = e["userlockedUsername"].orEmpty(), savedPassword = false, added = System.currentTimeMillis(),
        )
        File(dir, "${p.id}.ovpn").writeText(text)
        saveList(profiles() + p)
        if (lastId() == null) setLast(p.id)
        return p
    }

    fun rename(id: String, name: String) {
        val n = name.trim().take(60).ifBlank { return }
        saveList(profiles().map { if (it.id == id) it.copy(name = n) else it })
    }

    fun delete(id: String) {
        File(dir, "$id.ovpn").delete()
        prefs.edit().remove("pw_$id").remove("kp_$id").apply()
        saveList(profiles().filterNot { it.id == id })
        if (lastId() == id) prefs.edit().putString("last", profiles().firstOrNull()?.id).apply()
    }

    /** Saves the username; saves the password only if [save], else forgets it. */
    fun setCredentials(id: String, username: String, password: String?, save: Boolean) {
        val e = prefs.edit()
        if (save && password != null) e.putString("pw_$id", Secrets.encrypt(password))
        if (!save) e.remove("pw_$id")
        e.apply()
        saveList(profiles().map {
            if (it.id == id) it.copy(username = username.trim(), savedPassword = save && (password != null || it.savedPassword)) else it
        })
    }

    fun password(id: String): String? = prefs.getString("pw_$id", null)?.let { Secrets.decrypt(it) }

    fun setKeyPassword(id: String, password: String?) {
        prefs.edit().apply { if (password == null) remove("kp_$id") else putString("kp_$id", Secrets.encrypt(password)) }.apply()
    }

    fun keyPassword(id: String): String? = prefs.getString("kp_$id", null)?.let { Secrets.decrypt(it) }

    fun lastId(): String? = prefs.getString("last", null)?.takeIf { id -> profiles().any { it.id == id } }
    fun setLast(id: String) = prefs.edit().putString("last", id).apply()

    // ---- settings ----

    fun settings() = Settings(
        mode = runCatching { RouteMode.valueOf(prefs.getString("mode", "ALL")!!.uppercase()) }.getOrDefault(RouteMode.ALL),
        apps = prefs.getStringSet("apps", emptySet())!!.toSet(),
        allowLan = prefs.getBoolean("allowLan", false),
        proto = prefs.getString("proto", "")!!,
        legacy = prefs.getBoolean("legacy", false),
    )

    fun updateSettings(m: Map<*, *>) {
        val e = prefs.edit()
        (m["mode"] as? String)?.let { e.putString("mode", it.uppercase()) }
        (m["apps"] as? List<*>)?.let { l -> e.putStringSet("apps", l.filterIsInstance<String>().toSet()) }
        (m["allowLan"] as? Boolean)?.let { e.putBoolean("allowLan", it) }
        (m["proto"] as? String)?.let { if (it in listOf("", "udp", "tcp")) e.putString("proto", it) }
        (m["legacy"] as? Boolean)?.let { e.putBoolean("legacy", it) }
        e.apply()
    }

    companion object {
        const val MAX_PROFILE = 512 * 1024
    }
}

/** AES-256-GCM with a non-exportable Android key store key. */
object Secrets {
    private const val ALIAS = "tunnl_secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = runCatching {
        val b = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrNull()
}
