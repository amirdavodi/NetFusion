package com.netfusion.app.ui

import android.Manifest
import android.app.Activity
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.Engine
import com.netfusion.app.tunnel.*

/** The main switch: routes the whole phone through the bonding server. */
@Composable
fun PowerCard(engine: Engine, openAccount: () -> Unit) {
    val context = LocalContext.current
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) BondService.start(context)
    }
    fun connect() {
        val prepare = VpnService.prepare(context)
        if (prepare != null) consent.launch(prepare) else BondService.start(context)
    }
    val notices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }
    val on = Tunnel.phase != Phase.OFF

    val ring = when (Tunnel.phase) {
        Phase.ON -> Green
        Phase.OFF -> Outline
        else -> Amber
    }
    Card(highlight = Tunnel.phase == Phase.ON) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.size(184.dp).background(
                    Brush.radialGradient(listOf(ring.copy(alpha = if (on) .22f else .08f), Color.Transparent)), CircleShape
                ),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(156.dp).border(2.dp, ring.copy(alpha = .55f), CircleShape), contentAlignment = Alignment.Center) {
                    Button(
                        onClick = {
                            val account = Account(context)
                            when {
                                on -> BondService.stop(context)
                                account.server == null || account.token.isEmpty() -> openAccount()
                                Build.VERSION.SDK_INT >= 33 -> notices.launch(Manifest.permission.POST_NOTIFICATIONS)
                                else -> connect()
                            }
                        },
                        shape = CircleShape, modifier = Modifier.size(128.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (on) Green else Raised, contentColor = if (on) Bg else Green)
                    ) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = "power", modifier = Modifier.size(54.dp))
                    }
                }
            }
            Text(
                when (Tunnel.phase) {
                    Phase.OFF -> tr("Tap to connect", "برای اتصال بزن")
                    Phase.CONNECTING -> tr("Connecting…", "در حال اتصال…")
                    Phase.ON -> tr("NetFusion is ON", "NetFusion روشن است")
                    Phase.RECONNECTING -> tr("Reconnecting…", "اتصال مجدد…")
                },
                color = if (Tunnel.phase == Phase.ON) Green else White, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            Tunnel.error?.let { Text(it, color = Amber, fontSize = 12.sp) }
        }
        if (Tunnel.phase == Phase.ON) {
            val alive = Tunnel.links.count { it.alive }
            Info(tr("Live paths", "مسیرهای زنده"), alive.toString())
            HorizontalDivider(color = Line)
            Tunnel.links.forEach {
                Info(it.type + if (it.alive) "" else tr(" (down)", " (قطع)"), "${num(it.rttMs, 0)} ms   ↑${bytes(it.sent)}  ↓${bytes(it.received)}")
            }
            if (alive < 2) Note(tr(
                "One path only: VPN works, but bonding needs Wi-Fi and mobile data both on.",
                "فقط یک مسیر: VPN کار می‌کند، ولی برای ترکیب باید وای‌فای و دیتا هر دو روشن باشند."
            ))
        }
        TextButton(onClick = openAccount, modifier = Modifier.fillMaxWidth()) {
            Text(tr("Account and subscription", "حساب کاربری و اشتراک"), color = Blue)
        }
    }
}
