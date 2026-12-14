package com.example.trontracker

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal

data class WalletRow(
    val wallet: Wallet,
    val usdt: BigDecimal? = null,
    val energyAvailable: Long? = null,
    val energyLimit: Long? = null,
    val failed: Boolean = false,
)

data class UiState(
    val rows: List<WalletRow> = emptyList(),
    val refreshing: Boolean = false,
    /** Время последнего успешного обновления (мс), null — ещё не обновлялось. */
    val lastUpdated: Long? = null,
)

class WalletsViewModel(app: Application) : AndroidViewModel(app) {
    private val store = WalletStore(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Короткие сообщения для пользователя (снекбар). */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            val saved = store.wallets.first()
            _state.update { it.copy(rows = saved.map { wallet -> WalletRow(wallet) }) }
            refresh()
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
        persist()
        refresh()
    }

    fun updateComment(address: String, comment: String) {
        _state.update { s ->
            s.copy(rows = s.rows.map {
                if (it.wallet.address == address) it.copy(wallet = it.wallet.copy(comment = comment.trim())) else it
            })
        }
        persist()
    }

    fun delete(address: String) {
        _state.update { s -> s.copy(rows = s.rows.filterNot { it.wallet.address == address }) }
        persist()
    }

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
                persist()
                refresh()
            }
            _events.tryEmit("Добавлено: ${fresh.size}, пропущено (дубли/ошибки): $skipped")
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(refreshing = true) }
            val addresses = _state.value.rows.map { it.wallet.address }
            var anySuccess = false
            for ((index, address) in addresses.withIndex()) {
                // Без API-ключа у TronGrid жёсткий лимит запросов — запрашиваем по очереди.
                if (index > 0) delay(350)
                val result = try {
                    Result.success(TronApi.fetch(address))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (result.isSuccess) anySuccess = true
                _state.update { s ->
                    s.copy(rows = s.rows.map { row ->
                        if (row.wallet.address != address) row
                        else result.fold(
                            onSuccess = {
                                row.copy(
                                    usdt = it.usdt,
                                    energyAvailable = it.energyAvailable,
                                    energyLimit = it.energyLimit,
                                    failed = false,
                                )
                            },
                            onFailure = { row.copy(failed = true) },
                        )
                    })
                }
            }
            _state.update {
                it.copy(
                    refreshing = false,
                    lastUpdated = if (anySuccess) System.currentTimeMillis() else it.lastUpdated,
                )
            }
        }
    }

    private fun persist() {
        val list = _state.value.rows.map { it.wallet }
        viewModelScope.launch { store.save(list) }
    }
}
