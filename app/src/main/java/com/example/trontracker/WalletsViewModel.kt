package com.example.trontracker

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.net.URI

data class WalletRow(
    val wallet: Wallet,
    /** Последняя попытка обновить этот кошелёк не удалась (значения — из кэша). */
    val failed: Boolean = false,
) {
    val usdt: BigDecimal? get() = wallet.usdt?.toBigDecimalOrNull()
    val energyAvailable: Long? get() = wallet.energyAvailable
    val energyLimit: Long? get() = wallet.energyLimit
}

data class NetState(
    val checking: Boolean = false,
    val pings: List<PingResult> = emptyList(),
    val ip: IpInfo? = null,
    /** Узел, с которого в последний раз успешно получены данные. */
    val activeProvider: String? = null,
)

data class UiState(
    val rows: List<WalletRow> = emptyList(),
    val refreshing: Boolean = false,
    val net: NetState = NetState(),
    val customNodes: List<String> = emptyList(),
)

class WalletsViewModel(app: Application) : AndroidViewModel(app) {
    private val store = WalletStore(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _unlocked = MutableStateFlow(false)
    /** Состояние входа живёт здесь, чтобы поворот экрана не требовал авторизации заново. */
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()
    fun setUnlocked(value: Boolean) { _unlocked.value = value }

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Короткие сообщения для пользователя (снекбар). */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val inFlight = mutableSetOf<String>()
    private val lastAttempt = mutableMapOf<String, Long>()
    private val gate = Semaphore(3) // не больше 3 запросов одновременно

    private val loadJob: Job = viewModelScope.launch {
        val customNodes = store.customNodes.first()
        applyProviders(customNodes)
        val saved = store.wallets.first()
        _state.update { it.copy(rows = saved.map { w -> WalletRow(w) }, customNodes = customNodes) }
        startPersisting()
    }

    suspend fun awaitLoaded() = loadJob.join()

    /** Кошельки и их балансы сохраняются при каждом изменении (с задержкой, чтобы не писать часто). */
    @OptIn(FlowPreview::class)
    private fun startPersisting() {
        viewModelScope.launch {
            _state.map { s -> s.rows.map { it.wallet } }
                .distinctUntilChanged()
                .debounce(500)
                .collect { store.save(it) }
        }
    }

    /** Возвращает текст ошибки или null, если адрес можно добавить. */
    fun validate(address: String): String? = when {
        !TronAddress.isValid(address) -> "Некорректный адрес TRON"
        _state.value.rows.any { it.wallet.address == address } -> "Такой кошелёк уже добавлен"
        else -> null
    }

    fun add(address: String, comment: String) {
        _state.update { it.copy(rows = it.rows + WalletRow(Wallet(address, comment.trim()))) }
        viewModelScope.launch { refreshRows(listOf(address)) }
    }

    fun updateComment(address: String, comment: String) {
        _state.update { s ->
            s.copy(rows = s.rows.map {
                if (it.wallet.address == address) it.copy(wallet = it.wallet.copy(comment = comment.trim())) else it
            })
        }
    }

    fun delete(address: String) {
        _state.update { s -> s.copy(rows = s.rows.filterNot { it.wallet.address == address }) }
    }

    // ---------- CSV ----------

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val wallets = _state.value.rows.map { it.wallet }
            val text = Csv.write(wallets)
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!
                        .use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }.isSuccess
            }
            _events.tryEmit(if (ok) "Экспортировано кошельков: ${wallets.size}" else "Не удалось сохранить файл")
        }
    }

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)!!
                        .use { String(it.readBytes(), Charsets.UTF_8) }
                }.getOrNull()
            }
            if (text == null) {
                _events.tryEmit("Не удалось прочитать файл")
                return@launch
            }

            val known = _state.value.rows.map { it.wallet.address }.toMutableSet()
            val fresh = mutableListOf<Wallet>()
            var skipped = 0
            Csv.parse(text).forEachIndexed { index, cols ->
                val address = cols.getOrNull(0)?.trim().orEmpty()
                val comment = cols.getOrNull(1)?.trim().orEmpty()
                val isHeader = index == 0 && address.equals("address", ignoreCase = true)
                if (!isHeader) {
                    if (TronAddress.isValid(address) && known.add(address)) {
                        fresh.add(Wallet(address, comment))
                    } else {
                        skipped++
                    }
                }
            }

            if (fresh.isNotEmpty()) {
                _state.update { it.copy(rows = it.rows + fresh.map { w -> WalletRow(w) }) }
            }
            _events.tryEmit("Добавлено: ${fresh.size}, пропущено (дубли/ошибки): $skipped")
            if (fresh.isNotEmpty()) refreshRows(fresh.map { it.address })
        }
    }

    // ---------- Обновление балансов ----------

    /** Ручное обновление всех кошельков (свайп вниз). */
    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true) }
            launch { checkNetworkNow() }
            refreshRows(_state.value.rows.map { it.wallet.address })
            _state.update { it.copy(refreshing = false) }
        }
    }

    /**
     * Автообновление, построчно: обновляются только те кошельки, чьи данные старше 10 минут.
     * Кошельки с ошибкой повторяются не чаще раза в минуту.
     */
    fun refreshStale() {
        val now = System.currentTimeMillis()
        val due = _state.value.rows.filter { row ->
            val updated = row.wallet.updatedAt
            val stale = updated == null || now - updated >= REFRESH_MS
            val cooled = now - (lastAttempt[row.wallet.address] ?: 0L) >= RETRY_MS
            stale && cooled
        }.map { it.wallet.address }
        if (due.isNotEmpty()) viewModelScope.launch { refreshRows(due) }
    }

    private suspend fun refreshRows(addresses: List<String>) = coroutineScope {
        addresses
            .filter { inFlight.add(it) }
            .map { address ->
                async {
                    try {
                        gate.withPermit { fetchOne(address) }
                    } finally {
                        inFlight.remove(address)
                    }
                }
            }
            .awaitAll()
    }

    private suspend fun fetchOne(address: String) {
        lastAttempt[address] = System.currentTimeMillis()
        val result = try {
            Result.success(TronApi.fetch(address))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val now = System.currentTimeMillis()
        _state.update { s ->
            s.copy(
                rows = s.rows.map { row ->
                    if (row.wallet.address != address) row
                    else result.fold(
                        onSuccess = { f ->
                            row.copy(
                                wallet = row.wallet.copy(
                                    usdt = f.balances.usdt.toPlainString(),
                                    energyAvailable = f.balances.energyAvailable,
                                    energyLimit = f.balances.energyLimit,
                                    updatedAt = now,
                                ),
                                failed = false,
                            )
                        },
                        // Кэш остаётся, помечаем строку как устаревшую.
                        onFailure = { row.copy(failed = true) },
                    )
                },
                net = result.fold(
                    onSuccess = { f -> s.net.copy(activeProvider = f.provider) },
                    onFailure = { s.net },
                ),
            )
        }
    }

    // ---------- Связь ----------

    fun checkNetwork() {
        viewModelScope.launch { checkNetworkNow() }
    }

    private suspend fun checkNetworkNow() {
        if (_state.value.net.checking) return
        _state.update { it.copy(net = it.net.copy(checking = true)) }
        val (pings, ip) = coroutineScope {
            val p = async { TronApi.pingAll() }
            val i = async { TronApi.lookupIp() }
            p.await() to i.await()
        }
        _state.update { it.copy(net = it.net.copy(checking = false, pings = pings, ip = ip)) }
    }

    // ---------- Свои узлы ----------

    private fun applyProviders(custom: List<String>) {
        TronApi.providers = TronApi.BUILTIN + custom.map { Provider(hostOf(it), it, builtin = false) }
    }

    private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

    /** Возвращает текст ошибки или null, если узел добавлен. */
    fun addNode(input: String): String? {
        val url = input.trim().trimEnd('/')
        val host = runCatching { URI(url).host }.getOrNull()
        val known = TronApi.providers.map { it.baseUrl.trimEnd('/') }
        return when {
            !(url.startsWith("https://") || url.startsWith("http://")) || host == null ->
                "Нужен адрес вида https://узел.example"
            url in known -> "Такой узел уже есть"
            else -> {
                val nodes = _state.value.customNodes + url
                _state.update { it.copy(customNodes = nodes) }
                applyProviders(nodes)
                viewModelScope.launch { store.saveCustomNodes(nodes) }
                checkNetwork()
                null
            }
        }
    }

    fun removeNode(url: String) {
        val nodes = _state.value.customNodes - url
        _state.update { it.copy(customNodes = nodes) }
        applyProviders(nodes)
        viewModelScope.launch { store.saveCustomNodes(nodes) }
        checkNetwork()
    }

    private companion object {
        const val REFRESH_MS = 10 * 60 * 1000L
        const val RETRY_MS = 60 * 1000L
    }
}
