package com.j2team.fileserver

import android.app.LocaleManager
import android.content.Context
import android.content.ContentResolver
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.LocaleList
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.j2team.fileserver.core.model.ServerProfile
import com.j2team.fileserver.core.network.Endpoint
import com.j2team.fileserver.core.session.LoginRequiredException
import com.j2team.fileserver.core.session.SessionRepository
import com.j2team.fileserver.core.ui.FileServerTheme
import com.j2team.fileserver.core.ui.AppIcons
import com.j2team.fileserver.feature.browser.BrowserPath
import com.j2team.fileserver.feature.browser.BrowserScreen
import com.j2team.fileserver.feature.servers.ServerStore
import com.j2team.fileserver.feature.settings.AppSettings
import com.j2team.fileserver.feature.settings.AppTheme
import com.j2team.fileserver.feature.settings.AppLanguage
import com.j2team.fileserver.feature.settings.FolderIconSet
import com.j2team.fileserver.feature.settings.SettingsScreen
import com.j2team.fileserver.feature.settings.SettingsStore
import com.j2team.fileserver.feature.serversettings.ServerSettingsScreen
import com.j2team.fileserver.feature.sync.FolderSyncService
import com.j2team.fileserver.feature.transfers.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            super.attachBaseContext(newBase)
            return
        }
        val language = SettingsStore(newBase).read().language
        val config = Configuration(newBase.resources.configuration).apply { setLocale(Locale.forLanguageTag(language.languageTag)) }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) applyLanguage(SettingsStore(this).read().language)
        setContent {
            FileServerApp(
                serverStore = ServerStore(this),
                settingsStore = SettingsStore(this),
                transferStore = (application as FileServerApp).transferStore,
                sessionRepository = (application as FileServerApp).sessionRepository,
                onLanguageChanged = ::applyLanguage,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        FolderSyncService.refresh(this)
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            (application as FileServerApp).sessionRepository.clearProcessSession()
        }
        super.onDestroy()
    }

    private fun applyLanguage(language: AppLanguage) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(language.languageTag)
        } else recreate()
    }
}

private enum class Screen { Servers, AddServer, Login, Browser, Transfers, Settings, ServerSettings }

@Composable
private fun FileServerApp(
    serverStore: ServerStore,
    settingsStore: SettingsStore,
    transferStore: TransferStore,
    sessionRepository: SessionRepository,
    onLanguageChanged: (AppLanguage) -> Unit,
) {
    var settings by remember { mutableStateOf(settingsStore.read()) }
    val dark = when (settings.theme) {
        AppTheme.System -> androidx.compose.foundation.isSystemInDarkTheme()
        AppTheme.Light -> false
        AppTheme.Dark -> true
    }
    FileServerTheme(darkTheme = dark) {
        var screenName by rememberSaveable { mutableStateOf(Screen.Servers.name) }
        val screen = Screen.valueOf(screenName)
        var profiles by remember { mutableStateOf(serverStore.all()) }
        var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
        var editingServerId by rememberSaveable { mutableStateOf<String?>(null) }
        var browserPath by rememberSaveable { mutableStateOf("/") }
        var transfersReturnScreenName by rememberSaveable { mutableStateOf(Screen.Servers.name) }
        val selected = profiles.firstOrNull { it.id == selectedId }
        val editingProfile = profiles.firstOrNull { it.id == editingServerId }
        var connectionError by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val transferCoordinator = remember(selected?.id) {
            selected?.let { TransferCoordinator(context.applicationContext, transferStore, sessionRepository, it) }
        }

        Surface(
            Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                when (screen) {
                Screen.Servers -> ServersScreen(
                    profiles = profiles,
                    folderIconSet = settings.folderIconSet,
                    sessionRepository = sessionRepository,
                    onAdd = {
                        editingServerId = null
                        screenName = Screen.AddServer.name
                    },
                    error = connectionError,
                    onOpen = { profile ->
                        connectionError = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { sessionRepository.open(profile) }
                            result.onSuccess {
                                selectedId = it.profile.id
                                browserPath = BrowserPath.normalize(it.profile.basePath)
                                screenName = Screen.Browser.name
                            }.onFailure {
                                if (it is LoginRequiredException) {
                                    selectedId = profile.id
                                    screenName = Screen.Login.name
                                } else {
                                    connectionError = it.message
                                }
                            }
                        }
                    },
                    onEdit = { profile ->
                        editingServerId = profile.id
                        screenName = Screen.AddServer.name
                    },
                    onDelete = {
                        sessionRepository.clear(it.id)
                        serverStore.delete(it.id)
                        profiles = serverStore.all()
                    },
                    onSettings = { screenName = Screen.Settings.name },
                )
                Screen.AddServer -> ServerEditorScreen(
                    existing = editingProfile,
                    onBack = {
                        editingServerId = null
                        screenName = Screen.Servers.name
                    },
                    onSave = { raw, name ->
                        Endpoint.normalize(raw).onSuccess { normalized ->
                            val current = editingProfile
                            if (current == null) {
                                serverStore.create(
                                    name.ifBlank { "${normalized.host}:${normalized.port}" },
                                    normalized.scheme,
                                    normalized.host,
                                    normalized.port,
                                    normalized.basePath,
                                )
                            } else {
                                val updated = current.copy(
                                    displayName = name.ifBlank { "${normalized.host}:${normalized.port}" },
                                    scheme = normalized.scheme,
                                    host = normalized.host,
                                    port = normalized.port,
                                    basePath = normalized.basePath.ifBlank { "/" },
                                )
                                if (updated.endpoint != current.endpoint) {
                                    sessionRepository.clear(current.id)
                                }
                                serverStore.save(updated)
                            }
                            profiles = serverStore.all()
                            editingServerId = null
                            screenName = Screen.Servers.name
                        }
                    },
                )
                Screen.Login -> LoginScreen(
                    profile = selected,
                    sessionRepository = sessionRepository,
                    onBack = { screenName = Screen.Servers.name },
                    onConnected = {
                        browserPath = BrowserPath.normalize(selected?.basePath ?: "/")
                        screenName = Screen.Browser.name
                    },
                )
                Screen.Browser -> BrowserScreen(
                    profile = selected,
                    settings = settings,
                    transferStore = transferStore,
                    transferCoordinator = transferCoordinator,
                    sessionRepository = sessionRepository,
                    initialPath = browserPath,
                    onPathChanged = { browserPath = it },
                    onBack = { screenName = Screen.Servers.name },
                    onTransfers = {
                        transfersReturnScreenName = Screen.Browser.name
                        screenName = Screen.Transfers.name
                    },
                    onServerSettings = { screenName = Screen.ServerSettings.name },
                )
                Screen.Transfers -> TransfersScreen(transferStore, transferCoordinator) {
                    screenName = transfersReturnScreenName
                }
                Screen.ServerSettings -> ServerSettingsScreen(
                    profile = selected,
                    repository = sessionRepository,
                    onBack = { screenName = Screen.Browser.name },
                    onOpenRemoteFolder = {
                        browserPath = BrowserPath.normalize(it)
                        screenName = Screen.Browser.name
                    },
                    folderIconSet = settings.folderIconSet,
                )
                Screen.Settings -> SettingsScreen(
                    settings = settings,
                    onBack = { screenName = Screen.Servers.name },
                    onTransfers = {
                        transfersReturnScreenName = Screen.Settings.name
                        screenName = Screen.Transfers.name
                    },
                    onChanged = { updated ->
                        val languageChanged = settings.language != updated.language
                        settings = updated
                        settingsStore.save(updated)
                        if (languageChanged) onLanguageChanged(updated.language)
                    },
                )
                }
            }
        }
    }
}

