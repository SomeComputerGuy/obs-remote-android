package io.github.somecomputerguy.obsremote.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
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
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.data.ObsUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun shouldClearCameraErrorOnResume(currentError: String?, permissionError: String): Boolean =
    currentError == permissionError

internal class QrScanUiState {
    var showScanner by mutableStateOf(false)
    var cameraError by mutableStateOf<String?>(null)
    var permanentlyDenied by mutableStateOf(false)
    var onScanRequested: () -> Unit = {}
}

internal val qrScanUiStateSaver = listSaver<QrScanUiState, Any?>(
    save = { listOf(it.showScanner, it.cameraError, it.permanentlyDenied) },
    restore = {
        QrScanUiState().apply {
            showScanner = it[0] as Boolean
            cameraError = it[1] as String?
            permanentlyDenied = it[2] as Boolean
        }
    },
)

@Composable
internal fun QrScanHost(state: QrScanUiState, onResult: (ConnectionSettings) -> Unit) {
    val context = LocalContext.current
    val cameraNeeded = stringResource(R.string.camera_permission_needed)
    val cameraUnavailable = stringResource(R.string.camera_unavailable)
    val onDenied = {
        if (context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } == false) {
            state.permanentlyDenied = true; state.cameraError = null
        } else { state.permanentlyDenied = false; state.cameraError = cameraNeeded }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { state.cameraError = null; state.permanentlyDenied = false; state.showScanner = true } else onDenied()
    }
    state.onScanRequested = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            state.cameraError = null; state.permanentlyDenied = false; state.showScanner = true
        } else cameraLauncher.launch(Manifest.permission.CAMERA)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            state.permanentlyDenied = false
            if (shouldClearCameraErrorOnResume(state.cameraError, cameraNeeded)) state.cameraError = null
        }
    }
    if (state.showScanner) {
        QrScanScreen(
            onResult = { state.showScanner = false; onResult(it) },
            onClose = { state.showScanner = false },
            onError = { permissionDenied ->
                state.showScanner = false
                if (permissionDenied) onDenied() else { state.permanentlyDenied = false; state.cameraError = cameraUnavailable }
            },
        )
    }
}

@Composable
internal fun QrScanErrors(state: QrScanUiState) {
    val context = LocalContext.current
    state.cameraError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
    if (state.permanentlyDenied) {
        Text(stringResource(R.string.camera_permission_permanently_denied), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        TextButton(
            onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.open_settings)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SetupScreen(viewModel: AppViewModel) {
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val formError by viewModel.formError.collectAsStateWithLifecycle()
    val address by viewModel.setupAddress.collectAsStateWithLifecycle()
    val password by viewModel.setupPassword.collectAsStateWithLifecycle()
    val setupVisit by viewModel.setupVisit.collectAsStateWithLifecycle()
    var showPassword by rememberSaveable(setupVisit) { mutableStateOf(false) }
    var addressError by rememberSaveable(setupVisit) { mutableStateOf<String?>(null) }
    val scan = rememberSaveable(saver = qrScanUiStateSaver) { QrScanUiState() }
    val passwordFocus = remember { FocusRequester() }
    val addressBringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var bringIntoViewJob by remember { mutableStateOf<Job?>(null) }
    val invalidAddress = stringResource(R.string.invalid_address)
    val onConnect: () -> Unit = {
        val normalized = ObsUrl.normalize(viewModel.setupAddress.value)
        if (normalized == null) {
            addressError = invalidAddress
            bringIntoViewJob?.cancel()
            bringIntoViewJob = scope.launch {
                try { addressBringIntoView.bringIntoView() }
                catch (e: CancellationException) { throw e }
                catch (e: IllegalStateException) { }
            }
        } else { addressError = null; viewModel.connectFromSetup(normalized, viewModel.setupPassword.value) }
    }
    QrScanHost(scan) { s ->
        viewModel.setSetupAddress(s.url); viewModel.setSetupPassword(s.password); addressError = null
        viewModel.connectFromSetup(s.url, s.password)
    }
    LaunchedEffect(scan.showScanner) { if (scan.showScanner) bringIntoViewJob?.cancel() }
    if (scan.showScanner) return
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
    ) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.setup_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        Button(onClick = scan.onScanRequested, modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp)) {
            Icon(painterResource(R.drawable.ic_qr_code_scanner), contentDescription = null, Modifier.size(36.dp))
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.scan_qr_code), style = MaterialTheme.typography.titleLarge)
        }
        QrScanErrors(scan)
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f))
            Text(
                stringResource(R.string.or_enter_manually), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp),
            )
            HorizontalDivider(Modifier.weight(1f))
        }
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
            modifier = Modifier.fillMaxWidth().bringIntoViewRequester(addressBringIntoView),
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
        formError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        FilledTonalButton(
            onClick = onConnect,
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.connect)) }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return c as? Activity
}
