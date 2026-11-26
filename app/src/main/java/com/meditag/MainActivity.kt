package com.meditag

import androidx.compose.material3.RadioButton
import androidx.compose.foundation.clickable
import android.content.Context
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.app.Activity
import android.media.RingtoneManager
import android.provider.OpenableColumns
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

data class Issue(val text: String, val action: String, val onClick: () -> Unit)

class MainActivity : ComponentActivity() {
    private var nfc: NfcAdapter? = null

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Lang.wrap(newBase))

    /** Si no es null, la próxima etiqueta leída se asigna al medicamento en edición. */
    var tagCapture: ((String) -> Unit)? by mutableStateOf<((String) -> Unit)?>(null)
    var issues: List<Issue> by mutableStateOf<List<Issue>>(emptyList())
        private set

    var soundName: String by mutableStateOf("")
        private set

    private val ringtonePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = res.data?.let {
                IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            }
            if (uri == null) AlarmSound.set(this, null, null)
            else AlarmSound.set(this, uri, runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull())
            refreshSound()
        }

    private val audioPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            AlarmSound.set(this, uri, name ?: getString(R.string.audio_file))
            refreshSound()
        }

    fun pickRingtone() {
        ringtonePicker.launch(
            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_RINGTONE)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.alarm_sound_title))
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, AlarmSound.uri(this))
        )
    }

    fun pickAudioFile() = audioPicker.launch(arrayOf("audio/*"))

    /** Copia leída y pendiente de confirmar. */
    var pendingImport: Backup.Pending? by mutableStateOf<Backup.Pending?>(null)

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@registerForActivityResult
            val msg = runCatching { Backup.export(this, uri) }
                .getOrElse { getString(R.string.export_failed, it.message ?: "") }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching { Backup.read(this, uri) }
                .onSuccess { pendingImport = it }
                .onFailure {
                    Toast.makeText(this, getString(R.string.invalid_file, it.message ?: ""), Toast.LENGTH_LONG).show()
                }
        }

    fun exportBackup() = exportLauncher.launch(Backup.suggestedName())

    /** Versión nueva disponible (se muestra un aviso arriba en la pantalla principal). */
    var newVersion: UpdateCheck.Available? by mutableStateOf<UpdateCheck.Available?>(null)
        private set

    /**
     * Comprueba solo, sin pulsar nada, al abrir la app (como mucho una vez al día y si está
     * activada la comprobación en Acerca de). Si hay versión nueva: notificación + aviso.
     */
    private fun checkUpdatesOnOpen() {
        newVersion = AutoUpdate.pendingUpdate(this)
        if (!AutoUpdate.dueOnOpen(this)) return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            val r = UpdateCheck.check()
            AutoUpdate.recordCheck(this@MainActivity, r)
            if (r is UpdateCheck.Available) AutoUpdate.notifyIfNew(this@MainActivity, r.name, r.url)
            newVersion = AutoUpdate.pendingUpdate(this@MainActivity)
        }
    }

    /** Nombre de la carpeta de la copia automática (para mostrarla). */
    var backupFolderName: String? by mutableStateOf<String?>(null)
        private set

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            AutoBackup.setFolder(this, uri)
            backupFolderName = AutoBackup.folderName(this)
            Toast.makeText(this, getString(R.string.folder_chosen, backupFolderName ?: ""), Toast.LENGTH_SHORT).show()
        }

    fun pickBackupFolder() = folderPicker.launch(AutoBackup.folder(this))

    private val sheetLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
            if (uri == null) return@registerForActivityResult
            val o = pendingExport ?: ExportOptions(0, Kind.entries.toSet())
            val msg = runCatching { Export.write(this, uri, o) }
                .getOrElse { getString(R.string.export_failed, it.message ?: "") }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

    /** Opciones elegidas en el diálogo, a la espera de que el usuario elija dónde guardar. */
    private var pendingExport: ExportOptions? = null

    fun exportReport(o: ExportOptions) {
        pendingExport = o
        sheetLauncher.launch(Export.fileName())
    }

    private val pdfLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
            if (uri == null) return@registerForActivityResult
            val o = pendingExport ?: ExportOptions(0, Kind.entries.toSet())
            runCatching { Report.write(this, uri, o) }
                .onSuccess { msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    // Lo abre para verlo o compartirlo
                    runCatching {
                        startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    }
                }
                .onFailure { Toast.makeText(this, getString(R.string.pdf_failed, it.message ?: ""), Toast.LENGTH_LONG).show() }
        }

    fun exportPdf(o: ExportOptions) {
        pendingExport = o
        pdfLauncher.launch(Report.fileName())
    }
    fun importBackup() = importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))

    fun confirmImport() {
        val p = pendingImport ?: return
        pendingImport = null
        Backup.apply(this, p)
        Toast.makeText(this, getString(R.string.imported_n, p.meds.size), Toast.LENGTH_LONG).show()
    }

    fun refreshSound() {
        soundName = AlarmSound.name(this)
        dndAccess = getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        Notifications.createChannels(this) // crea el canal "No molestar" si ya hay acceso
    }

    var dndAccess: Boolean by mutableStateOf(false)
        private set

    fun requestDndAccess() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshIssues() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MedRepo.refreshHistory(this) // por si ha cambiado el idioma
        nfc = NfcAdapter.getDefaultAdapter(this)
        AlarmScheduler.scheduleAll(this)
        if (savedInstanceState == null) handleNfcIntent(intent)
        setContent { MediTagTheme { MainScreen(this) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNfcIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshIssues()
        refreshSound()
        backupFolderName = AutoBackup.folderName(this)
        checkUpdatesOnOpen()
        nfc?.enableReaderMode(this, { tag -> onTag(Nfc.tagId(tag)) }, Nfc.READER_FLAGS, null)
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
    }

    /** Etiqueta escaneada con la app cerrada o en segundo plano. */
    private fun handleNfcIntent(intent: Intent?) {
        val a = intent?.action ?: return
        if (a != NfcAdapter.ACTION_TECH_DISCOVERED && a != NfcAdapter.ACTION_TAG_DISCOVERED) return
        val tag = IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, Tag::class.java) ?: return
        onTag(Nfc.tagId(tag))
    }

    private fun onTag(id: String) = runOnUiThread {
        val capture = tagCapture
        if (capture != null) {
            capture(id)
            tagCapture = null
            Toast.makeText(this, getString(R.string.tag_read, id), Toast.LENGTH_SHORT).show()
        } else {
            val r = DoseManager.onTagScanned(this, id)
            if (r.measureItem != null) startActivity(MeasureActivity.intent(this, r.measureItem, r.measureSlot))
            else Toast.makeText(this, r.message, Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("BatteryLife")
    fun refreshIssues() {
        val list = mutableListOf<Issue>()
        val adapter = nfc
        if (adapter == null) {
            list += Issue(getString(R.string.issue_no_nfc), "") {}
        } else if (!adapter.isEnabled) {
            list += Issue(getString(R.string.issue_nfc_off), getString(R.string.turn_on)) {
                startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            list += Issue(getString(R.string.issue_notif), getString(R.string.allow)) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= 34 &&
            !getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        ) {
            list += Issue(getString(R.string.issue_fullscreen), getString(R.string.allow)) {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            }
        }
        if (!AlarmScheduler.canExact(this) && Build.VERSION.SDK_INT >= 31) {
            list += Issue(getString(R.string.issue_exact), getString(R.string.allow)) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            list += Issue(getString(R.string.issue_battery), getString(R.string.remove)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }
        issues = list
        AlarmScheduler.scheduleAll(this)
    }
}

// ---------------------------------------------------------------- UI

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(act: MainActivity) {
    val meds by MedRepo.meds.collectAsState()
    val history by MedRepo.history.collectAsState()
    val ringing by AlarmService.ringing.collectAsState()
    var editor by remember { mutableStateOf<Medication?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var confirmSkip by remember { mutableStateOf<Pair<Medication, Int>?>(null) }
    var confirmDisable by remember { mutableStateOf<Medication?>(null) }
    var showSound by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showReports by remember { mutableStateOf(false) }
    var showLang by remember { mutableStateOf(false) }
    var compact by remember { mutableStateOf(ViewPrefs.compact(act)) }
    var expanded by remember { mutableStateOf(emptySet<Int>()) } // desplegados en vista compacta
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); now = LocalDateTime.now() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MediTag") },
                actions = {
                    // Vista compacta (una línea por elemento) o ampliada (tarjeta completa)
                    TextButton(onClick = { compact = !compact; ViewPrefs.setCompact(act, compact); expanded = emptySet() }) {
                        Text(stringResource(if (compact) R.string.view_expand else R.string.view_compact))
                    }
                    TextButton(onClick = { showSound = true }) { Text(stringResource(R.string.btn_alarm)) }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editor = null; showEditor = true }) { Text(stringResource(R.string.btn_add)) }
        }
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            act.newVersion?.let { nv ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.new_version_banner, nv.name), Modifier.weight(1f),
                                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Button(onClick = {
                                runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(nv.url))) }
                            }) { Text(stringResource(R.string.download)) }
                        }
                    }
                }
            }
            if (ringing.isNotEmpty()) item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFC40000))) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.alarm_ringing), color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Button(onClick = {
                            act.startActivity(Intent(act, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text(stringResource(R.string.open)) }
                    }
                }
            }
            items(act.issues) { issue ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(issue.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (issue.action.isNotEmpty()) TextButton(onClick = issue.onClick) { Text(issue.action) }
                    }
                }
            }
            if (meds.isEmpty()) item {
                Text(
                    stringResource(R.string.empty_list),
                    Modifier.padding(vertical = 24.dp), style = MaterialTheme.typography.bodyLarge
                )
            }
            items(meds, key = { it.id }) { med ->
                if (compact && med.id !in expanded) {
                    CompactRow(med, now) { expanded = expanded + med.id }
                    return@items
                }
                if (compact) TextButton(onClick = { expanded = expanded - med.id }) { Text(stringResource(R.string.fold, med.name)) }
                MedCard(
                    med = med, now = now,
                    onEdit = { editor = med; showEditor = true },
                    onSkip = { i -> confirmSkip = med to i },
                    onToggle = { enabled ->
                        // Desactivar pide confirmación (evita apagarlo por un toque sin querer)
                        if (enabled) setEnabled(act, med, true) else confirmDisable = med
                    },

                )
            }
            item {
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilledTonalButton(onClick = { showReports = true }) { OneLine(stringResource(R.string.btn_reports)) }
                    OutlinedButton(onClick = { showBackup = true }) { OneLine(stringResource(R.string.btn_backup)) }
                    OutlinedButton(onClick = { showAbout = true }) { OneLine(stringResource(R.string.btn_about)) }
                    OutlinedButton(onClick = { showLang = true }) { OneLine(stringResource(R.string.btn_language)) }
                }
                Text(
                    "MediTag ${BuildConfig.VERSION_NAME}",
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    style = MaterialTheme.typography.labelSmall, color = Color.Gray,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }

    if (showEditor) EditorDialog(initial = editor, act = act, onDismiss = { showEditor = false })
    if (showSound) SoundDialog(act, onDismiss = { showSound = false })
    if (showAbout) AboutDialog(act, onDismiss = { showAbout = false })
    if (showLang) LanguageDialog(act, onDismiss = { showLang = false })
    if (showBackup) BackupDialog(act, onDismiss = { showBackup = false })
    if (showReports) ReportsScreen(
        history = history,
        onExcel = { act.exportReport(it) },
        onPdf = { act.exportPdf(it) },
        onDismiss = { showReports = false },
    )
    act.pendingImport?.let { p ->
        ImportConfirmDialog(p, onConfirm = { act.confirmImport() }, onDismiss = { act.pendingImport = null })
    }

    confirmDisable?.let { med ->
        ConfirmDisableDialog(
            med = med,
            onConfirm = { setEnabled(act, med, false); confirmDisable = null },
            onDismiss = { confirmDisable = null },
        )
    }

    confirmSkip?.let { (med, i) ->
        AlertDialog(
            onDismissRequest = { confirmSkip = null },
            title = { Text(stringResource(R.string.cancel_dose)) },
            text = {
                Text(
                    stringResource(
                        R.string.skip_text,
                        med.name + if (med.multi) stringResource(R.string.skip_slot, med.slots[i].label) else ""
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { DoseManager.skip(act, med, i); confirmSkip = null }) { Text(stringResource(R.string.cancel_dose)) }
            },
            dismissButton = { TextButton(onClick = { confirmSkip = null }) { Text(stringResource(R.string.back)) } }
        )
    }
}

