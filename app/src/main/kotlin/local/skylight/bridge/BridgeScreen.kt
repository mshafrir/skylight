package local.skylight.bridge

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Background = Color(0xFF101916)
private val SurfaceGreen = Color(0xFF192821)
private val Line = Color(0xFF364B3F)
private val Ink = Color(0xFFF1F6EC)
private val Muted = Color(0xFFB1C6B7)
private val Lime = Color(0xFFD7F695)
private val Amber = Color(0xFFFFC49B)
private val PanelShape = RoundedCornerShape(20.dp)

@OptIn(ExperimentalTextApi::class)
private val Manrope = FontFamily(
    Font(
        R.font.manrope,
        FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400))
    ),
    Font(
        R.font.manrope,
        FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600))
    ),
    Font(
        R.font.manrope,
        FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700))
    )
)

private val SkylightType = Typography(
    headlineLarge = TextStyle(
        fontFamily = Manrope,
        fontSize = 37.sp,
        lineHeight = 45.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-1.2).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = Manrope,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontFamily = Manrope,
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold
    ),
    titleSmall = TextStyle(
        fontFamily = Manrope,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyMedium = TextStyle(fontFamily = Manrope, fontSize = 15.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(
        fontFamily = Manrope,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Bold
    ),
    labelMedium = TextStyle(
        fontFamily = Manrope,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    )
)

private val SkylightColors = darkColorScheme(
    primary = Lime,
    onPrimary = Background,
    background = Background,
    onBackground = Ink,
    surface = SurfaceGreen,
    onSurface = Ink
)

internal data class BoardRowState(
    val serial: String? = null,
    val role: BoardSlot? = null,
    val device: AttachedXiao? = null,
    val ambiguous: Boolean = false
) {
    val key: String get() = device?.let { "usb:${it.id}" } ?: "saved:$serial"
    val canAssign: Boolean get() = device?.hasPermission == true && serial != null && !ambiguous
    val hasAction: Boolean get() = canAssign || device?.hasPermission == false || role != null
}

internal data class BridgeUiState(
    val boards: List<BoardRowState> = emptyList(),
    val address: String? = null,
    val status: BridgeStatus = BridgeStatus.Stopped,
    val startOnBoot: Boolean = false,
    val warning: String? = null
)

internal sealed interface BridgeDialog {
    data class Option(val label: String, val select: () -> Unit)
    data class Choose(val title: String, val options: List<Option>) : BridgeDialog
    data class Firmware(
        val side: BoardSlot,
        val version: FirmwareVersion? = null,
        val error: String? = null
    ) : BridgeDialog
    data class Token(val value: String) : BridgeDialog
    data class Events(val entries: List<BridgeLog.Event>) : BridgeDialog
}

@Composable
internal fun SkylightTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SkylightColors, typography = SkylightType, content = content)
}

