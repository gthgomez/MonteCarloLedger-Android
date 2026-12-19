package com.montecarlo.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.montecarlo.ledger.GlassTokens
import com.montecarlo.ledger.DashboardConfig
import com.montecarlo.ledger.DashboardWidget
import com.montecarlo.ledger.MainViewModel
import com.montecarlo.ledger.util.DollarParseResult
import com.montecarlo.ledger.util.centsToDisplay
import com.montecarlo.ledger.util.centsToDollarInputString
import com.montecarlo.ledger.util.parseDollars
import com.workspace.design.ConfirmDeleteDialog
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onDismiss: () -> Unit,
    onImportCsv: () -> Unit,
    onImportBills: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onBackupEncrypted: () -> Unit,
    onRestoreEncrypted: () -> Unit,
    onShowReminders: () -> Unit,
    onShowAppLock: () -> Unit,
    onShowPrivacy: () -> Unit = {},
    onShowCloudVault: () -> Unit = {},
    onEraseAllData: () -> Unit = {},
    onShowTransactionRules: () -> Unit = {},
    appLockPreferences: com.montecarlo.ledger.data.AppLockPreferences,
    viewModel: MainViewModel,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accounts by viewModel.allAccounts.collectAsState()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Settings", color = GlassTokens.TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = GlassTokens.TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                modifier = Modifier.hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = colorScheme.surfaceContainerLow.copy(alpha = 0.54f),
                        tint = HazeTint(Color.Transparent),
                        blurRadius = 24.dp,
                    )
                )
            )
        },
        floatingActionButton = {
            var showAddAssetDialog by remember { mutableStateOf(false) }
            FloatingActionButton(
                onClick = { showAddAssetDialog = true },
                containerColor = GlassTokens.CyanBright,
                contentColor = Color.White
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add Asset")
            }

            if (showAddAssetDialog) {
                var name by remember { mutableStateOf("") }
                var balance by remember { mutableStateOf("") }
                var type by remember { mutableStateOf("Stock") }
                var addAssetError by remember { mutableStateOf("") }
                val types = listOf("Cash", "Stock", "Crypto", "Property", "Other")

                AlertDialog(
                    onDismissRequest = { showAddAssetDialog = false },
                    title = { Text("Add Asset", color = GlassTokens.TextPrimary) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text("Asset Name") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = balance,
                                onValueChange = { balance = it; addAssetError = "" },
                                label = { Text("Current Balance ($)") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (addAssetError.isNotBlank()) {
                                Text(addAssetError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Type", style = MaterialTheme.typography.labelSmall)
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                types.forEach { t ->
                                    FilterChip(
                                        selected = type == t,
                                        onClick = { type = t },
                                        label = { Text(t) }
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                when (val parsed = parseDollars(balance)) {
                                    is DollarParseResult.Valid -> {
                                        viewModel.addAsset(name, type, parsed.cents)
                                        showAddAssetDialog = false
                                    }
                                    else -> addAssetError = "Enter a valid balance amount."
                                }
                            },
                            enabled = name.isNotBlank() && balance.isNotBlank()
                        ) {
                            Text("Add")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showAddAssetDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }
        }
    ) { padding ->
        val uiState by viewModel.uiState.collectAsState()
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                val target = uiState.planningReserveCents
                var draft by remember(target) { mutableStateOf(target?.let { centsToDollarInputString(it) }.orEmpty()) }
                var saving by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                val cents = (parseDollars(draft) as? DollarParseResult.Valid)?.cents?.takeIf { it >= 0L }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Protect a cash reserve", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Keep this much above zero after bills. Your balance stays unchanged. " +
                            "A positive reserve uses the 90-day simulation. Set it on each device.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Reserve in dollars") },
                        singleLine = true,
                        enabled = !saving,
                        isError = cents == null,
                        supportingText = {
                            Text(error ?: when {
                                target == null -> "Saved reserve unavailable. Enter a new amount."
                                cents == null -> "Enter zero or a positive dollar amount."
                                else -> "Saved reserve ${centsToDisplay(target)}"
                            })
                        },
                    )
                    Button(
                        enabled = !saving && cents != null && cents != target,
                        onClick = {
                            if (cents != null) {
                                saving = true
                                viewModel.setPlanningReserve(cents) { result ->
                                    saving = false
                                    if (result.isFailure) error = "Reserve not saved. Try again."
                                }
                            }
                        },
                    ) { Text(if (saving) "Saving…" else "Save reserve") }
                }
            }
            item {
                Text(
                    "Data Management",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }

            item {
                SettingsCard(
                    title = "Import Transactions",
                    description = "Load spending data from a CSV file.",
                    icon = Icons.Default.FileUpload,
                    onClick = onImportCsv
                )
            }

            item {
                SettingsCard(
                    title = "Categorization Rules",
                    description = "Manage merchant auto-categorization keywords.",
                    icon = Icons.Default.Star,
                    onClick = onShowTransactionRules
                )
            }

            item {
                SettingsCard(
                    title = "Import Bills",
                    description = "Load recurring bills from a CSV file.",
                    icon = Icons.Default.FileUpload,
                    onClick = onImportBills
                )
            }

            item {
                SettingsCard(
                    title = "Encrypted Backup",
                    description = "Export your data as a password-protected local file.",
                    icon = Icons.Default.CloudUpload,
                    onClick = onBackupEncrypted
                )
            }

            item {
                SettingsCard(
                    title = "Restore encrypted backup",
                    description = "Restore from a password-protected local backup file.",
                    icon = Icons.Default.CloudDownload,
                    onClick = onRestoreEncrypted
                )
            }

            item {
                SettingsCard(
                    title = "Standard Export",
                    description = "Plaintext JSON backup (unencrypted).",
                    icon = Icons.Default.FileUpload,
                    onClick = onBackup
                )
            }

            item {
                SettingsCard(
                    title = "Restore Backup",
                    description = "Restore data from a previously saved JSON file.",
                    icon = Icons.Default.Restore,
                    onClick = onRestore
                )
            }

            item {
                Text(
                    "Security & Privacy",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }

            item {
                SettingsCard(
                    title = "App Lock",
                    description = if (appLockPreferences.enabled) {
                        "PIN lock is enabled for this device."
                    } else {
                        "Require a local PIN before opening the ledger."
                    },
                    icon = Icons.Default.Lock,
                    onClick = onShowAppLock
                )
            }

            item {
                SettingsCard(
                    title = "Encrypted cloud sync",
                    description = "Optional vault sync with the Web/Python protocol. You choose when to upload.",
                    icon = Icons.Default.CloudUpload,
                    onClick = onShowCloudVault,
                )
            }

            item {
                SettingsCard(
                    title = "Privacy policy",
                    description = "Offline-first by default; optional encrypted cloud sync only when you initiate it.",
                    icon = Icons.Default.PrivacyTip,
                    onClick = onShowPrivacy
                )
            }

            item {
                var showEraseConfirm by remember { mutableStateOf(false) }
                SettingsCard(
                    title = "Erase local ledger",
                    description = "Remove the ledger and App Lock from this device. Vault settings stay.",
                    icon = Icons.Default.DeleteForever,
                    onClick = { showEraseConfirm = true },
                    actionLabel = "Erase",
                    actionColor = GlassTokens.ErrorRed,
                )
                if (showEraseConfirm) {
                    ConfirmDeleteDialog(
                        title = "Erase local ledger?",
                        message = "This permanently removes the ledger, App Lock and reminder settings from this device. " +
                                "Saved exports, vault settings and the remote copy stay. " +
                                "Pushing later can replace the remote copy with an empty ledger. Back up first.",
                        onConfirm = {
                            onEraseAllData()
                            showEraseConfirm = false
                        },
                        onDismiss = { showEraseConfirm = false },
                    )
                }
            }

            item {
                Text(
                    "App Preferences",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }

            item {
                SettingsCard(
                    title = "Reminders",
                    description = "Configure bill alerts and weekly check-ins.",
                    icon = Icons.Default.Notifications,
                    onClick = onShowReminders
                )
            }

            item {
                Text(
                    "Customize Dashboard",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }

            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    tint = GlassTint.Neutral,
                    surfaceStyle = GlassSurfaceStyle.Standard,
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(8.dp)
                    ) {
                        val widgetLabel = mapOf(
                            DashboardWidget.ActionCenter to "Action Center",
                            DashboardWidget.ReviewInbox to "Review Inbox",
                            DashboardWidget.MoneyBuckets to "Money Buckets",
                            DashboardWidget.TrustLayer to "Trust Signals",
                            DashboardWidget.Balance to "Balance Card",
                            DashboardWidget.Monitoring to "Monitoring Status",
                            DashboardWidget.NetWorth to "Net Worth",
                            DashboardWidget.Goal to "Savings Goals",
                            DashboardWidget.PlanAhead to "Plan Ahead",
                            DashboardWidget.MonteCarlo to "3-Month Estimate"
                        )
                        DashboardWidget.values().forEach { widget ->
                            val readableName = widgetLabel[widget] ?: widget.name
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(readableName, color = GlassTokens.TextPrimary)
                                Switch(
                                    checked = uiState.dashboardConfig.visibleWidgets.contains(widget),
                                    onCheckedChange = { isChecked ->
                                        val newWidgets = if (isChecked) {
                                            uiState.dashboardConfig.visibleWidgets + widget
                                        } else {
                                            uiState.dashboardConfig.visibleWidgets - widget
                                        }
                                        viewModel.updateDashboardConfig(DashboardConfig(newWidgets))
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    "Bank Accounts",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }

            item {
                AccountsSection(
                    accounts = accounts,
                    onAdd = { name, type, cents ->
                        viewModel.upsertAccount(
                            com.montecarlo.ledger.data.AccountEntity(
                                name = name,
                                type = type,
                                balanceCents = cents,
                                isDefault = accounts.none { it.isDefault },
                                lastUpdated = java.time.LocalDate.now().toString(),
                            )
                        )
                    },
                    onUpdateBalance = { account, cents ->
                        if (account.isDefault) viewModel.setBankBalance(cents)
                        else viewModel.upsertAccount(account.copy(balanceCents = cents, lastUpdated = java.time.LocalDate.now().toString()))
                    },
                    onDelete = { account -> viewModel.deleteAccount(account) },
                    onSetDefault = { account -> viewModel.setDefaultAccount(account.id) },
                )
            }

            item {
                Text(
                    "Net Worth Assets",
                    style = MaterialTheme.typography.labelLarge,
                    color = GlassTokens.TextSecondary,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }

            if (uiState.assets.isEmpty()) {
                item {
                    Text(
                        "No assets tracked yet. Add your stocks, property, or crypto to see your total net worth.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = GlassTokens.TextDim,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }

            items(uiState.assets) { asset ->
                AssetItemCard(
                    asset = asset,
                    onDelete = { viewModel.deleteAsset(asset) }
                )
            }

        }
    }
}

@Composable
private fun AssetItemCard(
    asset: com.montecarlo.ledger.data.AssetEntity,
    onDelete: () -> Unit
) {
    var showDeleteDialog by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        tint = GlassTint.Neutral,
        surfaceStyle = GlassSurfaceStyle.Quiet,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = MaterialTheme.shapes.small,
                color = GlassTokens.PositiveGreen.copy(alpha = 0.12f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.AccountBalanceWallet,
                        contentDescription = null,
                        tint = GlassTokens.PositiveGreen,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(asset.name, style = MaterialTheme.typography.titleSmall, color = GlassTokens.TextPrimary)
                Text(
                    "${centsToDisplay(asset.balanceCents)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassTokens.TextSecondary
                )
            }
            IconButton(onClick = { showDeleteDialog = true }) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = GlassTokens.ErrorRed)
            }
        }
    }

    if (showDeleteDialog) {
        ConfirmDeleteDialog(
            title = "Delete this asset?",
            message = "Remove \"${asset.name}\" from your net worth tracking? This cannot be undone.",
            onConfirm = {
                onDelete()
                showDeleteDialog = false
            },
            onDismiss = { showDeleteDialog = false }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    actionLabel: String = "Open",
    actionColor: Color = GlassTokens.CyanBright,
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        tint = GlassTint.Neutral,
        surfaceStyle = GlassSurfaceStyle.Standard,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                modifier = Modifier.size(48.dp),
                shape = MaterialTheme.shapes.medium,
                color = GlassTokens.CyanBright.copy(alpha = 0.12f),
                border = androidx.compose.foundation.BorderStroke(1.dp, GlassTokens.CyanBright.copy(alpha = 0.24f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = GlassTokens.CyanBright, modifier = Modifier.size(24.dp))
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = GlassTokens.TextPrimary)
                Text(description, style = MaterialTheme.typography.bodySmall, color = GlassTokens.TextSecondary)
            }

            TextButton(onClick = onClick) {
                Text(actionLabel, color = actionColor)
            }
        }
    }
}

@Composable
private fun AccountsSection(
    accounts: List<com.montecarlo.ledger.data.AccountEntity>,
    onAdd: (name: String, type: String, balanceCents: Long) -> Unit,
    onUpdateBalance: (account: com.montecarlo.ledger.data.AccountEntity, cents: Long) -> Unit,
    onDelete: (com.montecarlo.ledger.data.AccountEntity) -> Unit,
    onSetDefault: (com.montecarlo.ledger.data.AccountEntity) -> Unit,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<com.montecarlo.ledger.data.AccountEntity?>(null) }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        tint = GlassTint.Neutral,
        surfaceStyle = GlassSurfaceStyle.Standard,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(8.dp)) {
            if (accounts.isEmpty()) {
                Text(
                    "No accounts yet. Add your checking or savings accounts to track balances.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = GlassTokens.TextDim
                )
            }
            accounts.forEach { account ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                account.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = GlassTokens.TextPrimary
                            )
                            if (account.isDefault) {
                                Icon(
                                    Icons.Default.Star,
                                    contentDescription = "Default account",
                                    tint = GlassTokens.CyanBright,
                                    modifier = Modifier.padding(start = 4.dp).size(16.dp)
                                )
                            }
                        }
                        Text(
                            "${account.type.replaceFirstChar { it.uppercase() }} • ${centsToDisplay(account.balanceCents)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = GlassTokens.TextSecondary
                        )
                    }
                    TextButton(onClick = { editing = account }) { Text("Edit") }
                    if (!account.isDefault) {
                        IconButton(onClick = { onDelete(account) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = GlassTokens.ErrorRed)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { showAddDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = GlassTokens.CyanBright)
                    Text("Add account", color = GlassTokens.CyanBright)
                }
            }
        }
    }

    if (showAddDialog) {
        AccountEditDialog(
            title = "Add account",
            initial = null,
            onConfirm = { name, type, cents ->
                onAdd(name, type, cents)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false }
        )
    }

    editing?.let { account ->
        AccountEditDialog(
            title = "Edit ${account.name}",
            initial = account,
            allowDelete = !account.isDefault,
            isDefault = account.isDefault,
            onConfirm = { _, _, cents ->
                onUpdateBalance(account, cents)
                editing = null
            },
            onDismiss = { editing = null },
            onSetDefault = {
                onSetDefault(account)
                editing = null
            },
            onDelete = {
                onDelete(account)
                editing = null
            },
        )
    }
}

