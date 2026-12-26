package de.pandale.den.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import de.pandale.den.android.R
import org.connectbot.terminal.Terminal

@Composable
fun DenScreen(viewModel: DenViewModel, onConnect: () -> Unit = viewModel::connect) {
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val dismissLabel = stringResource(R.string.error_dismiss)

    LaunchedEffect(state.errorText) {
        val message = state.errorText
        if (message != null) {
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = dismissLabel,
                withDismissAction = true,
            )
            viewModel.dismissError()
        }
    }
    val connectErrorMessage = state.connectError?.let {
        stringResource(R.string.attached_error, it)
    }
    LaunchedEffect(connectErrorMessage) {
        if (connectErrorMessage != null) {
            snackbarHostState.showSnackbar(
                message = connectErrorMessage,
                actionLabel = dismissLabel,
                withDismissAction = true,
            )
            viewModel.dismissConnectError()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = {
            SnackbarHost(
                snackbarHostState,
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime.union(WindowInsets.navigationBars),
                ),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    ) { innerPadding ->
        val keyboardController = LocalSoftwareKeyboardController.current
        LaunchedEffect(state.page) {
            if (state.page != DenPage.ATTACHED) {
                keyboardController?.hide()
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            val pageModifier = if (state.page == DenPage.ATTACHED) {
                Modifier
            } else {
                Modifier.padding(innerPadding)
            }
            when (state.page) {
                DenPage.CONNECT -> ConnectPage(state, viewModel, pageModifier, onConnect)
                DenPage.WORKSPACES -> WorkspacesPage(state, viewModel, pageModifier)
                DenPage.ATTACHED -> AttachedPage(state, viewModel, pageModifier)
                DenPage.TAB_OVERVIEW -> TabOverviewPage(state, viewModel, pageModifier)
                DenPage.SETTINGS -> SettingsPage(state, viewModel, pageModifier)
                DenPage.INFO -> InfoPage(viewModel, pageModifier)
            }
            if (state.reloading) {
                ReloadingNotice(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBars),
                )
            }
        }
    }
}

@Composable
private fun ReloadingNotice(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
            )
            Text(
                text = stringResource(R.string.reloading_notice),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ConnectPage(
    state: DenUiState,
    viewModel: DenViewModel,
    modifier: Modifier,
    onConnect: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.connect_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::openInfo, enabled = !state.busy) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = stringResource(R.string.info_title),
                )
            }
            IconButton(onClick = viewModel::openSettings, enabled = !state.busy) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.settings_title),
                )
            }
        }
        if (state.knownHosts.isNotEmpty()) {
            Text(
                text = stringResource(R.string.known_hosts_title),
                style = MaterialTheme.typography.titleMedium,
            )
            state.knownHosts.forEach { entry ->
                KnownHostRow(
                    entry = entry,
                    enabled = !state.busy,
                    onSelect = { viewModel.selectKnownHost(entry) },
                    onDelete = { viewModel.deleteKnownHost(entry) },
                )
            }
            HorizontalDivider()
        }
        Text(
            text = stringResource(R.string.connect_handoff_notice),
            style = MaterialTheme.typography.bodySmall,
        )
        if (state.closeRequestedWorkspace != null) {
            Text(text = stringResource(R.string.close_requested_notice, state.closeRequestedWorkspace))
        }
        OutlinedTextField(
            value = state.form.host,
            onValueChange = viewModel::onHostChange,
            label = { Text(stringResource(R.string.connect_host)) },
            singleLine = true,
            enabled = !state.busy,
            isError = state.form.errors.containsKey(ConnectField.HOST),
            supportingText = { FieldErrorText(state.form.errors, ConnectField.HOST) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.form.port,
            onValueChange = viewModel::onPortChange,
            label = { Text(stringResource(R.string.connect_port)) },
            singleLine = true,
            enabled = !state.busy,
            isError = state.form.errors.containsKey(ConnectField.PORT),
            supportingText = { FieldErrorText(state.form.errors, ConnectField.PORT) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.form.username,
            onValueChange = viewModel::onUsernameChange,
            label = { Text(stringResource(R.string.connect_username)) },
            singleLine = true,
            enabled = !state.busy,
            isError = state.form.errors.containsKey(ConnectField.USERNAME),
            supportingText = { FieldErrorText(state.form.errors, ConnectField.USERNAME) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConnectAuthMethod.entries.forEach { method ->
                FilterChip(
                    selected = state.form.authMethod == method,
                    onClick = { viewModel.onAuthMethodChange(method) },
                    label = { Text(stringResource(method.labelRes())) },
                    enabled = !state.busy,
                )
            }
        }
        when (state.form.authMethod) {
            ConnectAuthMethod.PRIVATE_KEY -> {
                SensitiveTextField(
                    value = state.form.privateKey,
                    onValueChange = viewModel::onPrivateKeyChange,
                    label = stringResource(R.string.connect_private_key),
                    inputId = R.id.connect_private_key_input,
                    multiline = true,
                    enabled = !state.busy,
                    isError = state.form.errors.containsKey(ConnectField.PRIVATE_KEY),
                    supportingText = { FieldErrorText(state.form.errors, ConnectField.PRIVATE_KEY) },
                    modifier = Modifier.fillMaxWidth(),
                )
                SensitiveTextField(
                    value = state.form.passphrase,
                    onValueChange = viewModel::onPassphraseChange,
                    label = stringResource(R.string.connect_passphrase),
                    inputId = R.id.connect_passphrase_input,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ConnectAuthMethod.PASSWORD -> {
                SensitiveTextField(
                    value = state.form.password,
                    onValueChange = viewModel::onPasswordChange,
                    label = stringResource(R.string.connect_password),
                    inputId = R.id.connect_password_input,
                    enabled = !state.busy,
                    isError = state.form.errors.containsKey(ConnectField.PASSWORD),
                    supportingText = { FieldErrorText(state.form.errors, ConnectField.PASSWORD) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ConnectAuthMethod.KEYGUARD -> {
                val entry = state.form.keyguardEntry
                if (entry != null) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.description.ifEmpty { entry.keyId },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildString {
                                            append(entry.publicKeyType)
                                            if (entry.providerLabel.isNotEmpty()) {
                                                append(" via ").append(entry.providerLabel)
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                OutlinedButton(
                                    onClick = viewModel::clearKeyguardKey,
                                    enabled = !state.busy,
                                ) {
                                    Text(stringResource(R.string.keyguard_change_key))
                                }
                            }
                            SelectionContainer {
                                Text(
                                    text = viewModel.keyguardPublicKeyLine(entry),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = viewModel::copyKeyguardPublicKey,
                                    enabled = !state.busy,
                                ) {
                                    Text(stringResource(R.string.keyguard_copy_key))
                                }
                                OutlinedButton(
                                    onClick = viewModel::copySshInstallCommand,
                                    enabled = !state.busy && state.form.host.isNotBlank(),
                                ) {
                                    Text(stringResource(R.string.keyguard_copy_install_command))
                                }
                            }
                        }
                    }
                } else {
                    Button(
                        onClick = viewModel::selectKeyguardKey,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.keyguard_select_key))
                    }
                }
                if (state.form.errors.containsKey(ConnectField.KEYGUARD_KEY)) {
                    FieldErrorText(state.form.errors, ConnectField.KEYGUARD_KEY)
                }
            }
        }
        if (state.sshKeyProviders.isNotEmpty()) {
            SshProviderChoiceDialog(state, viewModel)
        }
        OutlinedTextField(
            value = state.form.hostKey,
            onValueChange = viewModel::onHostKeyChange,
            label = { Text(stringResource(R.string.connect_host_key)) },
            singleLine = true,
            enabled = !state.busy,
            isError = state.form.errors.containsKey(ConnectField.HOST_KEY),
            supportingText = { FieldErrorText(state.form.errors, ConnectField.HOST_KEY) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.form.authMethod == ConnectAuthMethod.PASSWORD) {
            Text(
                text = stringResource(R.string.connect_host_key_help),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Button(onClick = onConnect, enabled = !state.busy) {
            Text(stringResource(R.string.connect_button))
        }
        if (state.busy) {
            Text(stringResource(R.string.busy))
        }
        Spacer(modifier = Modifier.height(16.dp))
        val prompt = state.hostKeyPrompt
        if (prompt != null) {
            AlertDialog(
                onDismissRequest = viewModel::cancelHostKeyAcknowledgment,
                title = { Text(stringResource(R.string.host_key_prompt_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.host_key_prompt_endpoint, prompt.host, prompt.port))
                        Text(stringResource(R.string.host_key_prompt_type, prompt.keyType))
                        Text(
                            text = stringResource(R.string.host_key_prompt_fingerprint, prompt.fingerprint),
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(stringResource(R.string.host_key_prompt_notice))
                    }
                },
                confirmButton = {
                    Button(
                        onClick = viewModel::acknowledgeHostKey,
                        enabled = !state.busy,
                    ) {
                        Text(stringResource(R.string.host_key_acknowledge))
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = viewModel::cancelHostKeyAcknowledgment,
                        enabled = !state.busy,
                    ) {
                        Text(stringResource(R.string.host_key_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun SshProviderChoiceDialog(state: DenUiState, viewModel: DenViewModel) {
    AlertDialog(
        onDismissRequest = viewModel::cancelProviderChoice,
        title = { Text(stringResource(R.string.ssh_provider_choose_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.ssh_provider_choose_body),
                    style = MaterialTheme.typography.bodySmall,
                )
                state.sshKeyProviders.forEach { provider ->
                    OutlinedButton(
                        onClick = { viewModel.onSshProviderChosen(provider.packageName) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Text(provider.label)
                            Text(
                                text = provider.packageName,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = viewModel::cancelProviderChoice) {
                Text(stringResource(R.string.host_key_cancel))
            }
        },
    )
}

@Composable
private fun InfoPage(viewModel: DenViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val info = remember(context) { AppInfoProvider.load(context) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.info_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = viewModel::closeInfo) {
                Text(stringResource(R.string.settings_back))
            }
        }
        Text(text = stringResource(R.string.info_app_section), style = MaterialTheme.typography.titleMedium)
        InfoRow(stringResource(R.string.info_app_name), info.appName)
        InfoRow(stringResource(R.string.info_version), info.versionName)
        InfoRow(stringResource(R.string.info_version_code), info.versionCode.toString())
        InfoRow(stringResource(R.string.info_package), info.packageName)
        InfoRow(
            stringResource(R.string.info_build_type),
            if (info.isDebug) stringResource(R.string.info_build_debug) else stringResource(R.string.info_build_release),
        )
        HorizontalDivider()
        Text(text = stringResource(R.string.info_license_section), style = MaterialTheme.typography.titleMedium)
        Text(
            text = stringResource(R.string.info_license_app),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = stringResource(R.string.info_license_third_party),
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider()
        Text(text = stringResource(R.string.info_links_section), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(
            onClick = { viewModel.onLinkTapped("https://github.com/pandalec/den-android") },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.info_repo_link))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        SelectionContainer {
            Text(text = value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SettingsPage(state: DenUiState, viewModel: DenViewModel, modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = viewModel::closeSettings) {
                Text(stringResource(R.string.settings_back))
            }
        }
        SettingsChoiceRow(
            title = stringResource(R.string.theme_title),
            options = DenTheme.entries,
            selected = state.theme,
            enabled = !state.busy,
            onSelect = viewModel::onThemeChange,
            optionTestTag = { "app-theme-${it.name.lowercase()}" },
            label = { stringResource(it.labelRes()) },
        )
        SettingsChoiceRow(
            title = stringResource(R.string.terminal_theme_title),
            options = TerminalTheme.settingEntries,
            selected = state.terminalTheme,
            enabled = !state.busy && state.terminalThemeMode == TerminalThemeMode.CUSTOM,
            onSelect = viewModel::onTerminalThemeChange,
            optionTestTag = { "terminal-theme-${it.name.lowercase()}" },
            label = { stringResource(it.labelRes()) },
        )
        SettingsChoiceRow(
            title = stringResource(R.string.terminal_theme_mode_title),
            options = TerminalThemeMode.entries,
            selected = state.terminalThemeMode,
            enabled = !state.busy,
            onSelect = viewModel::onTerminalThemeModeChange,
            optionTestTag = { "terminal-theme-mode-${it.name.lowercase()}" },
            label = { stringResource(it.labelRes()) },
        )
        Text(
            text = stringResource(R.string.terminal_theme_mode_help),
            style = MaterialTheme.typography.bodySmall,
        )
        SettingsChoiceRow(
            title = stringResource(R.string.font_size_title),
            options = TERMINAL_FONT_SIZE_CHOICES,
            selected = state.fontSizeSp,
            enabled = !state.busy,
            onSelect = viewModel::onFontSizeChange,
            label = { stringResource(R.string.font_size_value, it) },
        )
        SettingsChoiceRow(
            title = stringResource(R.string.terminal_font_title),
            options = TerminalFont.entries,
            selected = state.terminalFont,
            enabled = !state.busy,
            onSelect = viewModel::onTerminalFontChange,
            label = { stringResource(it.labelRes()) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.extra_keys_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = state.extraKeys.enabled,
                onCheckedChange = viewModel::onExtraKeysEnabledChange,
                enabled = !state.busy,
                modifier = Modifier.testTag("extra-keys-enabled"),
            )
        }
        Text(
            text = stringResource(R.string.extra_keys_layout_help),
            style = MaterialTheme.typography.bodySmall,
        )
        state.extraKeys.order.forEach { key ->
            ExtraKeyLayoutRow(
                key = key,
                config = state.extraKeys,
                enabled = !state.busy,
                viewModel = viewModel,
            )
        }
        if (state.settingsError != null) {
            Text(
                text = stringResource(R.string.attached_error, state.settingsError),
                color = MaterialTheme.colorScheme.error,
            )
        }
        HorizontalDivider()
        OutlinedButton(
            onClick = viewModel::openInfo,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.info_title))
        }
    }
}

@Composable
private fun ExtraKeyLayoutRow(
    key: ExtraKey,
    config: ExtraKeysConfig,
    enabled: Boolean,
    viewModel: DenViewModel,
) {
    val index = config.order.indexOf(key)
    var dragDistance by remember(key) { mutableFloatStateOf(0f) }
    var rowHeight by remember(key) { mutableIntStateOf(1) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowHeight = it.size.height.coerceAtLeast(1) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.extra_keys_drag, key.label),
            modifier = Modifier
                .testTag("extra-key-drag-${key.name}")
                .pointerInput(key, enabled) {
                    detectVerticalDragGestures(
                        onDragStart = { dragDistance = 0f },
                        onVerticalDrag = { change, amount ->
                            change.consume()
                            dragDistance += amount
                        },
                        onDragEnd = {
                            val delta = (dragDistance / rowHeight).roundToInt()
                            val target = (index + delta).coerceIn(config.order.indices)
                            viewModel.onExtraKeyMove(key, target)
                            dragDistance = 0f
                        },
                        onDragCancel = { dragDistance = 0f },
                    )
                },
        )
        Checkbox(
            checked = key in config.visible,
            onCheckedChange = { viewModel.onExtraKeyVisibilityChange(key, it) },
            enabled = enabled,
            modifier = Modifier.testTag("extra-key-visible-${key.name}"),
        )
        Text(
            text = key.label,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun <T> SettingsChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit,
    optionTestTag: ((T) -> String)? = null,
    label: @Composable (T) -> String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = optionTestTag?.invoke(option)?.let { Modifier.testTag(it) } ?: Modifier,
                    label = { Text(text = label(option), maxLines = 1) },
                )
            }
        }
    }
}

@Composable
private fun KnownHostRow(
    entry: KnownHost,
    enabled: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onSelect)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${entry.host}:${entry.port}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${entry.username} - ${stringResource(entry.authMethod.labelRes())}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onDelete,
                enabled = enabled,
            ) {
                Text(stringResource(R.string.known_host_delete))
            }
        }
    }
}

@Composable
private fun WorkspacesPage(state: DenUiState, viewModel: DenViewModel, modifier: Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.workspaces_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::openInfo, enabled = !state.busy) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = stringResource(R.string.info_title),
                )
            }
            IconButton(onClick = viewModel::openSettings, enabled = !state.busy) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.settings_title),
                )
            }
        }
        if (state.listError != null) {
            Text(
                text = stringResource(R.string.attached_error, state.listError),
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = viewModel::refresh, enabled = !state.busy) {
                Text(stringResource(R.string.workspaces_refresh))
            }
            OutlinedButton(onClick = viewModel::disconnect, enabled = !state.busy) {
                Text(stringResource(R.string.workspaces_disconnect))
            }
        }
        Button(
            onClick = viewModel::openWorkspacePicker,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.workspaces_new))
        }
        if (state.busy) {
            Text(stringResource(R.string.busy))
        }
        if (state.workspaces.isEmpty() && !state.busy) {
            Text(stringResource(R.string.workspaces_empty))
        }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(state.workspaces, key = { it.name }) { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(row.name, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.workspaces_tabs, row.tabTitles.joinToString(", ")))
                        Button(
                            onClick = { viewModel.takeover(row.name) },
                            enabled = !state.busy,
                        ) {
                            Text(stringResource(R.string.workspace_takeover))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachedPage(state: DenUiState, viewModel: DenViewModel, modifier: Modifier) {
    var imeVisible by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
            .fillMaxSize(),
    ) {
        AttachedTabBar(state, viewModel)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(state.resolvedTerminalTheme.backgroundColor),
        ) {
            val terminal = viewModel.terminalFor(state.selectedTab)
            if (terminal != null) {
                val context = LocalContext.current
                key(terminal) {
                    Terminal(
                        terminalEmulator = terminal,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("terminal-view")
                            .terminalMouseWheel(
                                terminal = terminal,
                                enabled = state.mouseWheel,
                                onWheel = viewModel::dispatchMouseWheel,
                                onClick = viewModel::dispatchMouseClick,
                                selectionActive = viewModel::selectionActive,
                            ),
                        typeface = state.terminalFont.typeface(context),
                        initialFontSize = state.fontSizeSp.sp,
                        backgroundColor = state.resolvedTerminalTheme.backgroundColor,
                        foregroundColor = state.resolvedTerminalTheme.foregroundColor,
                        keyboardEnabled = true,
                        showSoftKeyboard = true,
                        modifierManager = viewModel.modifiers,
                        onImeVisibilityChanged = { visible -> imeVisible = visible },
                        onSelectionControllerAvailable = { controller ->
                            viewModel.onSelectionControllerAvailable(controller)
                        },
                        onPageGesture = if (state.mouseWheel) {
                            null
                        } else {
                            { key -> viewModel.dispatchSpecialKey(key) }
                        },
                        onPasteRequest = {
                            viewModel.pasteTerminalClipboard(state.selectedTab)
                        },
                        onInterceptKey = { event ->
                            if (event.key == Key.V && event.isCtrlPressed &&
                                (event.type == KeyEventType.KeyDown || event.type == KeyEventType.KeyUp)
                            ) {
                                viewModel.onInterceptCtrlV(
                                    state.selectedTab,
                                    event.type == KeyEventType.KeyDown,
                                )
                            } else {
                                false
                            }
                        },
                        onHyperlinkClick = { url -> viewModel.onLinkTapped(url) },
                    )
                }
            } else {
                val scrollState = rememberScrollState()
                LaunchedEffect(state.outputText) {
                    scrollState.scrollTo(scrollState.maxValue)
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                ) {
                    Text(
                        text = state.outputText,
                        fontFamily = state.terminalFont.composeFontFamily(),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = state.fontSizeSp.sp,
                        color = state.resolvedTerminalTheme.foregroundColor,
                    )
                }
            }
        }
        if (imeVisible) {
            ExtraKeysRow(viewModel)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachedTabBar(state: DenUiState, viewModel: DenViewModel) {
    if (state.tabs.isEmpty()) return
    val selectedIndex = state.tabs.indexOfFirst { it.session == state.selectedTab }.coerceAtLeast(0)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.tabs.size <= 3) {
            PrimaryTabRow(
                selectedTabIndex = selectedIndex,
                modifier = Modifier.weight(1f).testTag("attached-tab-row"),
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                state.tabs.forEach { tab ->
                    AttachedTab(
                        tab = tab,
                        selected = tab.session == state.selectedTab,
                        enabled = !state.busy,
                        onClick = { viewModel.selectTab(tab.session) },
                        modifier = Modifier,
                    )
                }
            }
        } else {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIndex,
                modifier = Modifier.weight(1f).testTag("attached-tab-row"),
                edgePadding = 0.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                state.tabs.forEach { tab ->
                    AttachedTab(
                        tab = tab,
                        selected = tab.session == state.selectedTab,
                        enabled = !state.busy,
                        onClick = { viewModel.selectTab(tab.session) },
                        modifier = Modifier.widthIn(min = 72.dp, max = 140.dp),
                    )
                }
            }
        }
        TabOverviewButton(state, viewModel)
        ToolPickerButton(state, viewModel)
        AttachedMenu(state, viewModel)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachedTab(
    tab: TabRowState,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        selectedContentColor = MaterialTheme.colorScheme.primary,
        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        text = {
            Text(
                text = tab.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier.testTag("attached-tab"),
    )
}

@Composable
private fun TabOverviewButton(state: DenUiState, viewModel: DenViewModel) {
    IconButton(
        onClick = viewModel::openTabOverview,
        enabled = !state.busy,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.List,
            contentDescription = stringResource(R.string.tab_overview),
        )
    }
}

@Composable
private fun TabOverviewPage(state: DenUiState, viewModel: DenViewModel, modifier: Modifier) {
    val terminalTheme = state.resolvedTerminalTheme
    BackHandler { viewModel.closeTabOverview() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.tab_overview_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = viewModel::closeTabOverview) {
                Text(stringResource(R.string.settings_back))
            }
        }
        if (state.workspaces.isNotEmpty()) {
            Text(
                text = stringResource(R.string.tab_overview_workspaces),
                style = MaterialTheme.typography.titleSmall,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.workspaces, key = { it.name }) { workspace ->
                    val current = workspace.name == state.workspace
                    val switchDescription = stringResource(
                        R.string.tab_overview_switch_workspace,
                        workspace.name,
                    )
                    FilterChip(
                        selected = current,
                        onClick = { viewModel.switchWorkspace(workspace.name) },
                        enabled = !state.busy && !current,
                        label = { Text(workspace.name, maxLines = 1) },
                        modifier = Modifier.semantics { contentDescription = switchDescription },
                    )
                }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 160.dp),
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.tabs.size) { index ->
                val tab = state.tabs[index]
                val selected = tab.session == state.selectedTab
                val openDescription = stringResource(R.string.tab_overview_open, tab.title)
                Card(
                    onClick = { viewModel.selectTab(tab.session) },
                    enabled = !state.busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = openDescription },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = tab.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = stringResource(R.string.tab_overview_selected),
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .background(
                                    terminalTheme.backgroundColor,
                                    RoundedCornerShape(4.dp),
                                )
                                .padding(4.dp),
                        ) {
                            Text(
                                text = state.tabPreviews[tab.session].orEmpty(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 7.sp,
                                lineHeight = 9.sp,
                                color = terminalTheme.foregroundColor,
                                maxLines = 7,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = tab.session,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolPickerButton(state: DenUiState, viewModel: DenViewModel) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(
        onClick = {
            expanded = true
            viewModel.refreshTools()
        },
        enabled = !state.busy,
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = stringResource(R.string.open_tool),
        )
    }
    if (expanded) {
        ModalBottomSheet(onDismissRequest = { expanded = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.tools_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                when {
                    state.toolError != null -> Text(
                        stringResource(R.string.tools_error, state.toolError),
                    )
                    !state.toolsLoaded -> Text(stringResource(R.string.tools_loading))
                    state.tools.isEmpty() -> Text(stringResource(R.string.tools_empty))
                    else -> LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.tools) { tool ->
                            OutlinedButton(
                                onClick = {
                                    expanded = false
                                    viewModel.openTool(tool)
                                },
                                enabled = !state.busy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("tool-picker-$tool"),
                            ) {
                                Text(tool)
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = { expanded = false },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.tools_close))
                }
            }
        }
    }
}

