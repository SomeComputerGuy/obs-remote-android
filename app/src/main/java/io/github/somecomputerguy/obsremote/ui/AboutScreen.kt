package io.github.somecomputerguy.obsremote.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.somecomputerguy.obsremote.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class OssDependency(val name: String, val version: String, val url: String)
internal const val ABOUT_SOURCE_URL = "https://github.com/SomeComputerGuy/obs-remote-android"
internal const val ABOUT_OBS_WEB_URL = "https://github.com/Niek/obs-web"

// Versions mirror app/build.gradle.kts + gradle/libs.versions.toml (Compose via BOM 2024.12.01).
internal val OSS_DEPENDENCIES = listOf(
    OssDependency("AndroidX Activity Compose", "1.9.3", "https://developer.android.com/jetpack/androidx/releases/activity"),
    OssDependency("AndroidX Lifecycle", "2.8.7", "https://developer.android.com/jetpack/androidx/releases/lifecycle"),
    OssDependency("AndroidX Compose UI", "1.7.6", "https://developer.android.com/jetpack/androidx/releases/compose-bom"),
    OssDependency("AndroidX Compose Material 3", "1.3.1", "https://developer.android.com/jetpack/androidx/releases/compose-material3"),
    OssDependency("AndroidX CameraX", "1.4.2", "https://developer.android.com/jetpack/androidx/releases/camera"),
    OssDependency("Material Icons Core", "1.7.6", "https://fonts.google.com/icons"),
    OssDependency("Material icon qr_code_scanner", "1.7.6", "https://fonts.google.com/icons?query=qr_code_scanner"),
    OssDependency("Kotlin", "2.1.0", "https://kotlinlang.org/"),
    OssDependency("Kotlinx Coroutines", "1.9.0", "https://github.com/Kotlin/kotlinx.coroutines"),
    OssDependency("OkHttp", "4.12.0", "https://square.github.io/okhttp/"),
    OssDependency("ZXing Core", "3.5.3", "https://github.com/zxing/zxing"),
)

internal fun tryOpenLink(start: () -> Unit): Boolean = try { start(); true } catch (e: ActivityNotFoundException) { false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    val context = LocalContext.current
    var version by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (version == null) version = withContext(Dispatchers.IO) { appVersion(context) } }
    var license by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(url: String) {
        if (!tryOpenLink { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) Toast.makeText(context, "No browser found", Toast.LENGTH_LONG).show()
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.about_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.about_back)) } },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                // R.mipmap.ic_launcher is an <adaptive-icon> XML, which painterResource cannot load (crash);
                // draw its raster layers instead, clipped like a launcher icon.
                Box(Modifier.size(48.dp).clip(CircleShape)) {
                    Image(painterResource(R.mipmap.ic_launcher_background), null, Modifier.matchParentSize())
                    Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.matchParentSize())
                }
                Column(Modifier.padding(start = 16.dp)) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                    version?.takeIf { it.isNotEmpty() }?.let { Text(stringResource(R.string.about_version, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Text(stringResource(R.string.about_description), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            ListItem(headlineContent = { Text(stringResource(R.string.about_source_code)) }, supportingContent = { Text(ABOUT_SOURCE_URL) }, modifier = Modifier.clickable { open(ABOUT_SOURCE_URL) })
            ListItem(
                headlineContent = { Text(stringResource(R.string.about_license)) }, supportingContent = { Text(stringResource(R.string.about_gpl_name)) },
                trailingContent = { TextButton(onClick = { license = "gpl3" }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.about_view_license)) } },
            )
            ListItem(headlineContent = { Text(stringResource(R.string.about_inspired_by)) }, supportingContent = { Text(ABOUT_OBS_WEB_URL) }, modifier = Modifier.clickable { open(ABOUT_OBS_WEB_URL) })
            ListItem(headlineContent = { Text(stringResource(R.string.about_icon_credit)) })
            ListItem(headlineContent = { Text(stringResource(R.string.about_not_affiliated), color = MaterialTheme.colorScheme.onSurfaceVariant) })
            Text(stringResource(R.string.about_oss_licenses), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            OSS_DEPENDENCIES.forEach { dep ->
                ListItem(headlineContent = { Text(dep.name) }, supportingContent = { Text(stringResource(R.string.about_dep_meta, dep.version) + "\n" + dep.url) }, modifier = Modifier.clickable { open(dep.url) })
            }
            ListItem(headlineContent = { Text(stringResource(R.string.about_view_apache)) }, modifier = Modifier.clickable { license = "apache2" })
        }
    }
    license?.let { which ->
        LicenseDialog(
            title = stringResource(if (which == "gpl3") R.string.about_gpl_title else R.string.about_apache_title),
            resId = if (which == "gpl3") R.raw.license_gpl3 else R.raw.license_apache2, onDismiss = { license = null },
        )
    }
}

@Composable
private fun LicenseDialog(title: String, @RawRes resId: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text by produceState<String?>(null, resId) {
        value = withContext(Dispatchers.IO) { context.resources.openRawResource(resId).bufferedReader().use { it.readText() } }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            val loaded = text
            if (loaded == null) Box(Modifier.heightIn(max = 420.dp).fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
            else Text(loaded, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()))
        },
        confirmButton = { TextButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.about_close)) } },
    )
}

@Suppress("DEPRECATION")
private fun appVersion(context: Context): String = try { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() } catch (e: PackageManager.NameNotFoundException) { "" }
