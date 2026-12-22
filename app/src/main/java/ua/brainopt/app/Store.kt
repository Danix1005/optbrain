package ua.brainopt.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Локальні дані: облікові дані (зашифровані ключем Android Keystore), назви товарів, файли звітів. */
class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val names = context.getSharedPreferences("products", Context.MODE_PRIVATE)
    val reportsDir: File get() = File(context.cacheDir, "reports").apply { mkdirs() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
        }.generateKey()
    }

    fun saveCredentials(c: Credentials) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val body = cipher.doFinal(JSONObject().put("l", c.login).put("p", c.passwordMd5).toString().toByteArray())
        prefs.edit().putString("cred", Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)).apply()
    }

    fun credentials(): Credentials? = runCatching {
        val blob = Base64.decode(prefs.getString("cred", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12)) }
        val o = JSONObject(String(cipher.doFinal(blob, 12, blob.size - 12)))
        Credentials(o.getString("l"), o.getString("p"))
    }.getOrNull()

    fun get(key: String): String? = prefs.getString(key, null)
    fun put(key: String, value: String?) = prefs.edit().putString(key, value).apply()
    /** Повертається лише тоді, коли значення вже на диску. */
    fun putNow(vararg values: Pair<String, String?>) { prefs.edit().apply { values.forEach { (key, value) -> putString(key, value) } }.commit() }

    fun productRef(id: String): ProductRef? = names.getString(id, null)?.let {
        val a = JSONArray(it); ProductRef(id, a.optString(0), a.optString(1))
    }

    fun remember(products: List<Product>) {
        if (products.isEmpty()) return
        names.edit().apply {
            products.forEach { putString(it.id, JSONArray().put(it.code).put(it.name).toString()) }
        }.apply()
    }

    fun wipe() {
        prefs.edit().clear().apply()
        names.edit().clear().apply()
        reportsDir.deleteRecursively()
    }

    private companion object { const val ALIAS = "credentials" }
}
