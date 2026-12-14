package com.example.trontracker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Узел с HTTP API, совместимым с полным узлом TRON (/wallet/...). */
data class Provider(val name: String, val baseUrl: String, val builtin: Boolean = true) {
    val host: String get() = runCatching { URI(baseUrl).host }.getOrNull() ?: baseUrl
    val port: Int
        get() {
            val explicit = runCatching { URI(baseUrl).port }.getOrDefault(-1)
            return if (explicit > 0) explicit else if (baseUrl.startsWith("http://")) 80 else 443
        }
}

data class PingResult(val provider: Provider, val ms: Long?, val lost: Int, val error: String?)

data class IpInfo(val ip: String, val countryCode: String?, val isp: String?)

/**
 * Клиент TRON. Используются только методы полного узла (/wallet/triggerconstantcontract и
 * /wallet/getaccountresource), поэтому подходит любой узел: TronGrid, TronStack, PublicNode,
 * платные (Chainstack, GetBlock, Ankr) или свой.
 */
object TronApi {
    private const val USDT_CONTRACT = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    private const val USDT_DECIMALS = 6
    private const val PENALTY_MS = 120_000L

    val BUILTIN = listOf(
        Provider("TronGrid", "https://api.trongrid.io"),
        Provider("TronStack", "https://api.tronstack.io"),
        Provider("PublicNode", "https://tron-rpc.publicnode.com"),
    )

    @Volatile
    var providers: List<Provider> = BUILTIN

    @Volatile
    private var lastGood: String? = null
    private val failedAt = ConcurrentHashMap<String, Long>()

    // Длинные таймауты: за файрволом соединения устанавливаются медленно.
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    private val ipClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    data class Balances(val usdt: BigDecimal, val energyAvailable: Long, val energyLimit: Long)
    data class Fetched(val balances: Balances, val provider: String)

