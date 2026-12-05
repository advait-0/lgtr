package personal.lgremote

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import personal.lgremote.protocol.RemoteKey

class MainActivity : ComponentActivity() {
    private val model: RemoteViewModel by viewModels()

    private var afterGrant: () -> Unit = {}

    private val localNetworkPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (missingPermissions().isEmpty()) afterGrant()
        else model.report("Allow access to devices on your local network, then try again.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startsDark = TvStore(this).darkTheme
        enableEdgeToEdge(
            statusBarStyle = barStyle(startsDark),
            navigationBarStyle = barStyle(startsDark),
        )
        window.decorView.setBackgroundColor(if (startsDark) 0xFF202124.toInt() else 0xFFFFFFFF.toInt())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val state by model.state.collectAsState()
            val view = LocalView.current
            SideEffect {
                val activityWindow = (view.context as Activity).window
                WindowCompat.getInsetsController(activityWindow, view).apply {
                    isAppearanceLightStatusBars = !state.darkTheme
                    isAppearanceLightNavigationBars = !state.darkTheme
                }
                activityWindow.decorView.setBackgroundColor(
                    if (state.darkTheme) 0xFF202124.toInt() else 0xFFFFFFFF.toInt(),
                )
            }
            MaterialTheme(colorScheme = if (state.darkTheme) DarkColors else LightColors) {
                RemoteApp(
                    model = model,
                    onScan = { runWithLocalNetwork { model.scan() } },
                    onManual = { address -> runWithLocalNetwork { model.addManual(address) } },
                )
            }
        }
    }

    private fun runWithLocalNetwork(action: () -> Unit) {
        val missing = missingPermissions()
        if (missing.isEmpty()) action()
        else {
            afterGrant = action
            localNetworkPermission.launch(missing)
        }
    }

    private fun missingPermissions(): Array<String> {
        val missing = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.NEARBY_WIFI_DEVICES)) {
            missing += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (permissionExists(Manifest.permission.ACCESS_LOCAL_NETWORK) &&
            !granted(Manifest.permission.ACCESS_LOCAL_NETWORK)
        ) {
            missing += Manifest.permission.ACCESS_LOCAL_NETWORK
        }
        return missing.toTypedArray()
    }

    private fun granted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun permissionExists(permission: String): Boolean {
        return try {
            packageManager.getPermissionInfo(permission, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}

private fun barStyle(dark: Boolean): SystemBarStyle {
    val transparent = android.graphics.Color.TRANSPARENT
    return if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8F0FE),
    onPrimaryContainer = Color(0xFF174EA6),
    secondary = Color(0xFF5F6368),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8F0FE),
    onSecondaryContainer = Color(0xFF174EA6),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF202124),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF202124),
    surfaceVariant = Color(0xFFE8EAED),
    onSurfaceVariant = Color(0xFF5F6368),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F3F4),
    surfaceContainer = Color(0xFFE8EAED),
    surfaceContainerHigh = Color(0xFFF1F3F4),
    surfaceContainerHighest = Color(0xFFE8EAED),
    outline = Color(0xFFDADCE0),
    outlineVariant = Color(0xFFE8EAED),
    error = Color(0xFFE23B32),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFE23B32),
    onErrorContainer = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF394457),
    onPrimaryContainer = Color(0xFFD2E3FC),
    secondary = Color(0xFF9AA0A6),
    onSecondary = Color(0xFF202124),
    secondaryContainer = Color(0xFF394457),
    onSecondaryContainer = Color(0xFFD2E3FC),
    background = Color(0xFF202124),
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF202124),
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF3C4043),
    onSurfaceVariant = Color(0xFF9AA0A6),
    surfaceContainerLowest = Color(0xFF17181B),
    surfaceContainerLow = Color(0xFF282A2D),
    surfaceContainer = Color(0xFF2D2F31),
    surfaceContainerHigh = Color(0xFF3C4043),
    surfaceContainerHighest = Color(0xFF44474A),
    outline = Color(0xFF5F6368),
    outlineVariant = Color(0xFF3C4043),
    error = Color(0xFFE23B32),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFE23B32),
    onErrorContainer = Color(0xFFFFFFFF),
)

private val Wide = Modifier.fillMaxWidth().height(48.dp)

