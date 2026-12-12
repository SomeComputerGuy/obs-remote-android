package io.github.somecomputerguy.obsremote.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.ObsUrl
import io.github.somecomputerguy.obsremote.data.parseHoldDelayMs
import io.github.somecomputerguy.obsremote.data.parsePreviewIntervalMs
import io.github.somecomputerguy.obsremote.net.PhoneConnectionType
import io.github.somecomputerguy.obsremote.net.PhoneNetwork
import io.github.somecomputerguy.obsremote.net.PhoneNetworkObserver
import io.github.somecomputerguy.obsremote.net.isDifferentNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun settingsSaveDirty(address: String, password: String, baseUrl: String?, basePassword: String?, passwordUnreadable: Boolean): Boolean =
    passwordUnreadable || settingsDirty(address, password, baseUrl, basePassword)

internal fun settingsSaveEnabled(dirty: Boolean, saveInProgress: Boolean): Boolean = dirty && !saveInProgress

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: AppViewModel) {
    val saved by viewModel.savedSettings.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val conn by viewModel.connection.collectAsStateWithLifecycle()
    val address by viewModel.settingsAddress.collectAsStateWithLifecycle()
    val password by viewModel.settingsPassword.collectAsStateWithLifecycle()
    val settingsVisit by viewModel.settingsVisit.collectAsStateWithLifecycle()
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val formError by viewModel.formError.collectAsStateWithLifecycle()
    val holdMode by viewModel.holdMode.collectAsStateWithLifecycle()
    val holdDelayMs by viewModel.holdDelayMs.collectAsStateWithLifecycle()
    val previewEnabled by viewModel.previewEnabled.collectAsStateWithLifecycle()
    val previewIntervalMs by viewModel.previewIntervalMs.collectAsStateWithLifecycle()
    val pendingSave by viewModel.pendingSave.collectAsStateWithLifecycle()
    val hasCustomOrder by viewModel.hasCustomOrder.collectAsStateWithLifecycle()
    // Observer lives above the scanner early return and follows STARTED/STOPPED, so the network
    // callback is not left running in the background and is not restarted on every scan.
    val networkContext = LocalContext.current
    val networkObserver = remember { PhoneNetworkObserver(networkContext.applicationContext) }
    val networkLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(networkObserver, networkLifecycleOwner) {
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> networkObserver.start()
                Lifecycle.Event.ON_STOP -> networkObserver.stop()
                else -> Unit
            }
        }
        networkLifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            networkLifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            networkObserver.stop()
        }
    }
    val phoneNetwork by networkObserver.state.collectAsStateWithLifecycle()
    var showPassword by rememberSaveable(settingsVisit) { mutableStateOf(false) }
    var addressError by rememberSaveable(settingsVisit) { mutableStateOf<String?>(null) }
    var showResetServerConfirm by rememberSaveable(settingsVisit) { mutableStateOf(false) }
    var showResetOrderConfirm by rememberSaveable(settingsVisit) { mutableStateOf(false) }
    var resetTargetUrl by rememberSaveable(settingsVisit) { mutableStateOf<String?>(null) }
    var holdDelayText by rememberSaveable(settingsVisit) { mutableStateOf(holdDelayMs.toString()) }
    LaunchedEffect(holdDelayMs) {
        val parsed = parseHoldDelayMs(holdDelayText)
        if (parsed != null && parsed != holdDelayMs) holdDelayText = holdDelayMs.toString()
    }
    var previewIntervalText by rememberSaveable(settingsVisit) { mutableStateOf(previewIntervalMs.toString()) }
    LaunchedEffect(previewIntervalMs) {
        val parsed = parsePreviewIntervalMs(previewIntervalText)
        if (parsed != null && parsed != previewIntervalMs) previewIntervalText = previewIntervalMs.toString()
    }
    val scan = rememberSaveable(saver = qrScanUiStateSaver) { QrScanUiState() }
    val passwordFocus = remember { FocusRequester() }
    val addressBringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var bringIntoViewJob by remember { mutableStateOf<Job?>(null) }
    val invalidAddress = stringResource(R.string.invalid_address)
    val holdDelayErrorText = stringResource(R.string.hold_delay_error)
    val previewIntervalErrorText = stringResource(R.string.preview_interval_error)
    val base = draft ?: saved
    val dirty = settingsSaveDirty(address, password, base?.url, base?.let { seedPassword(conn, it.password) }, base?.passwordUnreadable == true)
    val saveEnabled = settingsSaveEnabled(dirty, pendingSave)
    val onSave: () -> Unit = {
        val normalized = ObsUrl.normalize(viewModel.settingsAddress.value)
        if (normalized == null) {
            addressError = invalidAddress
            bringIntoViewJob?.cancel()
            bringIntoViewJob = scope.launch {
                try { addressBringIntoView.bringIntoView() }
                catch (e: CancellationException) { throw e }
                catch (e: IllegalStateException) { }
            }
        } else { addressError = null; viewModel.saveFromSettings(normalized, viewModel.settingsPassword.value) }
    }
    BackHandler(enabled = !scan.showScanner) { viewModel.closeSettings() }
    QrScanHost(scan) { s ->
        viewModel.setSettingsAddress(s.url); viewModel.setSettingsPassword(s.password); addressError = null
    }
    LaunchedEffect(scan.showScanner) { if (scan.showScanner) bringIntoViewJob?.cancel() }
    if (scan.showScanner) return
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.settings)) },
            navigationIcon = {
                IconButton(onClick = { viewModel.closeSettings() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
            },
        )
    }) { padding ->
    Column(
        Modifier.fillMaxSize().padding(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
    ) {
        OutlinedTextField(
            value = address,
            onValueChange = { viewModel.setSettingsAddress(it); addressError = null },
            label = { Text(stringResource(R.string.server_address)) },
            placeholder = { Text(stringResource(R.string.server_address_placeholder)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
            trailingIcon = {
                IconButton(onClick = scan.onScanRequested) {
                    Icon(painterResource(R.drawable.ic_qr_code_scanner), contentDescription = stringResource(R.string.scan_qr_code))
                }
            },
            singleLine = true,
            isError = addressError != null,
            supportingText = { addressError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(addressBringIntoView),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { viewModel.setSettingsPassword(it) },
            label = { Text(stringResource(R.string.password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (saveEnabled) onSave() }),
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (showPassword) R.string.hide else R.string.show))
                }
            },
            singleLine = true,
            isError = authError != null,
            supportingText = { authError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).focusRequester(passwordFocus),
        )
        QrScanErrors(scan)
        formError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(if (pendingSave) R.string.status_connecting else R.string.save)) }
        NetworkSection(address, phoneNetwork)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.hold_mode_title), Modifier.weight(1f))
            Switch(checked = holdMode, onCheckedChange = { viewModel.setHoldMode(it) })
        }
        Text(
            stringResource(R.string.hold_mode_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (holdMode) {
            val parsedHoldDelay = parseHoldDelayMs(holdDelayText)
            OutlinedTextField(
                value = holdDelayText,
                onValueChange = {
                    holdDelayText = it
                    parseHoldDelayMs(it)?.let { ms -> viewModel.setHoldDelayMs(ms) }
                },
                label = { Text(stringResource(R.string.hold_delay_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = parsedHoldDelay == null,
                supportingText = { if (parsedHoldDelay == null) Text(holdDelayErrorText) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.preview_enabled_title), Modifier.weight(1f))
            Switch(checked = previewEnabled, onCheckedChange = { viewModel.setPreviewEnabled(it) })
        }
        if (previewEnabled) {
            val parsedPreviewInterval = parsePreviewIntervalMs(previewIntervalText)
            OutlinedTextField(
                value = previewIntervalText,
                onValueChange = {
                    previewIntervalText = it
                    parsePreviewIntervalMs(it)?.let { ms -> viewModel.setPreviewIntervalMs(ms) }
                },
                label = { Text(stringResource(R.string.preview_interval_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = parsedPreviewInterval == null,
                supportingText = { if (parsedPreviewInterval == null) Text(previewIntervalErrorText) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
        OutlinedButton(
            onClick = { resetTargetUrl = (draft ?: saved)?.url; showResetOrderConfirm = true },
            enabled = hasCustomOrder,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.reset_scene_order)) }
        TextButton(
            onClick = { showResetServerConfirm = true },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.reset_server_info), color = MaterialTheme.colorScheme.error) }
    }
    }
    if (showResetServerConfirm) {
        AlertDialog(
            onDismissRequest = { showResetServerConfirm = false },
            title = { Text(stringResource(R.string.reset_server_info_confirm_title)) },
            text = { Text(stringResource(R.string.reset_server_info_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetServerConfirm = false; viewModel.forget()
                    addressError = null; showPassword = false
                }) {
                    Text(stringResource(R.string.reset_server_info))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetServerConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showResetOrderConfirm) {
        AlertDialog(
            onDismissRequest = { showResetOrderConfirm = false },
            title = { Text(stringResource(R.string.reset_scene_order_confirm_title)) },
            text = { Text(stringResource(R.string.reset_scene_order_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetOrderConfirm = false; viewModel.resetSceneOrder(resetTargetUrl)
                }) {
                    Text(stringResource(R.string.reset_scene_order))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetOrderConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun NetworkSection(obsUrl: String?, phone: PhoneNetwork) {
    val context = LocalContext.current
    val phoneLine = when (phone.type) {
        PhoneConnectionType.WIFI -> phone.ipv4?.let { stringResource(R.string.net_this_phone_wifi_ip, it) } ?: stringResource(R.string.net_this_phone_wifi)
        PhoneConnectionType.MOBILE -> phone.ipv4?.let { stringResource(R.string.net_this_phone_mobile_ip, it) } ?: stringResource(R.string.net_this_phone_mobile)
        PhoneConnectionType.NONE -> stringResource(R.string.net_this_phone_none)
    }
    Column {
        Text(
            stringResource(R.string.net_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 24.dp),
        )
        Text(phoneLine, modifier = Modifier.padding(top = 8.dp))
        if (isDifferentNetwork(phone.ipv4, phone.prefixLength, obsUrl)) {
            Text(
                stringResource(R.string.net_different_network),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        OutlinedButton(
            onClick = {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else Intent(Settings.ACTION_WIFI_SETTINGS)
                runCatching { context.startActivity(intent) }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.net_wifi_settings)) }
    }
}
