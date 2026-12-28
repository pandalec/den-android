package de.pandale.den.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
    var tabBarVisible by rememberSaveable { mutableStateOf(true) }
    val snackbarHostState = remember { SnackbarHostState() }
    val dismissLabel = stringResource(R.string.error_dismiss)
    val connectError = state.connectError
    val listError = state.listError
    val settingsError = state.settingsError
    val globalError = when {
        state.errorText != null -> state.errorText
        connectError != null -> stringResource(R.string.attached_error, connectError)
        listError != null -> stringResource(R.string.attached_error, listError)
        settingsError != null -> stringResource(R.string.attached_error, settingsError)
        else -> null
    }

    LaunchedEffect(globalError) {
        if (globalError != null) {
            snackbarHostState.showSnackbar(
                message = globalError,
                actionLabel = dismissLabel,
                withDismissAction = false,
                duration = SnackbarDuration.Indefinite,
            )
            viewModel.dismissGlobalError()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .padding(horizontal = 12.dp),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(20.dp),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    actionColor = MaterialTheme.colorScheme.onErrorContainer,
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
            AnimatedContent(
                targetState = state.page,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    fadeIn(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                    ) togetherWith fadeOut(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                    )
                },
                label = "pageTransition",
            ) { page ->
                val pageModifier = when (page) {
                    DenPage.ATTACHED -> Modifier
                    DenPage.CONNECT -> Modifier
                        .padding(innerPadding)
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    else -> Modifier
                        .padding(innerPadding)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                }
                when (page) {
                    DenPage.HOME -> HomePage(state, viewModel, pageModifier)
                    DenPage.CONNECT -> ConnectPage(state, viewModel, pageModifier, onConnect)
                    DenPage.ATTACHED -> AttachedPage(
                        state = state,
                        viewModel = viewModel,
                        modifier = pageModifier,
                        tabBarVisible = tabBarVisible,
                        onTabBarVisibilityChange = { tabBarVisible = it },
                    )
                    DenPage.SETTINGS -> SettingsPage(state, viewModel, pageModifier)
                    DenPage.INFO -> InfoPage(viewModel, pageModifier)
                }
            }
            if (state.reloading) {
                ReloadingNotice(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ReloadingNotice(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.testTag("reconnecting-indicator"),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.reloading_notice),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DenTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    LargeTopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.settings_back),
                    )
                }
            }
        },
        actions = actions,
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun DenSectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectPage(
    state: DenUiState,
    viewModel: DenViewModel,
    modifier: Modifier,
    onConnect: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    BackHandler(enabled = state.hostKeyPrompt != null) {
        viewModel.cancelHostKeyAcknowledgment()
    }
    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            DenTopBar(
                title = stringResource(R.string.connect_title),
                actions = {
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
                },
                scrollBehavior = scrollBehavior,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (state.knownHosts.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.known_hosts_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.knownHosts, key = { "${it.host}:${it.port}" }) { entry ->
                            KnownHostRow(
                                entry = entry,
                                enabled = !state.busy,
                                onSelect = { viewModel.selectKnownHost(entry) },
                                onDelete = { viewModel.deleteKnownHost(entry) },
                            )
                        }
                    }
                }
                DenSectionCard {
                    Text(
                        text = stringResource(R.string.connect_handoff_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.closeRequestedWorkspace != null) {
                        Text(
                            text = stringResource(
                                R.string.close_requested_notice,
                                state.closeRequestedWorkspace,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                DenSectionCard(title = stringResource(R.string.connect_server_section)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = state.form.host,
                            onValueChange = viewModel::onHostChange,
                            label = { Text(stringResource(R.string.connect_host)) },
                            singleLine = true,
                            enabled = !state.busy,
                            isError = state.form.errors.containsKey(ConnectField.HOST),
                            supportingText = { FieldErrorText(state.form.errors, ConnectField.HOST) },
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.form.port,
                            onValueChange = viewModel::onPortChange,
                            label = { Text(stringResource(R.string.connect_port)) },
                            singleLine = true,
                            enabled = !state.busy,
                            isError = state.form.errors.containsKey(ConnectField.PORT),
                            supportingText = { FieldErrorText(state.form.errors, ConnectField.PORT) },
                            modifier = Modifier.width(108.dp),
                        )
                    }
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
                }
                DenSectionCard(title = stringResource(R.string.connect_authentication_section)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                                supportingText = {
                                    FieldErrorText(state.form.errors, ConnectField.PRIVATE_KEY)
                                },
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
                                supportingText = {
                                    FieldErrorText(state.form.errors, ConnectField.PASSWORD)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        ConnectAuthMethod.SSH_KEY_APP -> {
                            val entry = state.form.sshKeyEntry
                            if (entry != null) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = viewModel::clearSshKey,
                                            enabled = !state.busy,
                                        ) {
                                            Text(stringResource(R.string.ssh_key_change_key))
                                        }
                                    }
                                    SelectionContainer {
                                        Text(
                                            text = viewModel.sshPublicKeyLine(entry),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = viewModel::copySshKeyPublicKey,
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.ssh_key_copy_key))
                                    }
                                    OutlinedButton(
                                        onClick = viewModel::copySshInstallCommand,
                                        enabled = !state.busy && state.form.host.isNotBlank(),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.ssh_key_copy_install_command))
                                    }
                                }
                            } else {
                                Button(
                                    onClick = viewModel::selectSshKey,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.ssh_key_select_key))
                                }
                            }
                            if (state.form.errors.containsKey(ConnectField.SSH_KEY)) {
                                FieldErrorText(state.form.errors, ConnectField.SSH_KEY)
                            }
                        }
                    }
                }
                DenSectionCard(title = stringResource(R.string.connect_verification_section)) {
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
                    Text(
                        text = stringResource(R.string.connect_host_key_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.testTag("connect-actions"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.busy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.busy),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(
                        onClick = onConnect,
                        enabled = !state.busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("connect-button"),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(stringResource(R.string.connect_button))
                    }
                }
            }
        }
        val prompt = state.hostKeyPrompt
        if (prompt != null) {
            AlertDialog(
                onDismissRequest = viewModel::cancelHostKeyAcknowledgment,
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                title = { Text(stringResource(R.string.host_key_prompt_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.host_key_prompt_endpoint, prompt.host, prompt.port))
                        Text(stringResource(R.string.host_key_prompt_type, prompt.keyType))
                        Text(
                            text = stringResource(R.string.host_key_prompt_fingerprint, prompt.fingerprint),
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = stringResource(R.string.host_key_prompt_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = viewModel::acknowledgeHostKey,
                        enabled = !state.busy,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(stringResource(R.string.host_key_acknowledge))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = viewModel::cancelHostKeyAcknowledgment,
                        enabled = !state.busy,
                    ) {
                        Text(stringResource(R.string.host_key_cancel))
                    }
                },
            )
        }
        if (state.sshKeyProviders.isNotEmpty()) {
            SshProviderChoiceDialog(state, viewModel)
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
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    BackHandler { viewModel.closeInfo() }
    Column(modifier = modifier.fillMaxSize()) {
        DenTopBar(
            title = stringResource(R.string.info_title),
            onBack = viewModel::closeInfo,
            scrollBehavior = scrollBehavior,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DenSectionCard {
                Image(
                    painter = painterResource(R.drawable.den_app_icon),
                    contentDescription = stringResource(R.string.info_app_icon),
                    modifier = Modifier
                        .size(72.dp)
                        .testTag("info-app-icon"),
                )
                Text(
                    text = info.appName,
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = "${stringResource(R.string.info_version)} ${info.versionName}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            DenSectionCard(title = stringResource(R.string.info_app_section)) {
                InfoRow(stringResource(R.string.info_app_name), info.appName)
                InfoRow(stringResource(R.string.info_version), info.versionName)
                InfoRow(stringResource(R.string.info_version_code), info.versionCode.toString())
                InfoRow(stringResource(R.string.info_package), info.packageName)
                InfoRow(
                    stringResource(R.string.info_build_type),
                    if (info.isDebug) {
                        stringResource(R.string.info_build_debug)
                    } else {
                        stringResource(R.string.info_build_release)
                    },
                )
            }
            DenSectionCard(title = stringResource(R.string.info_license_section)) {
                Text(
                    text = stringResource(R.string.info_license_app),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.info_license_third_party),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DenSectionCard(title = stringResource(R.string.info_links_section)) {
                OutlinedButton(
                    onClick = { viewModel.onLinkTapped("https://github.com/pandalec/den-android") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(R.string.info_repo_link))
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionContainer {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SettingsPage(state: DenUiState, viewModel: DenViewModel, modifier: Modifier) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    BackHandler { viewModel.closeSettings() }
    Column(modifier = modifier.fillMaxSize()) {
        DenTopBar(
            title = stringResource(R.string.settings_title),
            onBack = viewModel::closeSettings,
            scrollBehavior = scrollBehavior,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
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
                description = stringResource(R.string.terminal_theme_mode_help),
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
            DenSectionCard {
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.extraKeys.order.forEach { key ->
                    ExtraKeyLayoutRow(
                        key = key,
                        config = state.extraKeys,
                        enabled = !state.busy,
                        viewModel = viewModel,
                    )
                }
            }
            OutlinedButton(
                onClick = viewModel::openInfo,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(stringResource(R.string.info_title))
            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SettingsChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit,
    optionTestTag: ((T) -> String)? = null,
    label: @Composable (T) -> String,
    description: String? = null,
) {
    DenSectionCard(title = title) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    enabled = enabled,
                    shape = RoundedCornerShape(16.dp),
                    modifier = optionTestTag?.invoke(option)?.let { Modifier.testTag(it) } ?: Modifier,
                    label = { Text(text = label(option), maxLines = 1) },
                )
            }
        }
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    Card(
        modifier = Modifier.width(280.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onSelect)
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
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
private fun AttachedPage(
    state: DenUiState,
    viewModel: DenViewModel,
    modifier: Modifier,
    tabBarVisible: Boolean,
    onTabBarVisibilityChange: (Boolean) -> Unit,
) {
    var imeVisible by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
            .fillMaxSize(),
    ) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                    .testTag("attached-toolbar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.workspace?.let(::workspaceDisplayName)
                        ?: stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("attached-workspace-title"),
                )
                IconButton(
                    onClick = viewModel::openHome,
                    enabled = !state.busy,
                    modifier = Modifier.testTag("attached-workspaces"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.GridView,
                        contentDescription = stringResource(R.string.workspaces_title),
                    )
                }
                IconButton(
                    onClick = viewModel::openSettings,
                    enabled = !state.busy,
                    modifier = Modifier.testTag("attached-settings"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = stringResource(R.string.settings_title),
                    )
                }
                TabBarToggle(
                    visible = tabBarVisible,
                    enabled = !state.busy,
                    onVisibilityChange = onTabBarVisibilityChange,
                )
                ToolPickerButton(state, viewModel)
            }
        }
        if (tabBarVisible) {
            AttachedTabBar(state, viewModel)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(state.resolvedTerminalTheme.backgroundColor),
        ) {
            val terminal = viewModel.terminalFor(state.selectedTab)
            if (terminal != null) {
                val context = LocalContext.current
                key(terminal, state.terminalRefreshGeneration) {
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
                        keyboardEnabled = state.page == DenPage.ATTACHED,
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

@Composable
private fun AttachedTabBar(state: DenUiState, viewModel: DenViewModel) {
    if (state.tabs.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("attached-tab-row"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(state.tabs, key = { it.session }) { tab ->
                AttachedTab(
                    tab = tab,
                    selected = tab.session == state.selectedTab,
                    enabled = !state.busy,
                    onClick = { viewModel.selectTab(tab.session) },
                    modifier = Modifier.width(96.dp),
                )
            }
        }
    }
}

@Composable
private fun AttachedTab(
    tab: TabRowState,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = {
            Text(
                text = tab.title,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        shape = RoundedCornerShape(12.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = modifier.testTag("attached-tab"),
    )
}

@Composable
private fun TabBarToggle(
    visible: Boolean,
    enabled: Boolean,
    onVisibilityChange: (Boolean) -> Unit,
) {
    IconButton(
        onClick = { onVisibilityChange(!visible) },
        enabled = enabled,
    ) {
        Icon(
            imageVector = if (visible) {
                Icons.Filled.KeyboardArrowUp
            } else {
                Icons.Filled.KeyboardArrowDown
            },
            contentDescription = stringResource(
                if (visible) R.string.hide_tab_bar else R.string.show_tab_bar,
            ),
        )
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

private fun ConnectAuthMethod.labelRes(): Int = when (this) {
    ConnectAuthMethod.PRIVATE_KEY -> R.string.connect_auth_private_key
    ConnectAuthMethod.PASSWORD -> R.string.connect_auth_password
    ConnectAuthMethod.SSH_KEY_APP -> R.string.connect_auth_ssh_key_app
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