@Composable
private fun Page(
    padding: PaddingValues,
    centered: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(padding)
            .consumeWindowInsets(padding)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun RemoteApp(model: RemoteViewModel, onScan: () -> Unit, onManual: (String) -> Unit) {
    val state by model.state.collectAsState()
    val screen = state.screen
    BackHandler(enabled = screen != Screen.Scan) { model.closeRemote() }
    when (screen) {
        Screen.Scan -> ScanScreen(state, onScan, onManual, model)
        is Screen.Pair -> PairScreen(state, screen.tv, model)
        is Screen.Remote -> RemoteScreen(state, screen.tv, model)
    }
}

@Composable
private fun ScanScreen(
    state: UiState,
    onScan: () -> Unit,
    onManual: (String) -> Unit,
    model: RemoteViewModel,
) {
    var address by remember { mutableStateOf("") }
    var enteringAddress by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    val saved = state.saved
    val others = state.devices.filter { it.host != saved?.host }
    val hasTv = saved != null || others.isNotEmpty()
    RemoteScaffold(
        title = "LGTR",
        actions = {
            IconButton(
                onClick = { model.setDarkTheme(!state.darkTheme) },
                modifier = Modifier.clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = if (state.darkTheme) "Switch to light theme" else "Switch to dark theme"
                },
            ) {
                ThemeGlyph(dark = state.darkTheme, tint = MaterialTheme.colorScheme.onSurface)
            }
        },
    ) { padding ->
        Page(padding) {
            if (!hasTv && !state.scanning) {
                Text(
                    "Search this Wi-Fi for the TV.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            val status = state.message.takeIf { message ->
                message.isNotBlank() &&
                    !message.startsWith("Found ") &&
                    !message.startsWith("This is") &&
                    !message.startsWith("This TV") &&
                    (state.scanning || !hasTv || message.startsWith("Nothing") ||
                        message.startsWith("Could not") || message.startsWith("No TV") ||
                        message.startsWith("Enter "))
            }
            if (status != null) {
                Text(status, style = MaterialTheme.typography.bodyMedium)
            }
            saved?.let { tv ->
                TvCard(
                    title = tv.name,
                    host = tv.host,
                    detail = "Open",
                    highlighted = true,
                    onClick = model::openSaved,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = model::reconnect, modifier = Modifier.weight(1f).height(48.dp)) {
                        Text("Reconnect")
                    }
                    TextButton(
                        onClick = { confirmForget = true },
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Forget") }
                }
            }
            if (confirmForget) {
                AlertDialog(
                    onDismissRequest = { confirmForget = false },
                    title = { Text("Forget this TV?") },
                    text = { Text("The next connection will ask for a new pairing code.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmForget = false
                            model.forget()
                        }) { Text("Forget") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmForget = false }) { Text("Cancel") }
                    },
                )
            }
            others.forEach { tv ->
                TvCard(
                    title = tv.name,
                    host = tv.host,
                    detail = "Pair",
                    highlighted = false,
                    onClick = { model.open(tv) },
                )
            }
            val searchLabel = if (state.scanning) "Searching" else if (hasTv) "Search again" else "Search"
            if (hasTv) {
                FilledTonalButton(onClick = onScan, enabled = !state.scanning, modifier = Wide) { Text(searchLabel) }
            } else {
                Button(onClick = onScan, enabled = !state.scanning, modifier = Wide) { Text(searchLabel) }
            }
            if (!enteringAddress) {
                TextButton(
                    onClick = { enteringAddress = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Enter an address") }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("TV address") },
                            placeholder = { Text("192.168.0.20") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { onManual(address) }),
                        )
                        Button(
                            onClick = { onManual(address) },
                            enabled = !state.scanning && address.isNotBlank(),
                            modifier = Wide,
                        ) { Text("Connect") }
                        TextButton(
                            onClick = { enteringAddress = false },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Cancel") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TvCard(
    title: String,
    host: String,
    detail: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = if (highlighted) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    } else {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        )
    }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), colors = colors) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(host, style = MaterialTheme.typography.bodyMedium)
                Text(detail, style = MaterialTheme.typography.labelMedium)
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun PairScreen(state: UiState, tv: FoundTv, model: RemoteViewModel) {
    RemoteScaffold(title = tv.name, subtitle = "Pairing", onBack = model::closeRemote) { padding ->
        Page(padding) {
            if (state.message.isNotBlank()) {
                Text(state.message, style = MaterialTheme.typography.bodyLarge)
            }
            CodeSlots(state.code)
            DigitPad(onDigit = model::typeCode, onBackspace = model::backspaceCode)
            Button(onClick = model::submitCode, enabled = state.code.length == 6, modifier = Wide) { Text("Pair") }
            TextButton(onClick = model::showCodeAgain, modifier = Modifier.fillMaxWidth()) {
                Text("Show the code again")
            }
        }
    }
}

@Composable
private fun CodeSlots(code: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        repeat(6) { index ->
            val digit = code.getOrNull(index)?.toString().orEmpty()
            val filled = digit.isNotEmpty()
            val current = index == code.length
            Surface(
                modifier = Modifier
                    .size(width = 48.dp, height = 64.dp)
                    .then(
                        if (current) {
                            Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp))
                        } else {
                            Modifier
                        },
                    ),
                shape = RoundedCornerShape(16.dp),
                color = if (filled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        digit.ifEmpty { "" },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteScreen(state: UiState, tv: FoundTv, model: RemoteViewModel) {
    var numbers by remember { mutableStateOf(false) }
    val status = state.message.takeIf { it.isNotBlank() && it != tv.name }
    RemoteScaffold(
        title = tv.name,
        subtitle = "NetCast",
        onBack = model::closeRemote,
    ) { padding ->
        Page(padding, centered = true) {
            if (status != null) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (state.needsReconnect) {
                Button(
                    onClick = model::reconnect,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Reconnect") }
                TextButton(onClick = model::forget) { Text("Forget this TV") }
            }
            RemoteButton(
                label = "Power",
                description = "Power",
                onPress = { model.press(RemoteKey.POWER) },
                modifier = Modifier.size(width = 148.dp, height = 48.dp),
                container = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = CircleShape,
            )
            DirectionPad(model)
            Row(
                modifier = Modifier.fillMaxWidth().height(136.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Rocker(
                    title = "Volume",
                    up = RemoteKey.VOL_UP,
                    down = RemoteKey.VOL_DOWN,
                    model = model,
                    modifier = Modifier.weight(0.85f).fillMaxHeight(),
                )
                Column(
                    Modifier.weight(1.3f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteKeyButton("Back", RemoteKey.BACK, model, Modifier.weight(1f), expand = true)
                        RemoteKeyButton("Home", RemoteKey.HOME, model, Modifier.weight(1f), expand = true)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RemoteKeyButton("Mute", RemoteKey.MUTE, model, Modifier.weight(1f), expand = true)
                        RemoteKeyButton("Exit", RemoteKey.EXIT, model, Modifier.weight(1f), expand = true)
                    }
                }
                Rocker(
                    title = "Channel",
                    up = RemoteKey.CH_UP,
                    down = RemoteKey.CH_DOWN,
                    model = model,
                    modifier = Modifier.weight(0.85f).fillMaxHeight(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RemoteKeyButton("Input", RemoteKey.INPUT, model, Modifier.weight(1f))
                RemoteKeyButton("Settings", RemoteKey.MENU, model, Modifier.weight(1f))
                FilledTonalButton(
                    onClick = { numbers = !numbers },
                    modifier = Modifier.weight(1.4f).height(48.dp),
                ) { Text(if (numbers) "Hide numbers" else "Numbers") }
            }
            if (numbers) {
                DigitPad(
                    onDigit = { digit -> model.press(numberKey(digit)) },
                    onBackspace = { model.press(RemoteKey.BACK) },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    Triple("Red", Color(0xFFE23B32), Color.White) to RemoteKey.RED,
                    Triple("Green", Color(0xFF1E9E57), Color.White) to RemoteKey.GREEN,
                    Triple("Yellow", Color(0xFFF2C200), Color(0xFF3C3000)) to RemoteKey.YELLOW,
                    Triple("Blue", Color(0xFF1A73E8), Color.White) to RemoteKey.BLUE,
                ).forEach { (look, key) ->
                    RemoteButton(
                        label = look.first,
                        description = look.first,
                        onPress = { model.press(key) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        container = look.second,
                        contentColor = look.third,
                        shape = CircleShape,
                        textStyle = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    Triple("Rewind", RemoteKey.REWIND, RewindIcon),
                    Triple("Pause", RemoteKey.PAUSE, PauseIcon),
                    Triple("Play", RemoteKey.PLAY, PlayIcon),
                    Triple("Stop", RemoteKey.STOP, StopIcon),
                    Triple("Fast forward", RemoteKey.FAST_FORWARD, ForwardIcon),
                ).forEach { (name, key, icon) ->
                    RemoteButton(
                        label = "",
                        description = name,
                        onPress = { model.press(key) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        icon = icon,
                    )
                }
            }
            Trackpad(model)
            if (state.typing) {
                TvKeyboard(password = state.typingPassword, onChange = model::editText, onDone = model::finishText)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Arrow(symbol: String, key: RemoteKey, name: String, model: RemoteViewModel) {
    RemoteKeyButton(
        symbol, key, model, Modifier.size(72.dp), CircleShape, name,
        MaterialTheme.typography.headlineSmall, Color.White, Color(0xFF202124),
    )
}

@Composable
private fun DirectionPad(model: RemoteViewModel) {
    Column(
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Arrow("▲", RemoteKey.UP, "Up", model)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Arrow("◀", RemoteKey.LEFT, "Left", model)
            RemoteButton(
                label = "OK",
                description = "OK",
                onPress = { model.press(RemoteKey.OK) },
                modifier = Modifier.padding(4.dp).size(80.dp),
                container = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape,
                textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
            Arrow("▶", RemoteKey.RIGHT, "Right", model)
        }
        Arrow("▼", RemoteKey.DOWN, "Down", model)
    }
}

@Composable
private fun Rocker(
    title: String,
    up: RemoteKey,
    down: RemoteKey,
    model: RemoteViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RemoteButton(
            label = "+",
            description = "$title up",
            onPress = { model.press(up) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            container = Color.Transparent,
            shape = RoundedCornerShape(0.dp),
            repeat = true,
            textStyle = MaterialTheme.typography.headlineSmall,
        )
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RemoteButton(
            label = "–",
            description = "$title down",
            onPress = { model.press(down) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            container = Color.Transparent,
            shape = RoundedCornerShape(0.dp),
            repeat = true,
            textStyle = MaterialTheme.typography.headlineSmall,
        )
    }
}

@Composable
private fun RemoteKeyButton(
    label: String,
    key: RemoteKey,
    model: RemoteViewModel,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    description: String = label,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    expand: Boolean = false,
) {
    RemoteButton(
        label = label,
        description = description,
        onPress = { model.press(key) },
        modifier = if (expand) modifier.fillMaxHeight() else modifier.height(48.dp),
        container = container,
        contentColor = contentColor,
        shape = shape,
        textStyle = textStyle,
    )
}

@Composable
private fun TvKeyboard(password: Boolean, onChange: (String) -> Unit, onDone: () -> Unit) {
    var draft by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    OutlinedTextField(
        value = draft,
        onValueChange = {
            draft = it
            onChange(it)
        },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        placeholder = { Text(if (password) "Password" else "Type for the TV") },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
    )
}

@Composable
private fun Trackpad(model: RemoteViewModel) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        onDispose { model.hidePointer() }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clearAndSetSemantics { contentDescription = "Trackpad" }
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    model.showPointer()
                    var moved = false
                    var last = down.position
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val travel = change.position - down.position
                        if (!moved && travel.x * travel.x + travel.y * travel.y > slop * slop) moved = true
                        if (moved) {
                            val delta = change.position - last
                            if (delta.x != 0f || delta.y != 0f) model.movePointer(delta.x, delta.y)
                        }
                        last = change.position
                        change.consume()
                        if (!change.pressed) {
                            if (!moved) {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                model.clickPointer()
                            }
                            break
                        }
                    }
                }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Text(
            "Trackpad",
            modifier = Modifier.padding(top = 10.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RemoteButton(
    label: String,
    description: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    shape: Shape = MaterialTheme.shapes.large,
    repeat: Boolean = false,
    textStyle: TextStyle = MaterialTheme.typography.titleMedium,
    icon: ImageVector? = null,
) {
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val currentPress by rememberUpdatedState(onPress)
    Box(
        modifier = modifier
            .clip(shape)
            .background(container)
            .indication(interaction, ripple(color = contentColor))
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = description
            }
            .pointerInput(repeat) {
                val slop = viewConfiguration.touchSlop
                coroutineScope {
                    val scope = this
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = PressInteraction.Press(down.position)
                        scope.launch { interaction.emit(press) }
                        var repeating: kotlinx.coroutines.Job? = null
                        var sent = false
                        var moved = false
                        val holdStart = System.nanoTime()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val delta = change.position - down.position
                                val distance = kotlin.math.sqrt(delta.x * delta.x + delta.y * delta.y)
                                if (distance > slop) {
                                    moved = true
                                    break
                                }
                                if (!change.pressed) break
                                val heldMs = (System.nanoTime() - holdStart) / 1_000_000L
                                if (repeat && repeating == null && heldMs >= 180L) {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    currentPress()
                                    sent = true
                                    repeating = scope.launch {
                                        delay(140)
                                        while (isActive) {
                                            currentPress()
                                            delay(120)
                                        }
                                    }
                                }
                            }
                        } finally {
                            repeating?.cancel()
                            scope.launch { interaction.emit(PressInteraction.Release(press)) }
                            if (!moved && !sent) {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                currentPress()
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(26.dp))
        } else {
            Text(label, color = contentColor, style = textStyle, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun DigitPad(onDigit: (String) -> Unit, onBackspace: () -> Unit) {
    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf("", "0", "⌫"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { label ->
                    if (label.isEmpty()) {
                        Spacer(Modifier.weight(1f).height(56.dp))
                    } else {
                        RemoteButton(
                            label = label,
                            description = if (label == "⌫") "Delete" else label,
                            onPress = { if (label == "⌫") onBackspace() else onDigit(label) },
                            modifier = Modifier.weight(1f).height(56.dp),
                            container = MaterialTheme.colorScheme.surfaceContainerHighest,
                            textStyle = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteScaffold(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                actions = actions,
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        content = content,
    )
}

private fun mediaIcon(name: String, draw: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathBuilder = draw)
    }.build()

private val RewindIcon = mediaIcon("Rewind") {
    moveTo(11f, 18f)
    lineTo(2.5f, 12f)
    lineTo(11f, 6f)
    close()
    moveTo(11.5f, 12f)
    lineTo(20f, 18f)
    verticalLineTo(6f)
    close()
}

private val PlayIcon = mediaIcon("Play") {
    moveTo(8f, 5f)
    verticalLineTo(19f)
    lineTo(19f, 12f)
    close()
}

private val PauseIcon = mediaIcon("Pause") {
    moveTo(6f, 5f)
    horizontalLineToRelative(4f)
    verticalLineToRelative(14f)
    horizontalLineToRelative(-4f)
    close()
    moveTo(14f, 5f)
    horizontalLineToRelative(4f)
    verticalLineToRelative(14f)
    horizontalLineToRelative(-4f)
    close()
}

private val StopIcon = mediaIcon("Stop") {
    moveTo(6f, 6f)
    horizontalLineToRelative(12f)
    verticalLineToRelative(12f)
    horizontalLineToRelative(-12f)
    close()
}

private val ForwardIcon = mediaIcon("Fast forward") {
    moveTo(4f, 18f)
    lineTo(12.5f, 12f)
    lineTo(4f, 6f)
    close()
    moveTo(13f, 6f)
    verticalLineTo(18f)
    lineTo(21.5f, 12f)
    close()
}

@Composable
private fun ThemeGlyph(dark: Boolean, tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        if (dark) {
            val radius = size.minDimension * 0.18f
            drawCircle(tint, radius = radius)
            val inner = size.minDimension * 0.30f
            val outer = size.minDimension * 0.46f
            repeat(8) { index ->
                val angle = Math.toRadians(index * 45.0)
                val across = kotlin.math.cos(angle).toFloat()
                val down = kotlin.math.sin(angle).toFloat()
                drawLine(
                    color = tint,
                    start = center + Offset(across, down) * inner,
                    end = center + Offset(across, down) * outer,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        } else {
            val radius = size.minDimension * 0.36f
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
            drawCircle(tint, radius = radius, center = Offset(center.x - radius * 0.15f, center.y))
            drawCircle(
                color = Color.Black,
                radius = radius * 0.82f,
                center = Offset(center.x + radius * 0.38f, center.y - radius * 0.12f),
                blendMode = BlendMode.DstOut,
            )
            drawContext.canvas.restore()
        }
    }
}

private val numberKeys = listOf(
    RemoteKey.NUM_0, RemoteKey.NUM_1, RemoteKey.NUM_2, RemoteKey.NUM_3, RemoteKey.NUM_4,
    RemoteKey.NUM_5, RemoteKey.NUM_6, RemoteKey.NUM_7, RemoteKey.NUM_8, RemoteKey.NUM_9,
)

private fun numberKey(digit: String): RemoteKey = numberKeys.getOrElse(digit.toIntOrNull() ?: 9) { RemoteKey.NUM_9 }
