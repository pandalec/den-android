package de.pandale.den.android.ui

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.pandale.den.android.R
import org.connectbot.terminal.Terminal

@Composable
fun DenScreen(viewModel: DenViewModel, onConnect: () -> Unit = viewModel::connect) {
    val state by viewModel.state.collectAsState()
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        val pageModifier = Modifier.padding(innerPadding)
        when (state.page) {
            DenPage.CONNECT -> ConnectPage(state, viewModel, pageModifier, onConnect)
            DenPage.WORKSPACES -> WorkspacesPage(state, viewModel, pageModifier)
            DenPage.ATTACHED -> AttachedPage(state, viewModel, pageModifier)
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
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.connect_title),
            style = MaterialTheme.typography.headlineSmall,
        )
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
        if (state.connectError != null) {
            Text(
                text = stringResource(R.string.attached_error, state.connectError),
                color = MaterialTheme.colorScheme.error,
            )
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
                OutlinedTextField(
                    value = state.form.privateKey,
                    onValueChange = viewModel::onPrivateKeyChange,
                    label = { Text(stringResource(R.string.connect_private_key)) },
                    minLines = 4,
                    enabled = !state.busy,
                    isError = state.form.errors.containsKey(ConnectField.PRIVATE_KEY),
                    supportingText = { FieldErrorText(state.form.errors, ConnectField.PRIVATE_KEY) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.form.passphrase,
                    onValueChange = viewModel::onPassphraseChange,
                    label = { Text(stringResource(R.string.connect_passphrase)) },
                    singleLine = true,
                    enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ConnectAuthMethod.PASSWORD -> {
                OutlinedTextField(
                    value = state.form.password,
                    onValueChange = viewModel::onPasswordChange,
                    label = { Text(stringResource(R.string.connect_password)) },
                    singleLine = true,
                    enabled = !state.busy,
                    isError = state.form.errors.containsKey(ConnectField.PASSWORD),
                    supportingText = { FieldErrorText(state.form.errors, ConnectField.PASSWORD) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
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
        Text(
            text = stringResource(R.string.workspaces_title),
            style = MaterialTheme.typography.headlineSmall,
        )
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
    Column(modifier = modifier.fillMaxSize()) {
        AttachedTabBar(state, viewModel)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val terminal = viewModel.terminalFor(state.selectedTab)
            if (terminal != null) {
                val context = LocalContext.current
                key(terminal) {
                    Terminal(
                        terminalEmulator = terminal,
                        modifier = Modifier.fillMaxSize(),
                        keyboardEnabled = true,
                        showSoftKeyboard = true,
                        modifierManager = viewModel.modifiers,
                        onImeVisibilityChanged = { visible -> imeVisible = visible },
                        onPasteRequest = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val clip = clipboard.primaryClip
                            val text = if (clip != null && clip.itemCount > 0) {
                                clip.getItemAt(0).coerceToText(context).toString()
                            } else {
                                ""
                            }
                            viewModel.pasteTerminalInput(state.selectedTab, text)
                        },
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
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            val notice = state.errorText ?: state.notifyText ?: state.statusText
            if (notice != null) {
                Text(
                    text = notice,
                    color = if (state.errorText != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        if (imeVisible) {
            ExtraKeysRow(viewModel)
        }
    }
}

@Composable
private fun AttachedTabBar(state: DenUiState, viewModel: DenViewModel) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            state.tabs.forEach { tab ->
                val selected = tab.session == state.selectedTab
                Text(
                    text = tab.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .clickable(enabled = !state.busy) { viewModel.selectTab(tab.session) }
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.Transparent
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        AttachedMenu(state, viewModel)
    }
}

@Composable
private fun AttachedMenu(state: DenUiState, viewModel: DenViewModel) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Column(
            modifier = Modifier
                .clickable(enabled = !state.busy) { expanded = true }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(width = 18.dp, height = 2.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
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
