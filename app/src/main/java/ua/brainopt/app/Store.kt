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

    private fun savedKey() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    /** Замінює попередній ключ: зашифроване ним уже не прочитати. */
    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        )
    }.generateKey()

    /** Повертає false, якщо зберегти не вдалося: тоді після перезапуску доведеться ввійти ще раз. */
    fun saveCredentials(c: Credentials): Boolean {
        fun encrypted(key: SecretKey): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            val body = cipher.doFinal(JSONObject().put("l", c.login).put("p", c.passwordMd5).toString().toByteArray())
            return Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
        }
        // Зіпсований ключ сам не відновиться, і без нового увійти не вдалося б, доки не стерти дані додатка.
        val blob = runCatching { encrypted(savedKey() ?: newKey()) }.recoverCatching { encrypted(newKey()) }.getOrNull()
        prefs.edit().putString("cred", blob).apply()
        return blob != null
    }

    /** Вхід збережено, хоч прочитати його може й не вдатися. */
    val hasCredentials get() = prefs.contains("cred")

    /** Сховище ключів Android інколи збоїть на мить, тому пробуємо двічі. */
    fun credentials(): Credentials? {
        val blob = prefs.getString("cred", null) ?: return null
        return runCatching { decrypted(blob) }.recoverCatching { Thread.sleep(200); decrypted(blob) }.getOrNull()
    }

    private fun decrypted(text: String): Credentials {
        val blob = Base64.decode(text, Base64.NO_WRAP)
        // Нового ключа тут не створюємо: він замінив би наявний, якого сховище не віддало лише на мить.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, savedKey() ?: error("Ключа немає"), GCMParameterSpec(128, blob, 0, 12)) }
        val o = JSONObject(String(cipher.doFinal(blob, 12, blob.size - 12)))
        return Credentials(o.getString("l"), o.getString("p"))
    }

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

    /** keep: які записи лишити. */
    fun wipe(keep: Set<String> = emptySet()) {
        prefs.edit().apply { (prefs.all.keys - keep).forEach(::remove) }.apply()
        names.edit().clear().apply()
        reportsDir.deleteRecursively()
    }

    private companion object { const val ALIAS = "credentials" }
}
