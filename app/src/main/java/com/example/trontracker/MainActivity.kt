package com.example.trontracker

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val vm: WalletsViewModel by viewModels()

    private var unlocked by mutableStateOf(false)
    private var authenticating = false
    private var skipRelock = false
    private var lastStop = 0L

    private lateinit var prompt: BiometricPrompt
    private lateinit var promptInfo: BiometricPrompt.PromptInfo

    private val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let { vm.exportTo(it) } }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importFrom(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    unlocked = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Отмена или ошибка: остаёмся на экране блокировки, там есть кнопка повтора.
                    authenticating = false
                }
            },
        )
        promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Tron Tracker")
            .setSubtitle("Подтвердите вход")
            .setAllowedAuthenticators(authenticators)
            .build()

        setContent {
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            ) {
                if (unlocked) {
                    TrackerScreen(
                        onExport = {
                            skipRelock = true
                            exportLauncher.launch("tron-wallets.csv")
                        },
                        onImport = {
                            skipRelock = true
                            importLauncher.launch(arrayOf("*/*"))
                        },
                    )
                } else {
                    LockScreen(onUnlock = ::authenticate)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Возврат в приложение после паузы дольше LOCK_AFTER_MS требует повторного входа.
        if (unlocked && !skipRelock && SystemClock.elapsedRealtime() - lastStop > LOCK_AFTER_MS) {
            unlocked = false
        }
        skipRelock = false
        if (!unlocked) authenticate()
    }

    override fun onStop() {
        super.onStop()
        lastStop = SystemClock.elapsedRealtime()
    }

    private fun authenticate() {
        if (authenticating) return
        when (BiometricManager.from(this).canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> {
                authenticating = true
                prompt.authenticate(promptInfo)
            }
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                // На телефоне нет ни биометрии, ни PIN/пароля — защитить нечем.
                Toast.makeText(this, "Блокировка экрана не настроена, вход без защиты", Toast.LENGTH_LONG).show()
                unlocked = true
            }
            else -> Toast.makeText(this, "Проверка личности недоступна на этом устройстве", Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val LOCK_AFTER_MS = 30_000L
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Tron Tracker", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                "Приложение заблокировано",
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onUnlock) { Text("Разблокировать") }
        }
    }
}

// Колонки без заголовков: адрес | USDT | энергия (доступно / лимит) | комментарий
private const val ColAddress = 0.24f
private const val ColUsdt = 0.22f
private const val ColEnergy = 0.32f
private const val ColComment = 0.22f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerScreen(
    onExport: () -> Unit,
    onImport: () -> Unit,
    vm: WalletsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WalletRow?>(null) }
    var actionsFor by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.events.collect { snackbar.showSnackbar(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tron Tracker") },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Text("⋮", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Экспорт в CSV") },
                                onClick = { menuOpen = false; onExport() },
                            )
                            DropdownMenuItem(
                                text = { Text("Импорт из CSV") },
                                onClick = { menuOpen = false; onImport() },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = { TotalsBar(state.rows, state.lastUpdated) },
        floatingActionButton = {
            SmallFloatingActionButton(onClick = { showAdd = true }, shape = CircleShape) {
                Icon(Icons.Default.Add, contentDescription = "Добавить кошелёк")
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (state.rows.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Кошельков пока нет.\nНажмите «+», чтобы добавить.",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    // Запас снизу, чтобы кнопка «+» не закрывала последнюю строку.
                    contentPadding = PaddingValues(bottom = 72.dp),
                ) {
                    items(state.rows, key = { it.wallet.address }) { row ->
                        WalletRowItem(
                            row,
                            onClick = { editing = row },
                            onLongClick = { actionsFor = row.wallet.address },
                        )
                        HorizontalDivider()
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

    actionsFor?.let { address ->
        ActionsDialog(address = address, onDismiss = { actionsFor = null })
    }
}

@Composable
private fun TotalsBar(rows: List<WalletRow>, lastUpdated: Long?) {
    val usdt = rows.mapNotNull { it.usdt }.fold(BigDecimal.ZERO) { a, b -> a.add(b) }
    val available = rows.mapNotNull { it.energyAvailable }.sum()
    val limit = rows.mapNotNull { it.energyLimit }.sum()
    val updated = lastUpdated?.let { formatTime(it) } ?: "—"

    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${formatNumber(usdt)} USDT", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    "${formatNumber(available)} / ${formatNumber(limit)}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }
            Text(
                "Обновлено: $updated",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WalletRowItem(row: WalletRow, onClick: () -> Unit, onLongClick: () -> Unit) {
    val address = row.wallet.address
    val error = MaterialTheme.colorScheme.error

    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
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
                row.usdt != null -> formatNumber(row.usdt)
                row.failed -> "ошибка"
                else -> "…"
            },
            modifier = Modifier.weight(ColUsdt).padding(horizontal = 4.dp),
            textAlign = TextAlign.End,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (row.usdt == null && row.failed) error else Color.Unspecified,
        )

        Text(
            text = when {
                row.energyAvailable != null && row.energyLimit != null ->
                    "${formatNumber(row.energyAvailable)} / ${formatNumber(row.energyLimit)}"
                row.failed -> "ошибка"
                else -> "…"
            },
            modifier = Modifier.weight(ColEnergy).padding(horizontal = 4.dp),
            textAlign = TextAlign.End,
            fontSize = 13.sp,
            color = if (row.energyAvailable == null && row.failed) error else Color.Unspecified,
        )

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
private fun ActionsDialog(address: String, onDismiss: () -> Unit) {
    val context = LocalContext.current

    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Нет приложения для открытия ссылки", Toast.LENGTH_SHORT).show()
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("${address.take(5)}…${address.takeLast(4)}", fontFamily = FontFamily.Monospace)
        },
        text = {
            Column {
                ActionItem("Кошелёк в Tronscan") { open("https://tronscan.org/#/address/$address") }
                ActionItem("История переводов (Tronscan)") {
                    open("https://tronscan.org/#/address/$address/transfers")
                }
                ActionItem("Открыть в OKLink") { open("https://www.oklink.com/trx/address/$address") }
                ActionItem("Копировать адрес") {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("TRON address", address))
                    Toast.makeText(context, "Адрес скопирован", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ActionItem(label: String, onClick: () -> Unit) {
    Text(
        label,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        fontSize = 16.sp,
    )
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

/** Целое число без десятичных; разделитель тысяч — неразрывный пробел (число не рвётся на строки). */
private fun formatNumber(value: BigDecimal): String {
    val symbols = DecimalFormatSymbols(Locale.US).apply { groupingSeparator = ' ' }
    val format = DecimalFormat("#,##0", symbols).apply { roundingMode = RoundingMode.HALF_UP }
    return format.format(value)
}

private fun formatNumber(value: Long): String = formatNumber(BigDecimal.valueOf(value))

private fun formatTime(millis: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date(millis))
