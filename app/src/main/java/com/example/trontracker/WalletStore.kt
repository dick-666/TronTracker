package com.example.trontracker

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class Wallet(val address: String, val comment: String = "")

private val Context.dataStore by preferencesDataStore(name = "wallets")

/** Локальное хранилище списка кошельков (адрес + комментарий). Балансы не сохраняются. */
class WalletStore(private val context: Context) {
    private val key = stringPreferencesKey("wallets_json")
    private val serializer = ListSerializer(Wallet.serializer())

    val wallets: Flow<List<Wallet>> = context.dataStore.data.map { prefs ->
        prefs[key]
            ?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }
            ?: emptyList()
    }

    suspend fun save(list: List<Wallet>) {
        context.dataStore.edit { it[key] = Json.encodeToString(serializer, list) }
    }
}
