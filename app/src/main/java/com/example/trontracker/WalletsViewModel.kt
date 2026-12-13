package com.example.trontracker

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
)

class WalletsViewModel(app: Application) : AndroidViewModel(app) {
    private val store = WalletStore(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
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

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(refreshing = true) }
            val addresses = _state.value.rows.map { it.wallet.address }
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
            _state.update { it.copy(refreshing = false) }
        }
    }

    private fun persist() {
        val list = _state.value.rows.map { it.wallet }
        viewModelScope.launch { store.save(list) }
    }
}