@Composable
fun OneLine(text: String) = Text(text, maxLines = 1, softWrap = false)

/** Texto y color del estado de la toma [i] de hoy. */
fun slotLine(ctx: Context, med: Medication, i: Int, now: LocalDateTime): Pair<String, Color> {
    val slot = med.slots[i]
    val st = med.state(i)
    return when (med.slotStatus(i, now)) {
        DoseStatus.PENDING -> ctx.getString(R.string.st_pending, fmt(slot.start)) to Color(0xFF757575)
        DoseStatus.DUE -> ctx.getString(R.string.st_due, fmt(slot.end)) to Color(0xFFEF6C00)
        DoseStatus.OVERDUE ->
            (if (med.repeatPending(i)) ctx.getString(R.string.st_overdue_repeat, hhmm(st.nextRepeatAt))
            else ctx.getString(R.string.st_overdue)) to Color(0xFFC62828)
        DoseStatus.TAKEN -> ctx.getString(R.string.st_done, ctx.getString(med.kind.doneState), hhmm(st.takenAt)) to Color(0xFF2E7D32)
        DoseStatus.SKIPPED -> ctx.getString(R.string.st_cancelled_today) to Color(0xFF757575)
        DoseStatus.MISSED -> ctx.getString(if (med.isMeasurement) R.string.st_missed_measure else R.string.st_missed) to Color(0xFFC62828)
        DoseStatus.INACTIVE -> ctx.getString(R.string.st_inactive) to Color(0xFF9E9E9E)
        else -> "" to Color.Gray
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedCard(
    med: Medication, now: LocalDateTime,
    onEdit: () -> Unit, onSkip: (Int) -> Unit, onToggle: (Boolean) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Estado general (no depende de la toma)
    val general: Pair<String, Color>? = when {
        !med.enabled -> ctx.getString(R.string.st_disabled) to Color(0xFF9E9E9E)
        med.mode == Mode.ON_DEMAND -> {
            val n = med.todayCount()
            when {
                n == 1 -> ctx.getString(R.string.st_today_once, med.takenTimeText())
                n > 1 -> ctx.getString(R.string.st_today_n, n, med.takenTimeText())
                med.takenAt > 0 -> ctx.getString(R.string.st_last, med.takenDateTimeText())
                else -> ctx.getString(R.string.st_none)
            } to Color(0xFF00796B)
        }
        !med.isScheduledOn(now.toLocalDate()) -> {
            val next = med.nextScheduled(now.toLocalDate().plusDays(1))
            (if (next != null) ctx.getString(R.string.st_not_today, fmtDay(ctx, next)) else ctx.getString(R.string.st_no_more_days)) to Color(0xFF757575)
        }
        else -> null
    }
    val open = if (general == null) med.currentOpenSlot(now) else null
    // Toma cancelada hoy (la más reciente): se puede deshacer
    val skipped = if (general == null) med.slots.indices.lastOrNull { med.slotStatus(it, now) == DoseStatus.SKIPPED } else null
    val readingsVersion by MedRepo.readingsVersion.collectAsState()
    val last = if (med.isMeasurement) remember(med.id, readingsVersion) { Store.lastReading(ctx, med.id) } else null
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${med.kind.icon} ${med.name}", style = MaterialTheme.typography.titleLarge)
                    Text(med.describe(ctx), style = MaterialTheme.typography.bodyMedium)
                }
                // Anclar: sale siempre arriba de la lista
                TextButton(
                    onClick = { MedRepo.upsert(ctx, med.copy(pinned = !med.pinned)) },
                    modifier = Modifier.alpha(if (med.pinned) 1f else 0.35f)
                ) { Text("📌", fontSize = 20.sp) }
                Switch(checked = med.enabled, onCheckedChange = onToggle)
            }
            Spacer(Modifier.height(6.dp))
            if (general != null) {
                Text(general.first, color = general.second, fontWeight = FontWeight.SemiBold)
            } else if (!med.multi) {
                val (t, c) = slotLine(ctx, med, 0, now)
                Text(t, color = c, fontWeight = FontWeight.SemiBold)
            } else {
                // Una línea por toma
                med.slots.indices.forEach { i ->
                    val (t, c) = slotLine(ctx, med, i, now)
                    Row(Modifier.padding(vertical = 1.dp)) {
                        Text(
                            med.slots[i].label, Modifier.width(96.dp),
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
                        )
                        Text(t, color = c, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (med.isMeasurement) Text(
                last?.let { ctx.getString(R.string.last_reading, it.summary(ctx), it.time.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm"))) }
                    ?: ctx.getString(R.string.no_readings),
                style = MaterialTheme.typography.bodySmall
            )
            Text(ctx.getString(R.string.tag_label, med.tagId), style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            // FlowRow: si no caben en una línea, los botones pasan a la siguiente en vez de partirse.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                if (med.isMeasurement && med.enabled) {
                    Button(onClick = { MeasureActivity.openManual(ctx, med) }) { OneLine(ctx.getString(R.string.add_reading)) }
                }
                if (skipped != null) {
                    OutlinedButton(onClick = {
                        DoseManager.uncancel(ctx, med, skipped)
                        android.widget.Toast.makeText(ctx, ctx.getString(R.string.uncancel_done), android.widget.Toast.LENGTH_LONG).show()
                    }) {
                        OneLine(if (med.multi) ctx.getString(R.string.uncancel_at, fmt(med.slots[skipped].start)) else ctx.getString(R.string.uncancel))
                    }
                }
                if (open != null) {
                    OutlinedButton(onClick = { onSkip(open) }) {
                        OneLine(if (med.multi) ctx.getString(R.string.cancel_dose_at, fmt(med.slots[open].start)) else ctx.getString(R.string.cancel_dose))
                    }
                }
                TextButton(onClick = onEdit) { OneLine(ctx.getString(R.string.edit)) }
            }
        }
    }
}

fun setEnabled(act: MainActivity, med: Medication, enabled: Boolean) {
    val m = med.copy(enabled = enabled)
    MedRepo.upsert(act, m)
    AlarmScheduler.schedule(act, m)
    if (!enabled) for (i in med.slots.indices) AlarmService.stop(Occ.key(med.id, i))
    MedRepo.logItem(act, if (enabled) "Activado" else "Desactivado", med)
}

/** Confirmación para desactivar; si no se responde en 5 s, se cierra sin desactivar. */
@Composable
fun ConfirmDisableDialog(med: Medication, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var left by remember(med.id) { mutableStateOf(5) }
    LaunchedEffect(med.id) {
        while (left > 0) { delay(1000); left-- }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.disable_q, med.name)) },
        text = {
            Text(stringResource(R.string.disable_text, left))
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.disable)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.no_countdown, left)) } }
    )
}

