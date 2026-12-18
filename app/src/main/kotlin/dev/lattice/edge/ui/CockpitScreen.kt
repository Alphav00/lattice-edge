package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.foundation.layout.Box
import dev.lattice.edge.ui.components.ScrollSelectedIntoView
import dev.lattice.edge.ui.components.horizontalScrollFade
import dev.lattice.edge.ui.components.rememberStripSpans
import dev.lattice.edge.ui.components.stripSpan
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lattice.edge.horus.BeaconReading
import dev.lattice.edge.horus.BeaconState
import dev.lattice.edge.horus.CockpitPrefs
import dev.lattice.edge.horus.DeviceHorusKey
import dev.lattice.edge.horus.HorusClient
import dev.lattice.edge.horus.HorusSigning
import dev.lattice.edge.horus.HorusTrust
import dev.lattice.edge.horus.Sighting
import dev.lattice.edge.horus.SkillAction
import dev.lattice.edge.horus.SkillPlanItem
import dev.lattice.edge.horus.SkillStore
import dev.lattice.edge.horus.TinkEd25519Verifier
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.isHellscape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cockpitTabs = listOf("Telemetry", "Sign", "Upload", "Skills", "Key")

@Composable
private fun cockpitButtonShape(): Shape =
    if (isHellscape() || isColdOccult()) MaterialTheme.shapes.small else ButtonDefaults.shape

/**
 * Horus cockpit (the dock's Horus tab): the Candy Cockpit deck's Horus jobs, native. Telemetry reads the beacon and checks it
 * against golden K1/K2; Sign signs notes with this phone's agent key; Upload posts a signed sighting;
 * Skills pulls content-addressed skill bundles; Key shows the device public key to register.
 * No secret is shown, logged or sent: uploads are authorised by signature alone.
 */
@Composable
fun CockpitScreen(onClose: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val client = remember { HorusClient() }
    val key = remember { DeviceHorusKey(ctx.applicationContext) }
    val prefs = remember { CockpitPrefs(ctx.applicationContext) }
    val skills = remember { SkillStore(ctx.applicationContext, client) }

    var tab by rememberSaveable { mutableStateOf(0) }
    var reading by remember { mutableStateOf<BeaconReading?>(null) }
    var readAtMs by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }

    // A failed read shows as unreachable instead of escaping into the screen's scope, where it would crash the
    // app; busy is cleared on every path (hardening H7).
    suspend fun refresh() {
        busy = true
        try {
            reading = withContext(Dispatchers.IO) { client.readBeacon(TinkEd25519Verifier) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            reading = BeaconReading(BeaconState.UNREACHABLE, detail = "read failed: ${e.javaClass.simpleName}")
        } finally {
            readAtMs = System.currentTimeMillis()
            busy = false
        }
    }

    // Poll once a minute while the cockpit is open (the beacon's own period is 120 s or more).
    // H4: only while the screen is started; a backgrounded app no longer polls the beacon.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                refresh()
                delay(60_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Horus cockpit ⚛", style = MaterialTheme.typography.titleLarge)
            onClose?.let { TextButton(onClick = it) { Text("Close") } }
        }
        // AUD-010: same overflow treatment as the Status strip. AUD-015: the open tab is no longer inert.
        val tabScroll = rememberScrollState()
        val tabSpans = rememberStripSpans()
        ScrollSelectedIntoView(tabScroll, tabSpans, tab)
        Row(Modifier.fillMaxWidth().horizontalScrollFade(tabScroll).horizontalScroll(tabScroll)) {
            cockpitTabs.forEachIndexed { i, label ->
                Box(Modifier.stripSpan(tabSpans, i)) {
                    if (i == tab) Button(onClick = { tab = i }, shape = cockpitButtonShape()) { Text(label) }
                    else OutlinedButton(onClick = { tab = i }, shape = cockpitButtonShape()) { Text(label) }
                }
                Spacer(Modifier.padding(end = 6.dp))
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (tab) {
                0 -> TelemetryTab(reading, readAtMs, busy) { scope.launch { refresh() } }
                1 -> SignTab(key, prefs) { clipboard.setText(AnnotatedString(it)) }
                2 -> UploadTab(reading, key, prefs, client)
                3 -> SkillsTab(skills)
                else -> KeyTab(key) { clipboard.setText(AnnotatedString(it)) }
            }
        }
    }
}

