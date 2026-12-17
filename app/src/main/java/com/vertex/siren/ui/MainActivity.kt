package com.vertex.siren.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vertex.siren.alarm.Channels
import com.vertex.siren.alarm.TestAlarmReceiver
import com.vertex.siren.live.LiveStatus
import com.vertex.siren.live.SirenService
import com.vertex.siren.model.Company
import com.vertex.siren.model.Format
import com.vertex.siren.model.TestPeople
import androidx.compose.runtime.collectAsState
import com.vertex.siren.setup.SetupChecks
import com.vertex.siren.setup.SetupStep
import com.vertex.siren.setup.StepId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import com.vertex.siren.signin.CardTap
import com.vertex.siren.signin.Session
import com.vertex.siren.signin.SignInApi
import com.vertex.siren.rooms.RoomsApi
import androidx.compose.foundation.layout.Box

const val EXTRA_BUTTON = "com.vertex.siren.BUTTON"

enum class Tab { HOME, WIFI, ROOMS }

private val Red = Color(0xFFB91C1C)
private val Ink = Color(0xFF1C1917)
private val Muted = Color(0xFF57534E)
private val Border = Color(0xFFE7E5E4)
private val Green = Color(0xFF15803D)
private val AmberIcon = Color(0xFFB45309)

/** Sue's v1 Setup screen (Siren/Docs/design/screens-v1/Setup), plus the step-1 test buttons. */
class MainActivity : ComponentActivity() {
    private var steps by mutableStateOf<List<SetupStep>>(emptyList())
    private var volumeZero by mutableStateOf(false)
    private var testAt by mutableStateOf<Pair<String, Long>?>(null)
    private var brandDialog by mutableStateOf(false)
    private var showSetup by mutableStateOf<Boolean?>(null) // null until the first check
    private var nfc by mutableStateOf(CardTap.State.NONE)
    private var cardNumber by mutableStateOf("")
    private var signInMessage by mutableStateOf<SignInMessage>(SignInMessage.None)
    private var tab by mutableStateOf(Tab.HOME)
    private var openRoomButton by mutableStateOf<String?>(null) // a room's card, by its button id
    private var openRoomId by mutableStateOf<String?>(null)
    private var roomsProblem by mutableStateOf<String?>(null)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.load(this)
        takeIntent(intent)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Ink)) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFFFAFAF9)) {
                    val who by Session.name.collectAsState()
                    // Card sign-in first (user decision 2026-12-14); then setup, then Home.
                    if (who == null) {
                        SignInScreen(
                            nfc = nfc,
                            number = cardNumber,
                            onNumber = { cardNumber = it; if (signInMessage !is SignInMessage.Busy) signInMessage = SignInMessage.None },
                            message = signInMessage,
                            onSignIn = { signIn(uid = null, number = cardNumber) },
                            onOpenNfcSettings = { startActivity(Intent(android.provider.Settings.ACTION_NFC_SETTINGS)) },
                        )
                    } else when (showSetup) {
                        true -> {
                            BackHandler { showSetup = false }
                            val live by LiveStatus.state.collectAsState()
                            LaunchedEffect(live) { refresh() }
                            SetupScreen()
                        }
                        false -> {
                            val live by LiveStatus.state.collectAsState()
                            LaunchedEffect(live) { refresh() }
                            val first = steps.firstOrNull { !it.done && !(it.id == StepId.SERVER && live !is LiveStatus.State.Offline) }
                            val cause = when {
                                first == null -> null
                                first.id == StepId.SERVER && live is LiveStatus.State.Offline ->
                                    "Not connected to the alert server since ${Format.clock((live as LiveStatus.State.Offline).since)}. Siren only rings while connected. Join ${Company.current.networkHint}."
                                else -> SetupChecks.causeText(first.id)
                            }
                            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                              Box(Modifier.weight(1f)) {
                                when (tab) {
                                    Tab.HOME -> HomeScreen(
                                selfCheckCause = cause,
                                fixLabel = if (first?.id == StepId.SERVER) "Try again" else "Fix it, then send a test",
                                people = TestPeople.people(myPhoneReady = cause == null),
                                recent = TestPeople.recent,
                                onFix = { if (first?.id == StepId.SERVER) SirenService.start(this@MainActivity, reconnect = true) else showSetup = true },
                                onSetup = { showSetup = true },
                                signedInAs = who ?: "",
                                onSignOut = { signOut() },
                            )
                                    Tab.ROOMS, Tab.WIFI -> RoomsTabs()
                                }
                              }
                              BottomNav(tab) { t -> tab = t; openRoomId = null; openRoomButton = null }
                            }
                        }
                        null -> Unit
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeIntent(intent)
    }

    /** The alarm screen opens a button's card (view only) with EXTRA_BUTTON. */
    private fun takeIntent(i: Intent?) {
        val key = i?.getStringExtra(EXTRA_BUTTON) ?: return
        tab = Tab.ROOMS
        openRoomButton = key
        openRoomId = null
    }

    /** Cold rooms and Wi-Fi tabs: refresh every 10 s while shown. */
    @Composable
    private fun RoomsTabs() {
        val state by RoomsApi.state.collectAsState()
        var now by androidx.compose.runtime.remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            while (true) {
                roomsProblem = when (RoomsApi.refresh()) {
                    is RoomsApi.Result.Ok -> null
                    RoomsApi.Result.NotAllowed -> "This phone isn't allowed to see rooms. Sign in again."
                    RoomsApi.Result.NotSetUp -> "Rooms aren't set up on this phone. Ask an admin."
                    RoomsApi.Result.Unreachable -> "Can't reach the Siren server. Join ${Company.current.networkHint}."
                }
                repeat(10) { now = System.currentTimeMillis(); delay(1000) }
            }
        }
        val s = state?.let { RoomsApi.withPlan(it, RoomsApi.plan) }
        val room = s?.let { st -> openRoomId?.let { id -> st.rooms.firstOrNull { it.id == id } } ?: st.roomForButton(openRoomButton) }
        when {
            tab == Tab.WIFI -> ButtonWifiScreen(s, roomsProblem, now)
            room != null && s != null -> {
                BackHandler { openRoomId = null; openRoomButton = null }
                ButtonCardScreen(room, s, roomsProblem, now, onBack = { openRoomId = null; openRoomButton = null })
            }
            else -> RoomsScreen(s, RoomsApi.plan, roomsProblem, now, onRoom = { openRoomId = it; openRoomButton = null })
        }
    }

    override fun onStart() {
        super.onStart()
        if (LiveStatus.configured()) SirenService.start(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        nfc = CardTap.state(this)
        if (Session.name.value == null) CardTap.start(this) { uid -> runOnUiThread { signIn(uid = uid, number = null) } }
    }

    override fun onPause() {
        super.onPause()
        CardTap.stop(this)
    }

    /** A tap sends the chip id, typing sends the number; the server decides (never shown or stored here). */
    private fun signIn(uid: String?, number: String?) {
        if (signInMessage is SignInMessage.Busy) return
        signInMessage = SignInMessage.Busy
        lifecycleScope.launch {
            signInMessage = when (val r = SignInApi.signIn(uidHex = uid, number = number)) {
                is SignInApi.Result.Ok -> {
                    cardNumber = ""
                    CardTap.stop(this@MainActivity)
                    Session.set(this@MainActivity, r.name)
                    SignInMessage.None
                }
                SignInApi.Result.NotAllowed -> SignInMessage.NotAllowed
                is SignInApi.Result.Locked -> SignInMessage.Problem("Too many tries. Try again in ${(r.retryAfterSec + 59) / 60} min.")
                SignInApi.Result.BadCard -> SignInMessage.Problem("That card number doesn't look right. Check it and try again.")
                SignInApi.Result.Unreachable -> SignInMessage.Problem("Can't reach the Siren server. Join ${Company.current.networkHint} and try again.")
                SignInApi.Result.NotSetUp -> SignInMessage.Problem("Sign-in isn't set up on this phone. Ask an admin.")
            }
        }
    }

    /** Only signs out here once the server has unlinked the phone, so alerts never go to the wrong person. */
    private fun signOut() {
        lifecycleScope.launch {
            if (SignInApi.signOut()) {
                Session.clear(this@MainActivity)
                signInMessage = SignInMessage.None
                CardTap.start(this@MainActivity) { uid -> runOnUiThread { signIn(uid = uid, number = null) } }
            } else {
                android.widget.Toast.makeText(this@MainActivity,
                    "Can't reach the Siren server. Join ${Company.current.networkHint} and try again.",
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refresh() {
        Channels.ensure(this) // switches the critical channels once DND access is granted
        steps = SetupChecks.read(this)
        volumeZero = SetupChecks.alarmVolumeIsZero(this)
        // First open: start on Setup if anything is left; afterwards Home shows the self-check.
        if (showSetup == null) showSetup = SetupChecks.stepsLeft(steps) > 0
    }

    private fun onStepAction(step: SetupStep) {
        if (step.id == StepId.NOTIFICATIONS && Build.VERSION.SDK_INT >= 33) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (step.id == StepId.BRAND) { brandDialog = true; return }
        if (step.id == StepId.SERVER) { SirenService.start(this, reconnect = true); return }
        openSettings(step.id)
    }

    private fun openSettings(id: StepId) {
        val intent = SetupChecks.settingsIntent(this, id) ?: return
        try { startActivity(intent) } catch (e: ActivityNotFoundException) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$packageName")))
        }
    }

    private fun sendTest(level: String) {
        testAt = level to TestAlarmReceiver.schedule(this, level)
    }

    @Composable
    private fun SetupScreen() {
        val blocked = false // Play services no longer needed (no Firebase)
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("SIREN", color = Red, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
            Text("Make sure Siren can wake you", color = Ink, fontSize = 28.sp, lineHeight = 32.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            val left = SetupChecks.stepsLeft(steps)
            Text(
                "Critical alerts must ring through silent mode and Do Not Disturb. " +
                    if (left == 0) "All ${steps.size} steps done." else "$left of ${steps.size} steps left.",
                color = Muted, fontSize = 15.sp,
            )
            if (volumeZero) {
                Notice("Alarm volume is off. Turn up the alarm volume, or critical alerts will be silent.")
            }
            Column(
                Modifier.fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                steps.forEachIndexed { i, s ->
                    if (i > 0) Divider(color = Border)
                    StepRow(s)
                }
            }
            Button(
                onClick = { sendTest(TestAlarmReceiver.LEVEL_CRITICAL) },
                enabled = !blocked && testAt == null,
                modifier = Modifier.fillMaxWidth().height(60.dp),
                shape = RoundedCornerShape(30.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White),
            ) { Text("Send a test alert", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            testAt?.let { (level, at) -> TestCountdown(level, at) }
            Text(
                "Lock the phone and turn on Do Not Disturb first. Do the test again after every phone update.",
                color = Muted, fontSize = 14.sp,
            )
            TextButton(
                onClick = { sendTest(TestAlarmReceiver.LEVEL_AMBER) },
                enabled = !blocked && testAt == null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Send an amber (warning) test", fontSize = 15.sp) }
        }
        if (brandDialog) BrandDialog()
    }

    @Composable
    private fun TestCountdown(level: String, at: Long) {
        var now by androidx.compose.runtime.remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(at) {
            while (System.currentTimeMillis() < at) { now = System.currentTimeMillis(); delay(250) }
            testAt = null
        }
        val secs = ((at - now).coerceAtLeast(0) + 999) / 1000
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${if (level == TestAlarmReceiver.LEVEL_AMBER) "Amber test" else "Test alarm"} in $secs s. Lock the phone now.",
                color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { TestAlarmReceiver.cancel(this@MainActivity, level); testAt = null }) { Text("Cancel") }
        }
    }

    @Composable
    private fun StepRow(s: SetupStep) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (s.done) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = if (s.done) "Done" else "To do",
                tint = if (s.done) Green else AmberIcon,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(s.detail, color = Muted, fontSize = 14.sp)
            }
            if (s.done) {
                Text("Done", color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            } else if (s.actionLabel.isNotEmpty() && (s.id != StepId.FULL_SCREEN || Build.VERSION.SDK_INT >= 34)) {
                Button(
                    onClick = { onStepAction(s) },
                    modifier = Modifier.height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White),
                ) { Text(s.actionLabel, fontSize = 14.sp) }
            }
        }
    }

    @Composable
    private fun Notice(text: String) {
        Row(
            Modifier.fillMaxWidth()
                .background(Color(0xFFFEF2F2), RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = Red)
            Spacer(Modifier.width(12.dp))
            Text(text, color = Color(0xFF7F1D1D), fontSize = 15.sp)
        }
    }

    @Composable
    private fun BrandDialog() {
        val help = SetupChecks.brandHelp(Build.MANUFACTURER) ?: return
        AlertDialog(
            onDismissRequest = { brandDialog = false },
            title = { Text("${help.name}: keep Siren running") },
            text = { Text(help.steps) },
            confirmButton = {
                TextButton(onClick = { SetupChecks.markBrandDone(this); brandDialog = false; refresh() }) { Text("I've done this") }
            },
            dismissButton = {
                TextButton(onClick = { openSettings(StepId.BRAND) }) { Text("Open settings") }
            },
        )
    }
}