/** Selector de idioma (como en LeeTuAgenda). Basta con elegir: la app se recarga en ese idioma. */
@Composable
fun LanguageDialog(act: MainActivity, onDismiss: () -> Unit) {
    val current = remember { Lang.current(act) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.language_title)) },
        text = {
            Column {
                Lang.OPTIONS.forEach { (tag, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onDismiss(); if (tag != current) Lang.set(act, tag) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = tag == current, onClick = { onDismiss(); if (tag != current) Lang.set(act, tag) })
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.lang_note), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

/** Preferencias de la pantalla principal. */
object ViewPrefs {
    private const val KEY = "compact_view"
    fun compact(ctx: android.content.Context) = MedRepo.prefs(ctx).getBoolean(KEY, false)
    fun setCompact(ctx: android.content.Context, on: Boolean) = MedRepo.prefs(ctx).edit().putBoolean(KEY, on).apply()
}

/** Estado de hoy en pocas palabras, para la vista compacta. */
fun shortStatus(ctx: Context, med: Medication, now: LocalDateTime): Pair<String, Color> {
    if (!med.enabled) return ctx.getString(R.string.st_disabled) to Color(0xFF9E9E9E)
    if (med.mode == Mode.ON_DEMAND) {
        val n = med.todayCount()
        return (if (n > 0) ctx.getString(R.string.cs_today_n, n) else ctx.getString(R.string.cs_on_demand)) to Color(0xFF00897B)
    }
    if (!med.isScheduledOn(now.toLocalDate())) {
        val next = med.nextScheduled(now.toLocalDate().plusDays(1))
        return (if (next != null) ctx.getString(R.string.cs_next, fmtDay(ctx, next)) else ctx.getString(R.string.cs_no_dates)) to Color(0xFF757575)
    }
    val st = med.slots.indices.map { med.slotStatus(it, now) }
    val doneCount = st.count { it == DoseStatus.TAKEN }
    return when {
        st.any { it == DoseStatus.OVERDUE } -> ctx.getString(R.string.cs_overdue) to Color(0xFFC62828)
        st.any { it == DoseStatus.DUE } -> ctx.getString(R.string.cs_due) to Color(0xFFEF6C00)
        st.any { it == DoseStatus.MISSED } -> ctx.getString(R.string.cs_missed) to Color(0xFFC62828)
        st.all { it == DoseStatus.TAKEN || it == DoseStatus.SKIPPED || it == DoseStatus.INACTIVE } ->
            (if (doneCount > 0) "✔ " + (if (med.multi) "$doneCount/${med.slots.size}" else hhmm(med.state(st.indexOfFirst { it == DoseStatus.TAKEN }).takenAt))
            else ctx.getString(R.string.cs_cancelled)) to Color(0xFF2E7D32)
        else -> {
            val next = med.slots.indices.first { st[it] == DoseStatus.PENDING }
            ((if (med.multi && doneCount > 0) "✔ $doneCount/${med.slots.size} · " else "") + ctx.getString(R.string.cs_at, fmt(med.slots[next].start))) to Color(0xFF757575)
        }
    }
}

/** Una línea por elemento: icono, nombre, 📌 y estado de hoy. Tocar para desplegar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompactRow(med: Medication, now: LocalDateTime, onExpand: () -> Unit) {
    val (txt, col) = shortStatus(androidx.compose.ui.platform.LocalContext.current, med, now)
    Card(onClick = onExpand, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${med.kind.icon} ${med.name}", Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (med.enabled) Color.Unspecified else Color(0xFF9E9E9E)
            )
            if (med.pinned) Text("📌", Modifier.padding(horizontal = 4.dp))
            Text(txt, color = col, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
    }
}
