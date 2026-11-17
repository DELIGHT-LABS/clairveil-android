package io.clairveil.sample.data

import android.content.Context
import org.bouncycastle.util.encoders.Base64

internal class SampleVault(context: Context) {
    private val preferences = context.getSharedPreferences("clairveil-sample-vault", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("clairveil.sample.vault.v1")

    @Synchronized fun read(name: String): ByteArray? = preferences.getString(name, null)?.let { cipher.decrypt(name, Base64.decode(it)) }

    @Synchronized fun write(name: String, bytes: ByteArray) { check(preferences.edit().putString(name, Base64.toBase64String(cipher.encrypt(name, bytes))).commit()) }

    @Synchronized fun indexKey(profile: String): ByteArray = read("index:$profile") ?: SampleCrypto.randomBytes(32).also { write("index:$profile", it) }
}
