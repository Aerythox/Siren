package com.vertex.siren.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF1C1917)

/** Stroke icons from Sue's nav (24-unit SVG paths). */
private fun strokeIcon(name: String, width: Float, vararg paths: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (d in paths) addPath(
            PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Ink), strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

private fun icon(tab: Tab, active: Boolean): ImageVector {
    val w = if (active) 2.4f else 1.9f
    return when (tab) {
        Tab.HOME -> strokeIcon("home", w, "M3 11 12 4l9 7", "M5 10v10h14V10")
        Tab.WIFI -> strokeIcon("wifi", w, "M2 8.5a15 15 0 0 1 20 0", "M5 12a10 10 0 0 1 14 0", "M8.5 15.5a5 5 0 0 1 7 0", "M12 19h0.01")
        Tab.ROOMS -> strokeIcon("cold", w, "M12 2v20M3.3 7l17.4 10M3.3 17 20.7 7", "m9 3.5 3 2 3-2M9 20.5l3-2 3 2")
    }
}

/** Sue's bottom nav: Home · Wi-Fi · Cold rooms. Only on these tabs (never on alarm, setup or sign-in). */
@Composable
fun BottomNav(current: Tab, onPick: (Tab) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color(0xFFF5F5F4))) {
        Divider(color = Color(0xFFE7E5E4))
        Row(Modifier.fillMaxWidth().height(80.dp)) {
            for ((tab, label) in listOf(Tab.HOME to "Home", Tab.WIFI to "Wi-Fi", Tab.ROOMS to "Cold rooms")) {
                val active = tab == current
                Column(
                    Modifier.weight(1f).fillMaxHeight().selectable(selected = active, role = Role.Tab, onClick = { onPick(tab) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        Modifier.width(64.dp).height(32.dp).background(if (active) Color(0xFFE7E5E4) else Color.Transparent, RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(icon(tab, active), contentDescription = null, tint = Ink, modifier = Modifier.size(22.dp)) }
                    Text(label, color = Ink, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