    /** Пробует узлы по очереди: сначала последний удачный, недавно упавшие — в конце. */
    suspend fun fetch(address: String): Fetched {
        var last: Exception? = null
        for (p in ordered()) {
            try {
                val balances = fetchFrom(p, address)
                lastGood = p.baseUrl
                failedAt.remove(p.baseUrl)
                return Fetched(balances, p.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedAt[p.baseUrl] = System.currentTimeMillis()
                last = e
            }
        }
        throw last ?: IOException("Нет доступных узлов")
    }

    private fun ordered(): List<Provider> {
        val now = System.currentTimeMillis()
        return providers.sortedWith(
            compareBy<Provider>(
                { if (now - (failedAt[it.baseUrl] ?: 0L) < PENALTY_MS) 1 else 0 },
                { if (it.baseUrl == lastGood) 0 else 1 },
            )
        )
    }

    private suspend fun fetchFrom(p: Provider, address: String): Balances = coroutineScope {
        val usdt = async(Dispatchers.IO) { fetchUsdt(p, address) }
        val energy = async(Dispatchers.IO) { fetchEnergy(p, address) }
        val (available, limit) = energy.await()
        Balances(usdt.await(), available, limit)
    }

    /** balanceOf(address) контракта USDT через /wallet/triggerconstantcontract. */
    private fun fetchUsdt(p: Provider, address: String): BigDecimal {
        val owner = TronAddress.toHex20(address) ?: throw IOException("Некорректный адрес")
        val body = buildJsonObject {
            put("owner_address", address)
            put("contract_address", USDT_CONTRACT)
            put("function_selector", "balanceOf(address)")
            put("parameter", "0".repeat(24) + owner)
            put("visible", true)
        }.toString()
        val root = post(p, "/wallet/triggerconstantcontract", body)
        val hex = root["constant_result"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
            ?: throw IOException("Узел не вернул баланс")
        val raw = if (hex.isEmpty()) BigInteger.ZERO else BigInteger(hex, 16)
        return BigDecimal(raw).movePointLeft(USDT_DECIMALS)
    }

    /** /wallet/getaccountresource -> EnergyLimit, EnergyUsed. Доступно = лимит - использовано. */
    private fun fetchEnergy(p: Provider, address: String): Pair<Long, Long> {
        val body = buildJsonObject {
            put("address", address)
            put("visible", true)
        }.toString()
        val root = post(p, "/wallet/getaccountresource", body)
        val limit = root["EnergyLimit"]?.jsonPrimitive?.longOrNull ?: 0L
        val used = root["EnergyUsed"]?.jsonPrimitive?.longOrNull ?: 0L
        return (limit - used).coerceAtLeast(0L) to limit
    }

    private fun post(p: Provider, path: String, body: String): JsonObject {
        val builder = Request.Builder()
            .url(p.baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .post(body.toRequestBody(jsonType))
        if (p.baseUrl.contains("trongrid.io") && BuildConfig.TRONGRID_API_KEY.isNotEmpty()) {
            builder.header("TRON-PRO-API-KEY", BuildConfig.TRONGRID_API_KEY)
        }
        val request = builder.build()

        for (attempt in 0..1) {
            val text = client.newCall(request).execute().use { response ->
                when {
                    response.code == 429 -> null // лимит запросов: одна пауза и повтор
                    !response.isSuccessful -> throw IOException("HTTP ${response.code}")
                    else -> response.body?.string().orEmpty()
                }
            }
            if (text != null) {
                val obj = json.parseToJsonElement(text).jsonObject
                if (obj["Error"] != null) throw IOException(obj["Error"]?.jsonPrimitive?.contentOrNull ?: "Ошибка узла")
                return obj
            }
            if (attempt == 0) Thread.sleep(1500)
        }
        throw IOException("HTTP 429")
    }

    // ---------- Диагностика связи ----------

    suspend fun pingAll(): List<PingResult> = coroutineScope {
        providers.map { p -> async { ping(p) } }.awaitAll()
    }

    /** TCP-пинг: 3 попытки подключения к host:port, среднее время. Отдельно ловит сбой DNS. */
    suspend fun ping(p: Provider): PingResult = withContext(Dispatchers.IO) {
        val address = try {
            InetAddress.getByName(p.host)
        } catch (e: UnknownHostException) {
            return@withContext PingResult(p, null, 3, "DNS")
        }
        val samples = mutableListOf<Long>()
        var lastError = "таймаут"
        repeat(3) {
            val start = System.nanoTime()
            try {
                Socket().use { it.connect(InetSocketAddress(address, p.port), 4000) }
                samples.add((System.nanoTime() - start) / 1_000_000)
            } catch (e: SocketTimeoutException) {
                lastError = "таймаут"
            } catch (e: IOException) {
                lastError = "отказ"
            }
        }
        if (samples.isEmpty()) PingResult(p, null, 3, lastError)
        else PingResult(p, samples.average().toLong(), 3 - samples.size, null)
    }

    // ---------- Внешний IP и страна ----------

    private val ipSources = listOf(
        "https://api.ip.sb/geoip",
        "https://ipwho.is/",
        "https://ipinfo.io/json",
    )

    suspend fun lookupIp(): IpInfo? = withContext(Dispatchers.IO) {
        for (url in ipSources) {
            try {
                val request = Request.Builder().url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                val text = ipClient.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    r.body?.string().orEmpty()
                }
                parseIp(text)?.let { return@withContext it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // пробуем следующий источник
            }
        }
        null
    }

    private fun parseIp(text: String): IpInfo? {
        val o = json.parseToJsonElement(text).jsonObject
        val ip = o["ip"]?.jsonPrimitive?.contentOrNull ?: return null
        val code = o["country_code"]?.jsonPrimitive?.contentOrNull
            ?: o["country"]?.jsonPrimitive?.contentOrNull?.takeIf { it.length == 2 }
        val isp = o["isp"]?.jsonPrimitive?.contentOrNull
            ?: o["org"]?.jsonPrimitive?.contentOrNull
            ?: (o["connection"] as? JsonObject)?.get("isp")?.jsonPrimitive?.contentOrNull
        return IpInfo(ip, code, isp)
    }
}
