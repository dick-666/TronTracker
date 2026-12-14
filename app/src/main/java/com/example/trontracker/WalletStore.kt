package com.example.trontracker

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Кошелёк. Последние полученные балансы хранятся вместе с ним, чтобы после перезапуска
 * приложение показывало старые значения, а не нули, пока идёт обновление.
 */
@Serializable
data class Wallet(
    val address: String,
    val comment: String = "",
    val usdt: String? = null,
    val energyAvailable: Long? = null,
    val energyLimit: Long? = null,
    val updatedAt: Long? = null,
)

private val Context.dataStore by preferencesDataStore(name = "wallets")

/** Локальное хранилище: список кошельков (с кэшем балансов) и свои узлы API. */
class WalletStore(private val context: Context) {
    private val walletsKey = stringPreferencesKey("wallets_json")
    private val nodesKey = stringPreferencesKey("custom_nodes_json")
    private val walletsSerializer = ListSerializer(Wallet.serializer())
    private val nodesSerializer = ListSerializer(String.serializer())

    val wallets: Flow<List<Wallet>> = context.dataStore.data.map { prefs ->
        prefs[walletsKey]
            ?.let { runCatching { Json.decodeFromString(walletsSerializer, it) }.getOrNull() }
            ?: emptyList()
    }

    val customNodes: Flow<List<String>> = context.dataStore.data.map { prefs ->
        prefs[nodesKey]
            ?.let { runCatching { Json.decodeFromString(nodesSerializer, it) }.getOrNull() }
            ?: emptyList()
    }

    suspend fun save(list: List<Wallet>) {
        context.dataStore.edit { it[walletsKey] = Json.encodeToString(walletsSerializer, list) }
    }

    suspend fun saveCustomNodes(list: List<String>) {
        context.dataStore.edit { it[nodesKey] = Json.encodeToString(nodesSerializer, list) }
    }
}