@Composable
internal fun BridgeScreen(
    state: BridgeUiState,
    onManage: (BoardRowState) -> Unit,
    onToken: () -> Unit,
    onEvents: () -> Unit,
    onToggle: () -> Unit,
    onToggleBoot: () -> Unit
) {
    val actionKeys = state.boards.filter(BoardRowState::hasAction).map(BoardRowState::key)
    val boardFocus = remember(actionKeys) { actionKeys.associateWith { FocusRequester() } }
    val lastBoard = boardFocus[actionKeys.lastOrNull()] ?: FocusRequester.Default
    val start = remember { FocusRequester() }
    val token = remember { FocusRequester() }
    val boot = remember { FocusRequester() }
    val events = remember { FocusRequester() }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(
            Brush.linearGradient(listOf(Color(0xFF1A2B22), Background, Color(0xFF13231B)))
        ),
        contentAlignment = Alignment.Center
    ) {
        val compact = maxWidth < 640.dp
        Column(
            Modifier.widthIn(max = 1040.dp).fillMaxWidth().padding(bottom = 32.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 24.dp else 64.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(21.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(17.dp)
            ) {
                Image(
                    painterResource(R.drawable.ic_bridge),
                    contentDescription = null,
                    modifier = Modifier.size(54.dp).clip(RoundedCornerShape(15.dp))
                )
                Text(
                    "Skylight Bridge",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineLarge,
                    color = Ink
                )
                BridgeStateBadge(state.status)
            }

            Surface(
                modifier = Modifier.fillMaxWidth().border(1.dp, Line, PanelShape),
                shape = PanelShape
            ) {
                Column {
                    BoardListHeading("Connected XIAOs")
                    if (state.boards.none { it.device != null }) {
                        Text(
                            "Connect a XIAO with a USB data cable.",
                            Modifier.padding(start = 22.dp, end = 22.dp, bottom = 18.dp),
                            color = Muted
                        )
                    }
                    state.boards.forEachIndexed { index, board ->
                        key(board.key) {
                            if (board.device == null &&
                                (index == 0 || state.boards[index - 1].device != null)
                            ) {
                                BoardListHeading("Saved assignments")
                            }
                            BoardRow(board) {
                                val requester = boardFocus[board.key] ?: return@BoardRow
                                val target = actionKeys.indexOf(board.key)
                                val focus = Modifier.focusRequester(requester).focusProperties {
                                    up = boardFocus[actionKeys.getOrNull(target - 1)]
                                        ?: FocusRequester.Default
                                    down = boardFocus[actionKeys.getOrNull(target + 1)] ?: start
                                }
                                val label = when {
                                    board.device?.hasPermission == false -> "Authorize USB"
                                    board.role == null -> "Assign role"
                                    else -> "Manage role"
                                }
                                BridgeButton(
                                    label,
                                    focus.widthIn(min = 134.dp).semantics {
                                        contentDescription =
                                            "$label · ${board.serial ?: "USB ${board.device?.id}"}"
                                    }
                                ) { onManage(board) }
                            }
                        }
                    }
                }
            }

            val tokenFocus = Modifier.focusRequester(token).focusProperties {
                right = start
                up = lastBoard
                down = events
            }
            val startFocus = Modifier.focusRequester(start).focusProperties {
                left = token
                up = lastBoard
                down = boot
            }
            val actions: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BridgeButton("Access token", tokenFocus, onClick = onToken)
                    BridgeButton(
                        when (state.status) {
                            BridgeStatus.Running -> "Stop bridge"
                            BridgeStatus.Starting -> "Starting…"
                            else -> "Start bridge"
                        },
                        startFocus,
                        primary = true,
                        onClick = onToggle
                    )
                }
            }
            if (compact) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BridgeAddress(state.address)
                    actions()
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { BridgeAddress(state.address) }
                    actions()
                }
            }

            val warning = (state.status as? BridgeStatus.Failed)?.message ?: state.warning
            val note = warning ?: when {
                state.status == BridgeStatus.Running ->
                    "Home Assistant uses the access token to reach assigned boards."

                state.boards.any { it.canAssign && it.role != null } ->
                    "Start the bridge to accept commands from Home Assistant."

                else -> "Assign a connected XIAO to a role to start the bridge."
            }
            val bootFocus = Modifier.focusRequester(boot).focusProperties {
                up = start
                left =
                    events
            }
            val eventFocus = Modifier.focusRequester(events).focusProperties {
                up = token
                right =
                    boot
            }
            val bootLabel = if (state.startOnBoot) "Start on boot · On" else "Start on boot · Off"
            if (compact) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (warning == null) Muted else Amber
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BridgeButton("Recent events", eventFocus, onClick = onEvents)
                    BridgeButton(bootLabel, bootFocus, onClick = onToggleBoot)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        note,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (warning == null) Muted else Amber
                    )
                    BridgeButton("Recent events", eventFocus, onClick = onEvents)
                    BridgeButton(bootLabel, bootFocus, onClick = onToggleBoot)
                }
            }
        }
        Text(
            "v${BuildConfig.VERSION_NAME}",
            Modifier.align(Alignment.BottomEnd)
                .padding(end = if (compact) 24.dp else 48.dp, bottom = 14.dp),
            color = Muted,
            style = MaterialTheme.typography.labelSmall
        )
    }

    LaunchedEffect(Unit) {
        (boardFocus[actionKeys.firstOrNull()] ?: start).requestFocus()
    }
}

