package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.netfusion.app.cloudflare.SecretStore
import com.netfusion.app.data.Store

@Composable
fun NetFusionApp(store: Store, secrets: SecretStore) {
    var persian by remember { mutableStateOf(store.persian) }
    var tick by remember { mutableStateOf(0) }
    var tab by remember { mutableStateOf(0) }
    var workerTools by remember { mutableStateOf(false) }
    var cdnTools by remember { mutableStateOf(false) }
    val direction = if (persian) LayoutDirection.Rtl else LayoutDirection.Ltr
    val language = { fa: Boolean -> persian = fa; store.persian = fa }
    CompositionLocalProvider(LocalPersian provides persian, LocalLayoutDirection provides direction) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Bg, surface = Panel, primary = Green, onPrimary = Bg,
                secondary = Blue, onBackground = White, onSurface = White,
                surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Outline, outlineVariant = Line,
                surfaceContainer = Panel, error = Red
            )
        ) {
            // "Ready" = there is something to connect through: a server, or an installed Worker.
            val ready = key(tick) { store.install != null || store.servers().isNotEmpty() || store.cdn() != null || store.activeServer == com.netfusion.app.free.FREE_MARKER }
            val changed: () -> Unit = { tick++ }
            Scaffold(
                containerColor = Bg,
                bottomBar = {
                    if (ready) NavigationBar(containerColor = Panel) {
                        listOf(
                            Triple(0, Icons.Default.Home, tr("Home", "خانه")),
                            Triple(1, Icons.Default.Dns, tr("Servers", "سرورها")),
                            Triple(2, Icons.Default.Settings, tr("Settings", "تنظیمات"))
                        ).forEach { (index, icon, label) ->
                            NavigationBarItem(
                                selected = tab == index, onClick = { tab = index; workerTools = false; cdnTools = false },
                                icon = { Icon(icon, contentDescription = label) }, label = { Text(label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Bg, selectedTextColor = Green, indicatorColor = Green,
                                    unselectedIconColor = Muted, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
                    when {
                        workerTools -> Column {
                            TextButton(onClick = { workerTools = false; changed() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(tr("← Back", "← بازگشت")) }
                            Box(Modifier.weight(1f)) { SetupScreen(store, secrets, persian, language, onChanged = changed) }
                        }
                        cdnTools -> Column {
                            TextButton(onClick = { cdnTools = false; changed() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(tr("← Back", "← بازگشت")) }
                            Box(Modifier.weight(1f)) { CdnScreen(store, secrets, onChanged = changed) }
                        }
                        !ready || tab == 1 -> ServersScreen(store, onChanged = changed, openWorker = { workerTools = true }, openCdn = { cdnTools = true })
                        tab == 0 -> HomeScreen(store, goRoutes = { workerTools = true })
                        else -> SettingsScreen(store, persian, language)
                    }
                }
            }
        }
    }
}