@Composable
private fun TelemetryTab(r: BeaconReading?, readAtMs: Long, busy: Boolean, onRefresh: () -> Unit) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { nowMs = System.currentTimeMillis(); delay(1_000) } }
    }
    if (r == null) {
        Text(if (busy) "Reading beacon…" else "No reading yet.")
        return
    }
    val color = when (r.state) {
        BeaconState.FRESH -> when {
            isHellscape() -> HellscapePalette.bile
            isColdOccult() -> ColdOccultPalette.local
            else -> Color(0xFF2E7D32)
        }
        BeaconState.STALE, BeaconState.DANGER -> when {
            isHellscape() -> HellscapePalette.sulfur
            isColdOccult() -> ColdOccultPalette.caution
            else -> Color(0xFFE65100)
        }
        else -> when {
            isHellscape() -> HellscapePalette.blood
            isColdOccult() -> ColdOccultPalette.fault
            else -> Color(0xFFC62828)
        }
    }
    Text(r.state.name, style = MaterialTheme.typography.headlineMedium, color = color, fontWeight = FontWeight.Bold)
    Text(r.detail, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(8.dp))
    val drift = (nowMs - readAtMs) / 1000
    Field("seq", r.seq?.toString())
    Field("light", r.light)
    Field("period", r.periodS?.let { "$it s" })
    Field("expires in", r.secondsLeft?.let { "${it - drift} s" })
    Field("chart sha256_12", r.chartSha12)
    Field("latency", r.latencyMs?.let { "${it} ms" })
    Field("read", "${drift}s ago")
    Spacer(Modifier.height(12.dp))
    Button(onClick = onRefresh, enabled = !busy, shape = cockpitButtonShape()) { Text(if (busy) "Reading…" else "Refresh") }
    Spacer(Modifier.height(8.dp))
    Text(
        "Fresh means: chart bytes match the epoch, the signature verifies under golden K1 or K2, " +
            "and now is before exp. Beacon-lag (TXT vs chart) is not checked here yet.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SignTab(key: DeviceHorusKey, prefs: CockpitPrefs, onCopy: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var out by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Text("Sign a note with this phone's Horus agent key. Anyone with the registered public key can check it.")
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(160.dp), label = { Text("Note") })
    Spacer(Modifier.height(8.dp))
    Button(enabled = text.isNotBlank(), shape = cockpitButtonShape(), onClick = {
        scope.launch {
            err = null
            runCatching {
                withContext(Dispatchers.Default) {
                    val note = HorusSigning.signNote(text, prefs.agent, key, System.currentTimeMillis() / 1000)
                    check(HorusSigning.verifyNote(note, HorusTrust.b64uDecode(key.publicKeyB64u), TinkEd25519Verifier)) {
                        "self-check failed"
                    }
                    note.render()
                }
            }.onSuccess { out = it }.onFailure { err = it.message ?: "signing failed"; out = null }
        }
    }) { Text("Sign") }
    val errorInk = if (isHellscape()) HellscapePalette.blood else if (isColdOccult()) ColdOccultPalette.fault else Color(0xFFC62828)
    if (prefs.agent.isBlank()) Text("Set the agent name on the Upload tab first.", color = errorInk)
    err?.let { Text(it, color = errorInk) }
    out?.let {
        Spacer(Modifier.height(8.dp))
        SelectionContainer { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        TextButton(onClick = { onCopy(it) }) { Text("Copy") }
    }
}

