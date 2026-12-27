package io.github.somecomputerguy.obsremote.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.hostOfUrl
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: AppViewModel) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val sceneState by viewModel.scenes.collectAsStateWithLifecycle()
    val displaySceneState by viewModel.displayScenes.collectAsStateWithLifecycle()
    val holdMode by viewModel.holdMode.collectAsStateWithLifecycle()
    val keepScreenOn by viewModel.keepScreenOn.collectAsStateWithLifecycle()
    val view = LocalView.current
    val screenOn = shouldKeepScreenOn(keepScreenOn, connection)
    DisposableEffect(view, screenOn) {
        view.keepScreenOn = screenOn
        onDispose { view.keepScreenOn = false }
    }
    val holdDelayMs by viewModel.holdDelayMs.collectAsStateWithLifecycle()
    val previewEnabled by viewModel.previewEnabled.collectAsStateWithLifecycle()
    val saved by viewModel.savedSettings.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val shouldBeConnected by viewModel.shouldBeConnected.collectAsStateWithLifecycle()
    val scenesLoaded by viewModel.scenesLoaded.collectAsStateWithLifecycle()
    val previewStale by viewModel.previewStale.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val host = (draft ?: saved)?.url?.let(::hostOfUrl)
    val texts = mainStatusTexts(connection, shouldBeConnected, (draft ?: saved) != null, scenesLoaded, previewStale, (draft ?: saved)?.passwordUnreadable == true)
    val statusText = when (texts.status) {
        StatusKind.Connecting -> stringResource(R.string.status_connecting)
        StatusKind.Connected ->
            if (host.isNullOrEmpty()) stringResource(R.string.status_connected_generic)
            else stringResource(R.string.status_connected, host)
        StatusKind.Reconnecting -> stringResource(R.string.status_reconnecting)
        StatusKind.NotConnected -> stringResource(R.string.not_connected)
        StatusKind.CantConnect -> stringResource(R.string.status_cant_connect)
    }
    val context = LocalContext.current
    val localNetworkBlocked = localNetworkBlocked(connection, Build.VERSION.SDK_INT) {
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }
    val bannerMessage = when (texts.banner) {
        BannerKind.None -> null
        BannerKind.FailedDetail -> texts.bannerDetail
        BannerKind.NotConnected -> stringResource(R.string.not_connected)
    }
    val userDisconnected = texts.userDisconnected
    val emptyText = when (texts.empty) {
        PlaceholderKind.Empty -> ""
        PlaceholderKind.LoadingScenes -> stringResource(R.string.loading_scenes)
        PlaceholderKind.NoScenes -> stringResource(R.string.no_scenes)
        PlaceholderKind.NoPreview -> ""
    }
    val previewPlaceholder = when (texts.preview) {
        PlaceholderKind.Empty -> ""
        PlaceholderKind.LoadingScenes -> ""
        PlaceholderKind.NoScenes -> ""
        PlaceholderKind.NoPreview -> stringResource(R.string.no_preview)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        Text(
                            statusText, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { contentDescription = statusText; liveRegion = LiveRegionMode.Polite },
                        )
                    }
                },
                actions = {
                    if (shouldBeConnected) {
                        TextButton(onClick = { viewModel.disconnect() }, Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.disconnect))
                        }
                    }
                    IconButton(onClick = { viewModel.openSettings() }) {
                        Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                    }
                    var menuExpanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more_options))
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.keep_screen_on)) },
                                trailingIcon = { Checkbox(checked = keepScreenOn, onCheckedChange = null) },
                                onClick = { viewModel.setKeepScreenOn(!keepScreenOn) },
                                modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = ToggleableState(keepScreenOn) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.about_title)) },
                                onClick = { menuExpanded = false; viewModel.openAbout() },
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().padding(innerPadding)) {
            if (localNetworkBlocked) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.net_permission_denied), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
                        }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.net_permission_allow)) }
                    }
                }
            } else if (bannerMessage != null) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            cantConnectText(bannerMessage, stringResource(R.string.cant_connect_prefix)), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                        )
                        if (texts.bannerRetry) {
                            TextButton(onClick = { viewModel.retry() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
                        }
                        TextButton(onClick = { viewModel.openSettings() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings)) }
                    }
                }
            }
            if (texts.passwordUnreadableBanner) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.password_unreadable), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        TextButton(onClick = { viewModel.openSettings() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings)) }
                    }
                }
            }
            if (userDisconnected) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.status_disconnected), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        TextButton(onClick = { viewModel.retry() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.connect)) }
                        TextButton(onClick = { viewModel.openSettings() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.settings)) }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val previewCap = if (maxWidth > maxHeight) Dp.Unspecified else maxHeight * 0.45f
                val previewPane: @Composable (Modifier) -> Unit = { mod ->
                    PreviewPane(sceneState.programScene, viewModel.preview, viewModel::reportPreviewWidth, mod, previewCap, previewStale, previewPlaceholder)
                }
                val sceneGrid: @Composable (Modifier) -> Unit = { mod ->
                    if (holdMode) {
                        SceneList(
                            scenes = displaySceneState.scenes,
                            programScene = displaySceneState.programScene,
                            enabled = connection is ConnectionState.Connected,
                            onSceneClick = viewModel::setProgramScene,
                            onOrderChanged = viewModel::onSceneOrderChanged,
                            modifier = mod,
                            emptyText = emptyText,
                            holdDelayMs = holdDelayMs,
                        )
                    } else {
                        SceneGrid(sceneState.scenes, sceneState.programScene, connection is ConnectionState.Connected, viewModel::setProgramScene, gridState, mod, emptyText)
                    }
                }
                if (maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize()) {
                        if (previewEnabled) previewPane(Modifier.weight(1f))
                        sceneGrid(Modifier.weight(1f))
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        if (previewEnabled) previewPane(Modifier.fillMaxWidth())
                        sceneGrid(Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewPane(
    label: String?,
    previewFlow: StateFlow<ImageBitmap?>,
    onWidthPx: (Int) -> Unit,
    modifier: Modifier = Modifier,
    maxPreviewHeight: Dp = Dp.Unspecified,
    stale: Boolean = false,
    placeholder: String = "",
) {
    val preview by previewFlow.collectAsStateWithLifecycle()
    val frame = preview
    Column(modifier.padding(12.dp)) {
        Text(stringResource(R.string.program_label, label ?: "-"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        val aspect = frame?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height } ?: (16f / 9f)
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val cap = if (maxPreviewHeight != Dp.Unspecified) maxPreviewHeight else maxHeight
            val boxHeight = minOf(maxWidth / aspect, cap)
            val boxWidth = minOf(maxWidth, boxHeight * aspect)
            Box(
                Modifier.width(boxWidth).height(boxHeight).background(MaterialTheme.colorScheme.surfaceVariant)
                    .onSizeChanged { onWidthPx(it.width) },
                contentAlignment = Alignment.Center,
            ) {
                if (frame != null && label != null) {
                    Image(frame, stringResource(R.string.preview_description), Modifier.fillMaxSize().alpha(if (stale) 0.35f else 1f), contentScale = ContentScale.Fit)
                    if (stale) Text(
                        stringResource(R.string.preview_paused), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                } else Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SceneGrid(scenes: List<String>, programScene: String?, enabled: Boolean, onSceneClick: (String) -> Unit, gridState: LazyGridState, modifier: Modifier = Modifier, emptyText: String = "") {
    if (scenes.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(140.dp), state = gridState, contentPadding = PaddingValues(12.dp), modifier = modifier) {
        items(scenes, key = { it }) { name ->
            val buttonModifier = Modifier.padding(4.dp).heightIn(min = 48.dp)
            if (name == programScene) {
                val liveText = stringResource(R.string.live)
                Surface(
                    color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = buttonModifier.semantics(mergeDescendants = true) { selected = true; stateDescription = liveText },
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(name, modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                        Text(liveText, style = MaterialTheme.typography.labelSmall)
                    }
                }
            } else {
                OutlinedButton(onClick = { onSceneClick(name) }, enabled = enabled, modifier = buttonModifier) {
                    Text(name)
                }
            }
        }
    }
}

internal fun cantConnectText(message: String, prefix: String = "Can't connect"): String =
    if (message.startsWith(prefix)) message else "$prefix: $message"

internal enum class StatusKind { Connecting, Connected, Reconnecting, NotConnected, CantConnect }
// An auth failure means OBS was reached, so the network is not what is blocking.
internal fun localNetworkBlocked(connection: ConnectionState, sdk: Int, granted: () -> Boolean): Boolean =
    connection is ConnectionState.Failed && !connection.authFailed && sdk >= Build.VERSION_CODES.CINNAMON_BUN && !granted()

internal enum class BannerKind { None, FailedDetail, NotConnected }
internal enum class PlaceholderKind { Empty, LoadingScenes, NoScenes, NoPreview }

internal data class MainStatusTexts(
    val status: StatusKind,
    val banner: BannerKind,
    val bannerDetail: String?,
    val bannerRetry: Boolean,
    val userDisconnected: Boolean,
    val passwordUnreadableBanner: Boolean,
    val empty: PlaceholderKind,
    val preview: PlaceholderKind,
)

internal fun mainStatusTexts(
    connection: ConnectionState,
    shouldBeConnected: Boolean,
    hasTarget: Boolean,
    scenesLoaded: Boolean,
    previewStale: Boolean,
    passwordUnreadable: Boolean = false,
): MainStatusTexts {
    val status = when (connection) {
        is ConnectionState.Connecting -> StatusKind.Connecting
        is ConnectionState.Connected -> StatusKind.Connected
        is ConnectionState.Failed -> StatusKind.CantConnect
        is ConnectionState.Disconnected -> if (shouldBeConnected) StatusKind.Reconnecting else StatusKind.NotConnected
    }
    // Unreadable password cannot connect (retry is a no-op), so suppress that banner.
    val unreadableBanner = passwordUnreadable && connection is ConnectionState.Disconnected
    val banner = when {
        unreadableBanner -> BannerKind.None
        connection is ConnectionState.Failed -> BannerKind.FailedDetail
        connection is ConnectionState.Disconnected && shouldBeConnected -> BannerKind.NotConnected
        else -> BannerKind.None
    }
    val connected = connection is ConnectionState.Connected
    // Retry would replay the same password and fail again; other failures keep Retry.
    val passwordAuthFailed = (connection as? ConnectionState.Failed)?.let { it.authFailed && isPasswordAuthError(it.message) } == true
    return MainStatusTexts(
        status = status,
        banner = banner,
        bannerDetail = (connection as? ConnectionState.Failed)?.takeIf { banner == BannerKind.FailedDetail }?.message,
        bannerRetry = banner != BannerKind.None && !passwordAuthFailed,
        userDisconnected = !unreadableBanner && !shouldBeConnected && hasTarget && connection is ConnectionState.Disconnected,
        passwordUnreadableBanner = unreadableBanner,
        empty = when {
            connected && !scenesLoaded -> PlaceholderKind.LoadingScenes
            connected -> PlaceholderKind.NoScenes
            else -> PlaceholderKind.Empty
        },
        preview = when {
            connected && scenesLoaded && previewStale -> PlaceholderKind.NoPreview
            else -> PlaceholderKind.Empty
        },
    )
}

internal fun shouldKeepScreenOn(settingOn: Boolean, connection: ConnectionState): Boolean =
    settingOn && connection is ConnectionState.Connected
