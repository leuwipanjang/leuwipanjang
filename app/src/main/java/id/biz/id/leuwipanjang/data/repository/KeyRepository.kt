package id.biz.id.leuwipanjang.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import id.biz.id.leuwipanjang.data.model.KeyType
import id.biz.id.leuwipanjang.data.model.SshKey
import id.biz.id.leuwipanjang.data.security.KeyGeneratorHelper
import id.biz.id.leuwipanjang.data.security.OpenSshKeys

class KeyRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("leuwipanjang_keys", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val prefKey = "ssh_key_vault"

    init {
        migrateEd25519Keys()
        // Automatically create a default Ed25519 identity key on first launch
        if (getAll().isEmpty()) {
            val defaultKey = KeyGeneratorHelper.generateKey(
                alias = "Default Ed25519 Key",
                keyType = KeyType.ED25519,
                comment = "leuwipanjang@android"
            )
            save(defaultKey)
        }
    }

    fun getAll(): List<SshKey> {
        val json = prefs.getString(prefKey, null) ?: return emptyList()
        val type = object : TypeToken<List<SshKey>>() {}.type
        return try {
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getById(id: String): SshKey? {
        return getAll().find { it.id == id }
    }

    fun save(key: SshKey) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == key.id }
        if (index >= 0) {
            list[index] = key
        } else {
            list.add(0, key)
        }
        persist(list)
    }

    fun delete(id: String) {
        val list = getAll().filterNot { it.id == id }
        persist(list)
    }

    /**
     * Ed25519 keys made by earlier versions were stored as PKCS#8, which JSch rejects
     * ("invalid privatekey"). Rewrite them in OpenSSH format: same key pair, so servers
     * that already trust the public key keep working.
     */
    private fun migrateEd25519Keys() {
        val list = getAll()
        var changed = false
        val migrated = list.map { key ->
            val ed = OpenSshKeys.pkcs8Ed25519(key.privateKey) ?: return@map key
            changed = true
            val comment = key.publicKey.trim().split(Regex("\\s+")).getOrNull(2) ?: "leuwipanjang@android"
            key.copy(privateKey = OpenSshKeys.ed25519PrivatePem(ed, comment))
        }
        if (changed) persist(migrated)
    }

    private fun persist(list: List<SshKey>) {
        val json = gson.toJson(list)
        prefs.edit().putString(prefKey, json).apply()
    }
}
