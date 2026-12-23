package com.netfusion.app.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.data.Install
import com.netfusion.app.data.Store
import com.netfusion.app.xray.VpnState
import com.netfusion.app.xray.XrayVpn

@Composable
fun VpnCard(install: Install, store: Store) {
    val context = LocalContext.current
    var fragment by remember { mutableStateOf(store.fragment) }
    val status = VpnState.status

    fun begin() = context.startForegroundService(Intent(context, XrayVpn::class.java))
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) begin()
    }
    val on = status == "on" || status == "starting"

    Card(highlight = status == "on") {
        Title(tr("Filter-breaker (VPN)", "فیلترشکن (VPN)"))
        val route = store.routeIp?.let { "$it:${store.routePort}" } ?: tr("by name", "با نام")
        Note(tr("Route: ", "مسیر: ") + route + " · " + tr("pick another in the radar below.", "از رادار پایین مسیر دیگری انتخاب کنید."))
        PrimaryButton(
            when (status) {
                "starting" -> tr("Connecting…", "در حال اتصال…")
                "on" -> tr("Turn off", "خاموش کردن")
                else -> tr("Turn on", "روشن کردن")
            },
            onClick = {
                if (on) context.startService(Intent(context, XrayVpn::class.java).setAction(XrayVpn.STOP))
                else {
                    val ask = VpnService.prepare(context)
                    if (ask != null) permission.launch(ask) else begin()
                }
            }
        )
        when (status) {
            "on" -> Text(tr("Connected. A test request through the Worker took ${VpnState.checkMs} ms.", "وصل شد. یک درخواست آزمایشی از طریق Worker ${VpnState.checkMs} میلی‌ثانیه طول کشید."), color = Green)
            "failed" -> Text(tr("Could not connect: ", "وصل نشد: ") + VpnState.detail, color = Red)
            else -> {}
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = fragment, onCheckedChange = { fragment = it; store.fragment = it }, enabled = !on)
            Text(tr("Fragment the TLS hello (helps against filtering)", "تکه‌تکه کردن TLS (برای عبور از فیلتر)"), color = White)
        }
        Note(tr("Turn it off and on again after changing the route or this switch.", "بعد از تغییر مسیر یا این کلید، یک بار خاموش و روشن کنید."))
    }
}
