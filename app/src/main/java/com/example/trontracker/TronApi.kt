package com.example.trontracker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

/** Клиент открытого API TronGrid. */
object TronApi {
    private const val BASE = "https://api.trongrid.io"
    private const val USDT_CONTRACT = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    private const val USDT_DECIMALS = 6

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    data class Balances(
        val usdt: BigDecimal,
        val energyAvailable: Long,
        val energyLimit: Long,
    )

    suspend fun fetch(address: String): Balances = withContext(Dispatchers.IO) {
        val usdt = fetchUsdt(address)
        val (available, limit) = fetchEnergy(address)
        Balances(usdt, available, limit)
    }

    /** GET /v1/accounts/{address} -> data[0].trc20 = [{ "<contract>": "<raw amount>" }] */
    private fun fetchUsdt(address: String): BigDecimal {
        val request = baseRequest("$BASE/v1/accounts/$address").get().build()
        val root = json.parseToJsonElement(execute(request)).jsonObject
        val data = root["data"] as? JsonArray ?: return BigDecimal.ZERO
        val account = data.firstOrNull()?.jsonObject ?: return BigDecimal.ZERO // аккаунт не активирован
        val trc20 = account["trc20"] as? JsonArray ?: return BigDecimal.ZERO
        for (item in trc20) {
            val raw = (item as? JsonObject)?.get(USDT_CONTRACT)?.jsonPrimitive?.content
            if (raw != null) return BigDecimal(raw).movePointLeft(USDT_DECIMALS)
        }
        return BigDecimal.ZERO
    }

    /** POST /wallet/getaccountresource -> EnergyLimit, EnergyUsed. Доступно = лимит - использовано. */
    private fun fetchEnergy(address: String): Pair<Long, Long> {
        val body = """{"address":"$address","visible":true}"""
            .toRequestBody("application/json".toMediaType())
        val request = baseRequest("$BASE/wallet/getaccountresource").post(body).build()
        val root = json.parseToJsonElement(execute(request)).jsonObject
        val limit = root["EnergyLimit"]?.jsonPrimitive?.longOrNull ?: 0L
        val used = root["EnergyUsed"]?.jsonPrimitive?.longOrNull ?: 0L
        return (limit - used).coerceAtLeast(0L) to limit
    }

    private fun baseRequest(url: String): Request.Builder {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (BuildConfig.TRONGRID_API_KEY.isNotEmpty()) {
            builder.header("TRON-PRO-API-KEY", BuildConfig.TRONGRID_API_KEY)
        }
        return builder
    }

    /** Выполняет запрос; при 429 (лимит запросов) повторяет с паузой. */
    private fun execute(request: Request): String {
        for (attempt in 0 until 3) {
            val result = client.newCall(request).execute().use { response ->
                when {
                    response.code == 429 -> null
                    !response.isSuccessful -> throw IOException("HTTP ${response.code}")
                    else -> response.body?.string().orEmpty()
                }
            }
            if (result != null) return result
            Thread.sleep(1000L * (attempt + 1))
        }
        throw IOException("HTTP 429: превышен лимит запросов")
    }
}
