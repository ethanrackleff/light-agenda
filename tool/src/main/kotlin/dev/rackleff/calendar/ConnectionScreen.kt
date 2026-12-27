package dev.rackleff.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.*
import com.thelightphone.sdk.ui.LightTextVariant.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val lastUpdated = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

internal class ConnectionScreen(
    activity: SealedLightActivity, private val model: AgendaViewModel,
) : SimpleLightScreen<Unit>(activity) {

    private fun scan() {
        navigateTo({ ScanScreen(it) }, model::pair)
    }

    private fun confirm() {
        navigateTo({ DisconnectScreen(it) }) { if (it) model.disconnect() }
    }

    @Composable override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val state = model.state
        val connect = !state.connected || state.reconnect
        LightTheme(colors = colors) {
            Column(Modifier.fillMaxSize().background(colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, { goBack() }, "Calendar"),
                    center = LightTopBarCenter.Text("Notion Calendar"),
                )
                key(connect) {
                    LightScrollView(Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp())) {
                        Spacer(Modifier.height(0.8f.gridUnitsAsDp()))
                        if (state.error != null) {
                            LightText(state.error, Paragraph)
                            Spacer(Modifier.height(1f.gridUnitsAsDp()))
                        }
                        if (connect) {
                            LightText("Open pair.command on your Mac. Sign in to Notion, then scan the code.", Copy)
                            Spacer(Modifier.height(1f.gridUnitsAsDp()))
                            LightText("Agenda reads your selected calendars every 30 minutes.", Detail, lighten = true)
                        } else {
                            LightText(state.lastSync?.atZone(ZoneId.systemDefault())?.let {
                                "Synced " + it.format(lastUpdated)
                            } ?: "Waiting for first sync", Copy)
                            LightText("Every 30 minutes", Detail, lighten = true)
                            Spacer(Modifier.height(1.2f.gridUnitsAsDp()))
                            LightText("Calendars", Copy)
                            if (state.sources.isEmpty()) LightText("None selected", Detail, lighten = true)
                            state.sources.forEach {
                                LightText(it, Paragraph, Modifier.padding(top = 0.45f.gridUnitsAsDp()))
                            }
                        }
                        if (state.connected || state.error != null) {
                            LightText(if (state.connected) "Disconnect" else "Reset local data", Copy,
                                Modifier.fillMaxWidth().lightClickable(enabled = !state.busy, role = Role.Button) {
                                    confirm()
                                }.padding(vertical = 1.3f.gridUnitsAsDp()), underline = true)
                        }
                    }
                }
                val button = when {
                    state.busy -> LightBarButton.Text("SYNCING…", enabled = false, onClick = null)
                    connect -> LightBarButton.Text("SCAN CODE", onClick = ::scan)
                    else -> LightBarButton.Text("SYNC NOW", onClick = model::refresh)
                }
                LightBottomBar(listOf(button))
            }
        }
    }
}

private class ScanScreen(activity: SealedLightActivity) : SimpleLightScreen<String>(activity) {
    private var active = true
    override fun onScreenDestroy() { active = false }

    @Composable override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        LightTheme(colors = colors) {
            LightQrCodeScanner(
                title = "Scan Agenda code",
                onScanned = { if (active) goBack(it) },
                onBack = { if (active) goBack() },
            )
        }
    }
}

private class DisconnectScreen(activity: SealedLightActivity) : SimpleLightScreen<Boolean>(activity) {
    @Composable override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        LightTheme(colors = colors) {
            Column(Modifier.fillMaxSize().background(colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, { goBack() }, "Cancel"),
                    center = LightTopBarCenter.Text("Disconnect"),
                )
                LightScrollView(Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp())) {
                    LightText("Stop syncing and remove the saved calendar from this phone?", Copy)
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                    LightText("Your events stay in Notion Calendar.", Detail, lighten = true)
                }
                LightBottomBar(listOf(LightBarButton.Text("DISCONNECT", onClick = { goBack(true) })))
            }
        }
    }
}
