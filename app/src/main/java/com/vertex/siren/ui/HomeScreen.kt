package com.vertex.siren.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vertex.siren.model.Level
import com.vertex.siren.model.PastAlert
import com.vertex.siren.model.Person

private val Ink = Color(0xFF1C1917)
private val Muted = Color(0xFF57534E)
private val Border = Color(0xFFE7E5E4)
private val Green = Color(0xFF15803D)
private val AmberText = Color(0xFFB45309)
private val Red = Color(0xFFB91C1C)

/** Sue's v1 Home (Siren/Docs/design/screens-v1/Home). Self-check is real; people and alerts are made up. */
@Composable
fun HomeScreen(
    selfCheckCause: String?,
    fixLabel: String,
    people: List<Person>,
    recent: List<PastAlert>,
    onFix: () -> Unit,
    onSetup: () -> Unit,
    signedInAs: String,
    onSignOut: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("SIREN", color = Red, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
        if (selfCheckCause != null) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Color(0xFFFEF3C7), RoundedCornerShape(16.dp))
                    .border(1.dp, AmberText, RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("This phone may miss alerts", color = Color(0xFF78350F), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() })
                Text(selfCheckCause, color = Color(0xFF78350F), fontSize = 15.sp)
                Button(
                    onClick = onFix,
                    modifier = Modifier.height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White),
                ) { Text(fixLabel, fontSize = 14.sp) }
            }
        }

        Section("Who gets alerts")
        Card {
            people.forEachIndexed { i, p ->
                if (i > 0) Divider(color = Border)
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).background(Color(0xFFF5F5F4), CircleShape), contentAlignment = Alignment.Center) {
                        Text(p.name.take(1), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(p.note, color = Muted, fontSize = 14.sp)
                    }
                    if (p.ready) Text("Ready", color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    else Text("May miss alerts", color = AmberText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Section("Recent alerts")
        Card {
            recent.forEachIndexed { i, r ->
                if (i > 0) Divider(color = Border)
                Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp)) {
                    Text(
                        if (r.level == Level.CRITICAL) "CRITICAL" else "AMBER",
                        color = if (r.level == Level.CRITICAL) Red else AmberText,
                        fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(r.title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(r.outcome, color = Muted, fontSize = 14.sp)
                }
            }
        }
        Text("Preview: people and recent alerts are made up until the server shares them.", color = Muted, fontSize = 13.sp)
        OutlinedButton(
            onClick = onSetup,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, Border),
        ) { Text("Phone setup and test alert", color = Ink) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Signed in as $signedInAs", color = Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = onSignOut) {
                Text("Sign out", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Color.White, RoundedCornerShape(16.dp))
            .border(1.dp, Border, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) { content() }
}
