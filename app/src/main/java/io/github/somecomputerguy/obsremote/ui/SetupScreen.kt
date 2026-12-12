package io.github.somecomputerguy.obsremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.ObsUrl

@Composable
fun SetupScreen(viewModel: AppViewModel) {
    val saved by viewModel.savedSettings.collectAsStateWithLifecycle()
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    var address by remember(saved?.url) { mutableStateOf(saved?.url ?: "") }
    var password by remember(saved?.password) { mutableStateOf(saved?.password ?: "") }
    var showPassword by remember { mutableStateOf(false) }
    var addressError by remember { mutableStateOf<String?>(null) }
    val invalidAddress = stringResource(R.string.invalid_address)
    BackHandler(enabled = saved != null) { viewModel.cancelSetup() }
    val columnModifier = Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(24.dp)
    Column(columnModifier) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.setup_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it; addressError = null },
            label = { Text(stringResource(R.string.server_address)) },
            placeholder = { Text(stringResource(R.string.server_address_placeholder)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            isError = addressError != null,
            supportingText = { addressError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it; viewModel.clearAuthError() },
            label = { Text(stringResource(R.string.password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (showPassword) R.string.hide else R.string.show))
                }
            },
            singleLine = true,
            isError = authError != null,
            supportingText = { authError?.let { Text(it) } },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        Button(
            onClick = {
                val normalized = ObsUrl.normalize(address)
                if (normalized == null) addressError = invalidAddress
                else { addressError = null; viewModel.connectFromSetup(normalized, password) }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.connect)) }
        if (saved != null) {
            OutlinedButton(
                onClick = { viewModel.cancelSetup() },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.cancel)) }
            TextButton(
                onClick = { viewModel.forget() },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.forget_server), color = MaterialTheme.colorScheme.error) }
        }
    }
}
