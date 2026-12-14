package com.vertex.siren.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import com.vertex.siren.R
import com.vertex.siren.signin.CardTap

private val Ink = Color(0xFF1C1917)
private val Muted = Color(0xFF57534E)
private val Red = Color(0xFFB91C1C)

/** What the sign-in screen is showing below the button. */
sealed class SignInMessage {
    object None : SignInMessage()
    object Busy : SignInMessage()
    object NotAllowed : SignInMessage()
    data class Problem(val text: String) : SignInMessage()
}

/** Sue's SignIn (Siren/Docs/design/screens-v1/SignIn): tap the card or type its number. */
@Composable
fun SignInScreen(
    nfc: CardTap.State,
    number: String,
    onNumber: (String) -> Unit,
    message: SignInMessage,
    onSignIn: () -> Unit,
    onOpenNfcSettings: () -> Unit,
) {
    val busy = message is SignInMessage.Busy
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text("SIREN", color = Red, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Sign in", color = Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            Text("Tap your ID card on the back of the phone, or type its number.", color = Muted, fontSize = 15.sp)
        }

        Column(
            Modifier.fillMaxWidth()
                .background(Color.White, RoundedCornerShape(20.dp))
                .border(2.dp, Color(0xFFD6D3D1), RoundedCornerShape(20.dp))
                .padding(vertical = 28.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_card_tap), contentDescription = null, tint = Ink, modifier = Modifier.size(56.dp))
            when (nfc) {
                CardTap.State.READY -> Text(if (busy) "Checking your card…" else "Hold your card here",
                    color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                CardTap.State.OFF -> {
                    Text("Turn on NFC to tap your card", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = onOpenNfcSettings) { Text("Open NFC settings", color = Ink, fontWeight = FontWeight.SemiBold) }
                }
                CardTap.State.NONE -> Text("This phone can't read cards. Type the number instead.",
                    color = Muted, fontSize = 15.sp)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Card number", color = Color(0xFF44403C), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = number,
                onValueChange = { v -> onNumber(v.filter { it.isDigit() }.take(20)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !busy,
                placeholder = { Text("e.g. 12345678") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (number.isNotEmpty()) onSignIn() }),
                shape = RoundedCornerShape(12.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 19.sp, color = Ink),
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color(0xFFA8A29E), focusedBorderColor = Ink),
            )
        }
        Button(
            onClick = onSignIn,
            enabled = number.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(28.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White),
        ) { Text(if (busy) "Signing in…" else "Sign in", fontSize = 17.sp, fontWeight = FontWeight.Bold) }

        when (message) {
            SignInMessage.NotAllowed -> Alert(bold = "This card isn't allowed to use Siren.", rest = " Ask an admin if you should be on the alert list.")
            is SignInMessage.Problem -> Alert(bold = message.text, rest = "")
            else -> Unit
        }
    }
}

@Composable
private fun Alert(bold: String, rest: String) {
    Row(
        Modifier.fillMaxWidth()
            .background(Color(0xFFFEE2E2), RoundedCornerShape(14.dp))
            .border(1.5.dp, Red, RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(painterResource(R.drawable.ic_block), contentDescription = null, tint = Red, modifier = Modifier.size(22.dp))
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold)); append(bold); pop()
                append(rest)
            },
            color = Color(0xFF7F1D1D), fontSize = 15.sp, lineHeight = 21.sp,
        )
    }
}