@Composable
internal fun AppBar(
    title: String,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                TextButton(onClick = onBack, modifier = Modifier.size(48.dp), contentPadding = PaddingValues(0.dp)) {
                    Text("‹", style = MaterialTheme.typography.headlineMedium)
                }
            }
            leading?.invoke()
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            action?.invoke()
        }
    }
}

@Composable
private fun ServersScreen(
    profiles: List<ServerProfile>,
    folderIconSet: FolderIconSet,
    sessionRepository: SessionRepository,
    error: String?,
    onAdd: () -> Unit,
    onOpen: (ServerProfile) -> Unit,
    onEdit: (ServerProfile) -> Unit,
    onDelete: (ServerProfile) -> Unit,
    onSettings: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        AppBar(stringResource(R.string.app_name), leading = {
            Image(painterResource(folderIconResource(folderIconSet)), contentDescription = null, modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(10.dp))
        }, action = {
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(AppIcons.Settings), contentDescription = stringResource(R.string.settings))
            }
        })
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Text(
                stringResource(R.string.your_servers),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 16.dp),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (profiles.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(
                            painterResource(folderIconResource(folderIconSet)),
                            contentDescription = null,
                            modifier = Modifier.size(72.dp),
                            alpha = 0.72f,
                        )
                        Text(
                            stringResource(R.string.server_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(profiles, key = { it.id }) { profile ->
                        ServerCard(profile, folderIconSet, sessionRepository, { onOpen(profile) }, { onEdit(profile) }, { onDelete(profile) })
                    }
                }
            }
            Button(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp).height(56.dp),
                shape = RoundedCornerShape(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("+", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.add_server), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun ServerCard(
    profile: ServerProfile,
    folderIconSet: FolderIconSet,
    sessionRepository: SessionRepository,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var online by remember(profile.endpoint) { mutableStateOf(false) }
    LaunchedEffect(profile.endpoint) {
        online = withContext(Dispatchers.IO) { sessionRepository.isReachable(profile) }
    }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(112.dp),
        shape = RoundedCornerShape(16.dp),
        border = CardDefaults.outlinedCardBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.fillMaxSize().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(folderIconResource(folderIconSet)), contentDescription = null, modifier = Modifier.size(48.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(profile.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(profile.endpoint.removeSuffix("/"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Surface(shape = RoundedCornerShape(50), color = if (online) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error) {
                Text(stringResource(if (online) R.string.online else R.string.offline), color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
            Box {
                TextButton(onClick = { menu = true }, modifier = Modifier.size(52.dp), contentPadding = PaddingValues(0.dp)) {
                    Text("⋮", style = MaterialTheme.typography.headlineMedium)
                }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                    modifier = Modifier.width(116.dp),
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.edit), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                        onClick = { menu = false; onEdit() },
                        modifier = Modifier.height(40.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                        onClick = { menu = false; onDelete() },
                        modifier = Modifier.height(40.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerEditorScreen(
    existing: ServerProfile?,
    onBack: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var endpoint by remember(existing?.id) { mutableStateOf(existing?.endpoint?.removeSuffix("/") ?: "") }
    var name by remember(existing?.id) { mutableStateOf(existing?.displayName ?: "") }
    var error by remember(existing?.id) { mutableStateOf<String?>(null) }
    val invalidUrlMessage = stringResource(R.string.invalid_url)
    Column(Modifier.fillMaxSize()) {
        AppBar(stringResource(if (existing == null) R.string.add_server else R.string.edit_server), onBack)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                endpoint, { endpoint = it; error = null },
                label = { Text(stringResource(R.string.server_address)) },
                placeholder = { Text("http://192.168.1.10:8080") },
                modifier = Modifier.fillMaxWidth().height(64.dp), singleLine = true, shape = RoundedCornerShape(12.dp),
            )
            OutlinedTextField(
                name, { name = it },
                label = { Text(stringResource(R.string.display_name)) },
                modifier = Modifier.fillMaxWidth().height(64.dp), singleLine = true, shape = RoundedCornerShape(12.dp),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    Endpoint.normalize(endpoint).fold(
                        onSuccess = { onSave(endpoint, name) },
                        onFailure = { error = it.message ?: invalidUrlMessage },
                    )
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(18.dp),
            ) { Text(stringResource(if (existing == null) R.string.save_server else R.string.save)) }
        }
    }
}

internal fun isInvalidCredentialsError(error: Throwable): Boolean =
    error.message.orEmpty().let { message ->
        message.contains("(401)") || message.contains("(403)")
    }

@Composable
internal fun LoginScreen(
    profile: ServerProfile?,
    sessionRepository: SessionRepository,
    onBack: () -> Unit,
    onConnected: () -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val invalidCredentialsMessage = stringResource(R.string.invalid_credentials)
    Column(Modifier.fillMaxSize()) {
        AppBar(stringResource(R.string.sign_in), onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(20.dp))
            Image(painterResource(R.drawable.server_icon), contentDescription = null, modifier = Modifier.size(88.dp))
            Text(profile?.displayName ?: stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Text(profile?.endpoint.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(username, { username = it }, label = { Text(stringResource(R.string.username)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp), singleLine = true, shape = RoundedCornerShape(12.dp))
            OutlinedTextField(
                password, { password = it }, label = { Text(stringResource(R.string.password)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp), singleLine = true,
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(), shape = RoundedCornerShape(12.dp),
                trailingIcon = { IconButton(onClick = { passwordVisible = !passwordVisible }) { Icon(painterResource(if (passwordVisible) AppIcons.VisibilityOff else AppIcons.Visibility), contentDescription = stringResource(if (passwordVisible) R.string.hide_password else R.string.show_password)) } },
            )
            if (profile?.scheme == "http") Text(stringResource(R.string.http_warning), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    val current = profile ?: return@Button
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            sessionRepository.login(current, username, password.toCharArray())
                        }
                        busy = false
                        result.onSuccess { onConnected() }.onFailure {
                            error = if (isInvalidCredentialsError(it)) {
                                invalidCredentialsMessage
                            } else {
                                it.message
                            }
                        }
                    }
                },
                enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(18.dp),
            ) { Text(if (busy) stringResource(R.string.connecting) else stringResource(R.string.sign_in)) }
        }
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_048_576 -> "%.1f KB".format(bytes / 1_024.0)
    bytes < 1_073_741_824 -> "%.1f MB".format(bytes / 1_048_576.0)
    else -> "%.1f GB".format(bytes / 1_073_741_824.0)
}

internal fun folderIconResource(set: FolderIconSet): Int = when (set) {
    FolderIconSet.Classic -> AppIcons.FolderClassic
    FolderIconSet.Color -> AppIcons.FolderColor
    FolderIconSet.Outline -> AppIcons.FolderOutline
}

internal fun copyToDownloadTree(resolver: ContentResolver, treeUri: String, source: File, name: String) {
    val tree = Uri.parse(treeUri)
    val treeDocument = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    var destination: Uri? = null
    try {
        destination = DocumentsContract.createDocument(resolver, treeDocument, "application/octet-stream", name)
            ?: throw IOException("Provider did not create destination")
        resolver.openOutputStream(destination, "w")?.use { output ->
            source.inputStream().use { input -> input.copyTo(output) }
        } ?: throw IOException("Provider did not open destination")
    } catch (error: Throwable) {
        destination?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        throw error
    }
}
