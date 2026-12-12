package io.github.somecomputerguy.obsremote.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.ObsUrl
import io.github.somecomputerguy.obsremote.savedCredentialsFailed

@Composable
fun SetupScreen(viewModel: AppViewModel) {
    val saved by viewModel.savedSettings.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val conn by viewModel.connection.collectAsStateWithLifecycle()
    val savedAuthFailed = savedCredentialsFailed(conn, draft, saved)
    val canReturn = saved?.passwordUnreadable == false && !savedAuthFailed
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val formError by viewModel.formError.collectAsStateWithLifecycle()
    val address by viewModel.setupAddress.collectAsStateWithLifecycle()
    val password by viewModel.setupPassword.collectAsStateWithLifecycle()
    val setupVisit by viewModel.setupVisit.collectAsStateWithLifecycle()
    val holdMode by viewModel.holdMode.collectAsStateWithLifecycle()
    val hasCustomOrder by viewModel.hasCustomOrder.collectAsStateWithLifecycle()
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var addressError by rememberSaveable(setupVisit) { mutableStateOf<String?>(null) }
    var showForgetConfirm by rememberSaveable { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }
    var resetTargetUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val passwordFocus = remember { FocusRequester() }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var cameraError by rememberSaveable(setupVisit) { mutableStateOf<String?>(null) }
    var cameraPermanentlyDenied by rememberSaveable(setupVisit) { mutableStateOf(false) }
    val cameraNeeded = stringResource(R.string.camera_permission_needed)
    val cameraUnavailable = stringResource(R.string.camera_unavailable)
    val context = LocalContext.current
    val onCameraDenied = {
        if (context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } == false) {
            cameraPermanentlyDenied = true; cameraError = null
        } else { cameraPermanentlyDenied = false; cameraError = cameraNeeded }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { cameraError = null; cameraPermanentlyDenied = false; showScanner = true } else onCameraDenied()
    }
    val onScan = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { cameraError = null; cameraPermanentlyDenied = false; showScanner = true }
        else cameraLauncher.launch(Manifest.permission.CAMERA)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraPermanentlyDenied = false; cameraError = null
        }
    }
    val invalidAddress = stringResource(R.string.invalid_address)
    val onConnect = {
        val normalized = ObsUrl.normalize(viewModel.setupAddress.value)
        if (normalized == null) addressError = invalidAddress
        else { addressError = null; viewModel.connectFromSetup(normalized, viewModel.setupPassword.value) }
    }
    BackHandler(enabled = canReturn && !showScanner) { viewModel.cancelSetup() }
    val columnModifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(24.dp)
    if (showScanner) {
        QrScanScreen(
            onResult = { s -> showScanner = false; viewModel.setSetupAddress(s.url); viewModel.setSetupPassword(s.password); addressError = null; viewModel.connectFromSetup(s.url, s.password) },
            onClose = { showScanner = false },
            onError = { permissionDenied -> showScanner = false; if (permissionDenied) onCameraDenied() else { cameraPermanentlyDenied = false; cameraError = cameraUnavailable } },
        )
        return
    }
    Column(columnModifier) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.setup_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        OutlinedTextField(
            value = address,
            onValueChange = { viewModel.setSetupAddress(it); addressError = null },
            label = { Text(stringResource(R.string.server_address)) },
            placeholder = { Text(stringResource(R.string.server_address_placeholder)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
            singleLine = true,
            isError = addressError != null,
            supportingText = { addressError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { viewModel.setSetupPassword(it) },
            label = { Text(stringResource(R.string.password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onConnect() }),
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
        OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.ic_qr_code_scanner), contentDescription = null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.scan_qr_code))
        }
        cameraError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        if (cameraPermanentlyDenied) {
            Text(stringResource(R.string.camera_permission_permanently_denied), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            TextButton(
                onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.open_settings)) }
        }
        formError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Button(
            onClick = onConnect,
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.connect)) }
        if (canReturn) {
            OutlinedButton(
                onClick = { viewModel.cancelSetup() },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.cancel)) }
        }
        if (draft != null || saved != null) {
            TextButton(
                onClick = { showForgetConfirm = true },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.forget_server), color = MaterialTheme.colorScheme.error) }
        }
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
            onClick = { resetTargetUrl = (draft ?: saved)?.url; showResetConfirm = true },
            enabled = hasCustomOrder,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.reset_scene_order)) }
    }
    if (showForgetConfirm) {
        AlertDialog(
            onDismissRequest = { showForgetConfirm = false },
            title = { Text(stringResource(R.string.forget_server_confirm_title)) },
            text = { Text(stringResource(R.string.forget_server_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showForgetConfirm = false; viewModel.forget()
                    addressError = null; cameraError = null; cameraPermanentlyDenied = false; showPassword = false
                }) {
                    Text(stringResource(R.string.forget))
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.reset_scene_order_confirm_title)) },
            text = { Text(stringResource(R.string.reset_scene_order_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false; viewModel.resetSceneOrder(resetTargetUrl)
                }) {
                    Text(stringResource(R.string.reset_scene_order))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return c as? Activity
}
