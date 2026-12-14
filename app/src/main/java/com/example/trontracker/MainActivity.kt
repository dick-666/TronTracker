package com.example.trontracker

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val vm: WalletsViewModel by viewModels()

    private var authenticating = false

    private lateinit var prompt: BiometricPrompt
    private lateinit var promptInfo: BiometricPrompt.PromptInfo

    private val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** Приложение блокируется только когда гаснет экран телефона. */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            vm.setUnlocked(false)
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let { vm.exportTo(it) } }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importFrom(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    vm.setUnlocked(true)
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
                val unlocked by vm.unlocked.collectAsStateWithLifecycle()
                if (unlocked) {
                    TrackerScreen(
                        onExport = { exportLauncher.launch("tron-wallets.csv") },
                        onImport = { importLauncher.launch(arrayOf("*/*")) },
                    )
                } else {
                    LockScreen(onUnlock = ::authenticate)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!vm.unlocked.value) authenticate()
    }

    override fun onDestroy() {
        unregisterReceiver(screenOffReceiver)
        super.onDestroy()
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
                vm.setUnlocked(true)
            }
            else -> Toast.makeText(this, "Проверка личности недоступна на этом устройстве", Toast.LENGTH_LONG).show()
        }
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

private val Green = Color(0xFF2E9E5B)
private val Amber = Color(0xFFC77700)
private val Red = Color(0xFFD64545)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerScreen(
    onExport: () -> Unit,
    onImport: () -> Unit,
    vm: WalletsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var showNet by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WalletRow?>(null) }
    var actionsFor by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.events.collect { snackbar.showSnackbar(it) }
    }

    // Пока приложение на экране: раз в минуту проверяем связь и обновляем «протухшие» (старше 10 минут) строки.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        vm.awaitLoaded()
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.checkNetwork()
                vm.refreshStale()
                delay(60_000)
            }
        }
    }

    Scaffold(
        topBar = {
            StatusBar(
                net = state.net,
                onStatusClick = { showNet = true },
                onExport = onExport,
                onImport = onImport,
            )
        },
        bottomBar = { TotalsBar(state.rows) },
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

    if (showNet) {
        NetDialog(
            net = state.net,
            onRecheck = vm::checkNetwork,
            onAddNode = vm::addNode,
            onRemoveNode = vm::removeNode,
            onDismiss = { showNet = false },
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

/** Тонкая строка сверху: статус связи, TCP-пинг до узла, внешний IP и страна, меню. */
@Composable
private fun StatusBar(
    net: NetState,
    onStatusClick: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    val reachable = net.pings.filter { it.ms != null }
    val active = net.pings.firstOrNull { it.provider.name == net.activeProvider && it.ms != null }
        ?: reachable.minByOrNull { it.ms ?: Long.MAX_VALUE }
    val activeMs = active?.ms

    val dotColor = when {
        net.pings.isEmpty() -> Color.Gray
        reachable.isEmpty() -> Red
        (activeMs ?: Long.MAX_VALUE) > 1500 -> Amber
        else -> Green
    }
    val statusText = when {
        net.pings.isEmpty() -> "проверка…"
        reachable.isEmpty() -> "нет связи с узлами"
        else -> "${active?.provider?.name ?: "—"} ${activeMs ?: 0} мс"
    }
    val ipText = net.ip?.let { "${flagEmoji(it.countryCode)} ${it.ip}".trim() } ?: "IP —"

    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clickable(onClick = onStatusClick).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(dotColor, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(statusText, fontSize = 12.sp, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(
                ipText,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Text("⋮", fontSize = 20.sp, fontWeight = FontWeight.Bold)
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
    }
}

@Composable
private fun NetDialog(
    net: NetState,
    onRecheck: () -> Unit,
    onAddNode: (String) -> String?,
    onRemoveNode: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newNode by remember { mutableStateOf("") }
    var nodeError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Соединение") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val ip = net.ip
                if (ip != null) {
                    Text("IP: ${ip.ip}", fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                    val country = ip.countryCode?.let {
                        "${flagEmoji(it)} ${Locale("", it).getDisplayCountry(Locale.getDefault())} ($it)".trim()
                    } ?: "—"
                    Text("Страна: $country", fontSize = 14.sp)
                    ip.isp?.let { Text("Провайдер: $it", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    Text("IP и страна не определены", fontSize = 14.sp)
                }

                Text(
                    "Узлы (TCP-пинг, 3 попытки)",
                    modifier = Modifier.padding(top = 10.dp),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
                if (net.pings.isEmpty()) {
                    Text(if (net.checking) "Проверяю…" else "Нет данных", fontSize = 13.sp)
                }
                net.pings.forEach { ping ->
                    val isActive = ping.provider.name == net.activeProvider
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(8.dp).background(
                                when {
                                    ping.ms == null -> Red
                                    ping.ms > 1500 || ping.lost > 0 -> Amber
                                    else -> Green
                                },
                                CircleShape,
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                ping.provider.name + if (isActive) "  ← данные отсюда" else "",
                                fontSize = 14.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                            )
                            Text(
                                when {
                                    ping.ms != null ->
                                        "${ping.ms} мс" + if (ping.lost > 0) ", потери ${ping.lost}/3" else ""
                                    ping.error == "DNS" -> "DNS не резолвится (похоже на блокировку)"
                                    else -> ping.error ?: "недоступен"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!ping.provider.builtin) {
                            TextButton(onClick = { onRemoveNode(ping.provider.baseUrl) }) { Text("✕") }
                        }
                    }
                }

                OutlinedTextField(
                    value = newNode,
                    onValueChange = { newNode = it; nodeError = null },
                    label = { Text("Свой узел: https://…") },
                    singleLine = true,
                    isError = nodeError != null,
                    supportingText = nodeError?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
                TextButton(onClick = {
                    val problem = onAddNode(newNode)
                    if (problem == null) newNode = "" else nodeError = problem
                }) { Text("Добавить узел") }
            }
        },
        confirmButton = {
            TextButton(onClick = onRecheck, enabled = !net.checking) {
                Text(if (net.checking) "Проверяю…" else "Проверить")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun TotalsBar(rows: List<WalletRow>) {
    val usdt = rows.mapNotNull { it.usdt }.fold(BigDecimal.ZERO) { a, b -> a.add(b) }
    val available = rows.mapNotNull { it.energyAvailable }.sum()
    val limit = rows.mapNotNull { it.energyLimit }.sum()
    val lastUpdated = rows.mapNotNull { it.wallet.updatedAt }.maxOrNull()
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
    val usdt = row.usdt
    val available = row.energyAvailable
    val limit = row.energyLimit
    val error = MaterialTheme.colorScheme.error
    // Значение из кэша, а последнее обновление не удалось — подсвечиваем янтарным.
    val staleColor = if (row.failed) Amber else Color.Unspecified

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
                usdt != null -> formatNumber(usdt)
                row.failed -> "ошибка"
                else -> "…"
            },
            modifier = Modifier.weight(ColUsdt).padding(horizontal = 4.dp),
            textAlign = TextAlign.End,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (usdt == null && row.failed) error else staleColor,
        )

        Text(
            text = when {
                available != null && limit != null -> "${formatNumber(available)} / ${formatNumber(limit)}"
                row.failed -> "ошибка"
                else -> "…"
            },
            modifier = Modifier.weight(ColEnergy).padding(horizontal = 4.dp),
            textAlign = TextAlign.End,
            fontSize = 13.sp,
            color = if (available == null && row.failed) error else staleColor,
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

/** Флаг страны из двухбуквенного кода (CN -> 🇨🇳). */
private fun flagEmoji(code: String?): String {
    val up = code?.uppercase(Locale.US) ?: return ""
    if (up.length != 2 || !up.all { it in 'A'..'Z' }) return ""
    return String(Character.toChars(0x1F1E6 + (up[0] - 'A'))) +
        String(Character.toChars(0x1F1E6 + (up[1] - 'A')))
}