@Composable
private fun BridgeStateBadge(status: BridgeStatus) {
    val (label, color) = when (status) {
        BridgeStatus.Stopped -> "Bridge stopped" to Muted
        BridgeStatus.Starting -> "Bridge starting" to Amber
        BridgeStatus.Running -> "Bridge running" to Lime
        is BridgeStatus.Failed -> "Bridge error" to Amber
    }
    Row(
        Modifier.border(
            1.dp,
            if (status ==
                BridgeStatus.Running
            ) {
                Color(0xFF597343)
            } else {
                Line
            },
            CircleShape
        )
            .background(Color(0xFF203127), CircleShape)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.size(6.dp).background(color, CircleShape))
        Text(
            label,
            color = color,
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
private fun BoardListHeading(label: String) {
    Text(
        label,
        Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = Muted
    )
}

@Composable
private fun BoardRow(board: BoardRowState, action: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 90.dp).padding(horizontal = 22.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                board.serial ?: "XIAO · USB ${board.device?.id}",
                color = Ink,
                style = MaterialTheme.typography.titleMedium,
                letterSpacing = 0.65.sp
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val status = when {
                    board.device == null -> "Unavailable"
                    !board.device.hasPermission -> "USB access needed"
                    board.ambiguous -> "Duplicate serial number"
                    board.serial == null -> "Serial number unavailable"
                    else -> "Connected"
                }
                Box(
                    Modifier.size(5.dp).background(if (board.canAssign) Lime else Line, CircleShape)
                )
                Text(
                    status,
                    color = if (board.canAssign) Lime else Muted,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (board.serial != null && !board.ambiguous) {
                    Text(
                        board.role?.roleName ?: "Unassigned",
                        color = Muted,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
        action()
    }
}

@Composable
private fun BridgeAddress(address: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Bridge address", color = Muted, style = MaterialTheme.typography.labelMedium)
        Text(
            address ?: "Network unavailable",
            color = Ink,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleSmall
        )
    }
}

@Composable
private fun BridgeButton(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.035f),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) Color(0xFFBCD88F) else Color(0xFF2B4034),
            contentColor = if (primary) Background else Ink,
            focusedContainerColor = Lime,
            focusedContentColor = Background
        )
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun BridgePopup(
    dialog: BridgeDialog,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onRotate: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            securePolicy = if (dialog is BridgeDialog.Token) {
                SecureFlagPolicy.SecureOn
            } else {
                SecureFlagPolicy.Inherit
            }
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().border(1.dp, Line, PanelShape),
            shape = PanelShape
        ) {
            val focus = LocalFocusManager.current
            var confirmRotation by remember(dialog) { mutableStateOf(false) }
            Column(
                Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                when (dialog) {
                    is BridgeDialog.Choose -> {
                        Text(
                            dialog.title,
                            style = MaterialTheme.typography.headlineSmall
                        )
                        dialog.options.forEach { option ->
                            BridgeButton(option.label, Modifier.fillMaxWidth()) {
                                onDismiss()
                                option.select()
                            }
                        }
                    }

                    is BridgeDialog.Firmware -> {
                        Text(
                            "${dialog.side.label} firmware",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        val version = dialog.version
                        if (version != null) {
                            Text("RAIL version ${version.railVersion}")
                            Text("Build timestamp ${version.builtAt ?: "unavailable"}")
                        } else {
                            Text(dialog.error ?: "Reading version…")
                        }
                    }

                    is BridgeDialog.Token -> {
                        Text("Access token", style = MaterialTheme.typography.headlineSmall)
                        if (confirmRotation) {
                            Text(
                                "The current token will stop working. Update the Home Assistant secret with the new token."
                            )
                            BridgeButton("Cancel rotation") { confirmRotation = false }
                            BridgeButton("Confirm rotation", onClick = onRotate)
                        } else {
                            Text(
                                dialog.value,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.titleMedium,
                                color = Lime
                            )
                            BridgeButton("Copy", onClick = { onCopy(dialog.value) })
                            BridgeButton("Rotate token") { confirmRotation = true }
                        }
                    }

                    is BridgeDialog.Events -> RecentEvents(dialog.entries)
                }
                if (!confirmRotation) {
                    Spacer(Modifier.height(1.dp))
                    BridgeButton("Done", onClick = onDismiss)
                }
            }
            LaunchedEffect(dialog, confirmRotation) { focus.moveFocus(FocusDirection.Enter) }
        }
    }
}

@Composable
private fun RecentEvents(entries: List<BridgeLog.Event>) {
    val pages = remember(entries) { entries.chunked(4) }
    val timeFormat = remember {
        DateTimeFormatter.ofPattern("MMM d, HH:mm:ss").withZone(ZoneId.systemDefault())
    }
    var page by remember(entries) { mutableIntStateOf(0) }
    Text("Recent events", style = MaterialTheme.typography.headlineSmall, color = Ink)
    if (pages.isEmpty()) {
        Text("No events recorded yet.", style = MaterialTheme.typography.bodyMedium, color = Muted)
        return
    }
    for (entry in pages[page]) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                timeFormat.format(entry.time),
                style = MaterialTheme.typography.labelMedium,
                color = Muted
            )
            Text(entry.message, style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
    }
    if (pages.size > 1) {
        val label = if (page == pages.lastIndex) "Newest events" else "Older events"
        BridgeButton("$label · ${page + 1}/${pages.size}") { page = (page + 1) % pages.size }
    }
}

@Preview(name = "Google TV", widthDp = 960, heightDp = 540, showBackground = true)
@Composable
private fun SkylightBridgePreview() {
    SkylightTheme {
        BridgeScreen(
            state = BridgeUiState(
                boards = listOf(
                    BoardRowState("DEMO-LEFT", BoardSlot.LEFT, AttachedXiao(1, "DEMO-LEFT")),
                    BoardRowState("DEMO-SPARE", device = AttachedXiao(2, "DEMO-SPARE")),
                    BoardRowState("DEMO-PRINTER", BoardSlot.PRINTER)
                ),
                address = "http://bravia.example.invalid:8787"
            ),
            onManage = {},
            onToken = {},
            onEvents = {},
            onToggle = {},
            onToggleBoot = {}
        )
    }
}
