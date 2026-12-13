package com.example.trontracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            ) {
                TrackerScreen()
            }
        }
    }
}

private val ColAddress = 0.30f
private val ColUsdt = 0.22f
private val ColEnergy = 0.28f
private val ColComment = 0.20f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerScreen(vm: WalletsViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WalletRow?>(null) }

    Scaffold(
        bottomBar = {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Button(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("Добавить кошелёк", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            HeaderRow()
            HorizontalDivider()
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = vm::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (state.rows.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Кошельков пока нет.\nНажмите «Добавить кошелёк».",
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(state.rows, key = { it.wallet.address }) { row ->
                            WalletRowItem(row, onClick = { editing = row })
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddDialog(
            validate = vm::validate,
            onDismiss = { showAdd = false },
            onConfirm = { address, comment ->
                vm.add(address, comment)
                showAdd = false
            },
        )
    }

    editing?.let { row ->
        EditDialog(
            row = row,
            onDismiss = { editing = null },
            onSave = { comment ->
                vm.updateComment(row.wallet.address, comment)
                editing = null
            },
            onDelete = {
                vm.delete(row.wallet.address)
                editing = null
            },
        )
    }
}

@Composable
private fun HeaderRow() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeaderCell("Адрес", ColAddress)
        HeaderCell("USDT", ColUsdt, TextAlign.End)
        HeaderCell("Энергия", ColEnergy, TextAlign.End)
        HeaderCell("Коммент", ColComment)
    }
}

@Composable
private fun RowScope.HeaderCell(text: String, weight: Float, align: TextAlign = TextAlign.Start) {
    Text(
        text,
        modifier = Modifier.weight(weight).padding(horizontal = 4.dp),
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        textAlign = align,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WalletRowItem(row: WalletRow, onClick: () -> Unit) {
    val address = row.wallet.address
    val error = MaterialTheme.colorScheme.error

    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${address.take(5)}…${address.takeLast(4)}",
            modifier = Modifier.weight(ColAddress).padding(horizontal = 4.dp),
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
        )

        Text(
            text = when {
                row.usdt != null -> formatUsdt(row.usdt)
                row.failed -> "ошибка"
                else -> "…"
            },
            modifier = Modifier.weight(ColUsdt).padding(horizontal = 4.dp),
            textAlign = TextAlign.End,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (row.failed) error else Color.Unspecified,
        )

        Column(
            Modifier.weight(ColEnergy).padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (row.energyAvailable != null && row.energyLimit != null) {
                Text(formatInt(row.energyAvailable), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    "из ${formatInt(row.energyLimit)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    if (row.failed) "ошибка" else "…",
                    fontSize = 13.sp,
                    color = if (row.failed) error else Color.Unspecified,
                )
            }
        }

        Text(
            row.wallet.comment.ifBlank { "—" },
            modifier = Modifier.weight(ColComment).padding(horizontal = 4.dp),
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AddDialog(
    validate: (String) -> String?,
    onDismiss: () -> Unit,
    onConfirm: (address: String, comment: String) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый кошелёк") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.trim(); error = null },
                    label = { Text("Адрес TRON (T…)") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it },
                    label = { Text("Комментарий") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val problem = validate(address)
                if (problem == null) onConfirm(address, comment) else error = problem
            }) { Text("Добавить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun EditDialog(
    row: WalletRow,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var comment by remember { mutableStateOf(row.wallet.comment) }
    var confirmDelete by remember { mutableStateOf(false) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить кошелёк?") },
            text = { Text(row.wallet.address, fontFamily = FontFamily.Monospace, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Кошелёк") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(row.wallet.address, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it },
                    label = { Text("Комментарий") },
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Удалить кошелёк", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(comment) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

private fun formatUsdt(value: BigDecimal): String {
    val format = NumberFormat.getInstance(Locale.getDefault()).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }
    return format.format(value)
}

private fun formatInt(value: Long): String =
    NumberFormat.getInstance(Locale.getDefault()).format(value)
