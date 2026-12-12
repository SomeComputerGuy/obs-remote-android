package io.github.somecomputerguy.obsremote.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.ObsUrl
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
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
    val hasCustomOrder by viewModel.hasCustomOrder.collectAsStateWithLifecycle()
    var showPassword by rememberSaveable(settingsVisit) { mutableStateOf(false) }
    var addressError by rememberSaveable(settingsVisit) { mutableStateOf<String?>(null) }
    var showResetServerConfirm by rememberSaveable { mutableStateOf(false) }
    var showResetOrderConfirm by rememberSaveable { mutableStateOf(false) }
    var resetTargetUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val scan = remember { QrScanUiState() }
    val passwordFocus = remember { FocusRequester() }
    val addressBringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val invalidAddress = stringResource(R.string.invalid_address)
    val base = draft ?: saved
    val dirty = settingsDirty(address, password, base?.url, base?.let { seedPassword(conn, it.password) })
    val onSave: () -> Unit = {
        val normalized = ObsUrl.normalize(viewModel.settingsAddress.value)
        if (normalized == null) {
            addressError = invalidAddress
            scope.launch { addressBringIntoView.bringIntoView() }
        } else { addressError = null; viewModel.saveFromSettings(normalized, viewModel.settingsPassword.value) }
    }
    BackHandler(enabled = !scan.showScanner) { viewModel.closeSettings() }
    QrScanHost(scan) { s ->
        viewModel.setSettingsAddress(s.url); viewModel.setSettingsPassword(s.password); addressError = null
    }
    if (scan.showScanner) return
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { viewModel.closeSettings() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineSmall)
        }
        OutlinedTextField(
            value = address,
            onValueChange = { viewModel.setSettingsAddress(it); addressError = null },
            label = { Text(stringResource(R.string.server_address)) },
            placeholder = { Text(stringResource(R.string.server_address_placeholder)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
            trailingIcon = {
                IconButton(onClick = scan.onScanRequested, modifier = Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_qr_code_scanner), contentDescription = stringResource(R.string.scan_qr_code))
                }
            },
            singleLine = true,
            isError = addressError != null,
            supportingText = { addressError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).bringIntoViewRequester(addressBringIntoView),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { viewModel.setSettingsPassword(it) },
            label = { Text(stringResource(R.string.password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSave() }),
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
            enabled = dirty,
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.save)) }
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