@Composable
private fun UploadTab(reading: BeaconReading?, key: DeviceHorusKey, prefs: CockpitPrefs, client: HorusClient) {
    var agent by rememberSaveable { mutableStateOf(prefs.agent) }
    var node by rememberSaveable { mutableStateOf(prefs.node) }
    var confirm by remember { mutableStateOf<Sighting?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val agentOk = HorusSigning.AGENT.matches(agent)
    val nodeOk = Sighting.NODE.matches(node)

    Text("Upload the current beacon reading to Horus as a signed sighting.")
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(agent, { agent = it; prefs.agent = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Agent name (KV agent:<name>)") }, isError = agent.isNotEmpty() && !agentOk)
    OutlinedTextField(node, { node = it; prefs.node = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Node label (1–16 chars)") }, isError = node.isNotEmpty() && !nodeOk)
    Spacer(Modifier.height(8.dp))
    val sighting = if (nodeOk) reading?.toSighting(node) else null
    Text(sighting?.let { "Will send: ok=${it.ok} seq=${it.seq} latency_ms=${it.latencyMs}" } ?: "No beacon reading to send yet.")
    Button(enabled = agentOk && sighting != null, shape = cockpitButtonShape(), onClick = { confirm = sighting }) { Text("Sign and upload…") }
    result?.let { Text(it) }

    confirm?.let { s ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Upload to horus.pathofphi.com?") },
            text = { Text("Signs ok=${s.ok}, seq=${s.seq} as agent \"$agent\" and posts it. Horus records it publicly in its quorum count.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        result = runCatching {
                            withContext(Dispatchers.IO) {
                                val req = HorusSigning.signSighting(s, agent, key, System.currentTimeMillis() / 1000)
                                val r = client.upload(req)
                                "HTTP ${r.httpCode} ${r.status}" + when (r.status) {
                                    "unknown_agent" -> ": register this phone's public key (Key tab) as agent:$agent first."
                                    "bad_signature" -> ": the key registered for agent:$agent is not this phone's."
                                    else -> ""
                                }
                            }
                        }.getOrElse { "Upload failed: ${it.javaClass.simpleName}" }
                    }
                }) { Text("Upload") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SkillsTab(store: SkillStore) {
    var plan by remember { mutableStateOf<List<SkillPlanItem>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun check() = scope.launch {
        busy = true
        runCatching { withContext(Dispatchers.IO) { store.plan() } }
            .onSuccess { plan = it; status = null }
            .onFailure { status = "Skills index rejected: ${it.message}" }
        busy = false
    }

    Text("Skill bundles from horus.pathofphi.com. The index needs a valid golden signature, and the URL hashes and every file in the bundle must match, or nothing is kept.")
    Spacer(Modifier.height(8.dp))
    Button(enabled = !busy, shape = cockpitButtonShape(), onClick = { check() }) { Text(if (busy) "Checking…" else "Check for updates") }
    status?.let { Text(it) }
    plan?.let { items ->
        if (items.isEmpty()) Text("The index lists no skills.")
        items.forEach { item ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("${item.entry.name} v${item.entry.version}", fontWeight = FontWeight.SemiBold)
            Text(
                when (item.action) {
                    SkillAction.INSTALL -> "Not installed"
                    SkillAction.UPDATE -> "Installed v${item.installed?.version}; update available"
                    SkillAction.CURRENT -> "Up to date"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (item.action != SkillAction.CURRENT) {
                OutlinedButton(enabled = !busy, shape = cockpitButtonShape(), onClick = {
                    scope.launch {
                        busy = true
                        status = runCatching { withContext(Dispatchers.IO) { store.apply(item.entry) } }
                            .fold({ "Installed ${item.entry.name}, bundle sha256_12 $it" }, { "Not installed: ${it.message}" })
                        busy = false
                        check()
                    }
                }) { Text(if (item.action == SkillAction.INSTALL) "Install" else "Update") }
            }
        }
    }
}

@Composable
private fun KeyTab(key: DeviceHorusKey, onCopy: (String) -> Unit) {
    Text("This phone's Horus agent key", fontWeight = FontWeight.SemiBold)
    Text("Ed25519, made on this phone, sealed by Android Keystore. It is not a golden key.", style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(6.dp))
    SelectionContainer { Text(key.publicKeyB64u, fontFamily = FontFamily.Monospace) }
    Field("fingerprint sha256_12", key.fingerprint12)
    TextButton(onClick = { onCopy(key.publicKeyB64u) }) { Text("Copy public key") }
    Text(
        "To accept uploads, Horus needs this public key in the HORUS KV namespace under agent:<name>. " +
            "That write is done by Chi on the Horus side, never by this app.",
        style = MaterialTheme.typography.bodySmall,
    )
    HorizontalDivider(Modifier.padding(vertical = 10.dp))
    Text("Pinned golden keys (verify only)", fontWeight = FontWeight.SemiBold)
    HorusTrust.GOLDEN_PUBKEYS.forEachIndexed { i, k ->
        Text("K${i + 1}: $k", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
    Text("verification_state: not_verified against /opt/bld-golden/horus/K1.pub and K2.pub.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Field(label: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("$label: ", fontWeight = FontWeight.SemiBold)
        Text(value ?: "—", fontFamily = FontFamily.Monospace)
    }
}