@Composable
private fun AccountEditDialog(
    title: String,
    initial: com.montecarlo.ledger.data.AccountEntity?,
    onConfirm: (name: String, type: String, balanceCents: Long) -> Unit,
    onDismiss: () -> Unit,
    allowDelete: Boolean = true,
    isDefault: Boolean = false,
    onSetDefault: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var balance by remember { mutableStateOf(initial?.let { com.montecarlo.ledger.util.centsToDollarInputString(it.balanceCents) } ?: "") }
    var type by remember { mutableStateOf(initial?.type?.replaceFirstChar { it.uppercase() } ?: "Checking") }
    var error by remember { mutableStateOf("") }
    val types = listOf("Checking", "Savings", "Credit", "Cash")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = GlassTokens.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = "" },
                    label = { Text("Account name") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = balance,
                    onValueChange = { balance = it; error = "" },
                    label = { Text(if (isDefault) "Balance ($) — syncing also updates your forecast" else "Balance ($)") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text("Type", style = MaterialTheme.typography.labelSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    types.forEach { t ->
                        FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val parsed = parseDollars(balance)
                    when {
                        name.isBlank() -> error = "Account name is required."
                        parsed !is DollarParseResult.Valid -> error = "Enter a valid starting balance."
                        else -> {
                            onConfirm(name.trim(), type, parsed.cents)
                        }
                    }
                },
                enabled = name.isNotBlank() && balance.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (initial != null && allowDelete) {
                    TextButton(onClick = onDelete) { Text("Delete", color = GlassTokens.ErrorRed) }
                } else if (initial != null && !isDefault) {
                    TextButton(onClick = onSetDefault) { Text("Make default") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}