@Composable
private fun AttachedMenu(state: DenUiState, viewModel: DenViewModel) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = !state.busy,
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.menu_actions),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_title)) },
                onClick = {
                    expanded = false
                    viewModel.openSettings()
                },
                enabled = !state.busy,
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.info_title)) },
                onClick = {
                    expanded = false
                    viewModel.openInfo()
                },
                enabled = !state.busy,
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_workspaces)) },
                onClick = {
                    expanded = false
                    viewModel.backToWorkspaces()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_reconnect)) },
                onClick = {
                    expanded = false
                    viewModel.reconnect()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_disconnect)) },
                onClick = {
                    expanded = false
                    viewModel.disconnect()
                },
            )
        }
    }
}

private fun ConnectAuthMethod.labelRes(): Int = when (this) {
    ConnectAuthMethod.PRIVATE_KEY -> R.string.connect_auth_private_key
    ConnectAuthMethod.PASSWORD -> R.string.connect_auth_password
    ConnectAuthMethod.KEYGUARD -> R.string.connect_auth_keyguard
}

@Composable
private fun FieldErrorText(errors: Map<ConnectField, ConnectFieldError>, field: ConnectField) {
    val error = errors[field] ?: return
    Text(
        text = stringResource(error.labelRes()),
        color = MaterialTheme.colorScheme.error,
    )
}

private fun ConnectFieldError.labelRes(): Int = when (this) {
    ConnectFieldError.REQUIRED -> R.string.error_required
    ConnectFieldError.INVALID_HOST -> R.string.error_invalid_host
    ConnectFieldError.INVALID_PORT -> R.string.error_invalid_port
    ConnectFieldError.INVALID_HOST_KEY -> R.string.error_invalid_host_key
}
