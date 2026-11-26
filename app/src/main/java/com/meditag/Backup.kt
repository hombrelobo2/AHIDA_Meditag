package com.meditag

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

const val REPO_URL = "https://github.com/hombrelobo2/Meditag_AHIDA"
/** Manual de uso en PDF (siempre la última versión publicada en el repositorio). */
const val MANUAL_URL = "$REPO_URL/raw/main/docs/MediTag-Guia-de-uso.pdf"
const val APK_URL = "$REPO_URL/releases/download/ultima/MediTag-AHIDA.apk"

/** Enlace al APK de una versión concreta, con su número en el nombre (MediTag-AHIDA-vX.Y.Z.apk). */
fun versionedApkUrl(version: String) = "$REPO_URL/releases/download/v$version/MediTag-AHIDA-v$version.apk"
private const val VERSION_URL = "$REPO_URL/releases/download/ultima/version.json"

/** Comprueba en GitHub la última versión publicada. Solo descarga un archivo pequeño; no envía datos. */
object UpdateCheck {
    const val OFFLINE = "offline"
    const val UNKNOWN = "?"

    /** Motivo del fallo en el idioma de la app. */
    fun reasonText(ctx: Context, reason: String): String = when {
        reason == OFFLINE -> ctx.getString(R.string.reason_offline)
        reason == UNKNOWN -> ctx.getString(R.string.reason_unknown)
        reason.startsWith("HTTP ") -> reason.removePrefix("HTTP ").toIntOrNull()?.let { ctx.getString(R.string.reason_http, it) } ?: reason
        else -> reason
    }

    sealed interface Result
    data class UpToDate(val name: String) : Result
    /** [url]: APK de esa versión, con su número en el nombre. */
    data class Available(val name: String, val url: String) : Result
    data class Failed(val reason: String) : Result

    suspend fun check(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            var url = java.net.URL(VERSION_URL)
            var conn: java.net.HttpURLConnection? = null
            var hops = 0
            while (true) { // sigue redirecciones (GitHub redirige a su CDN)
                conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 10_000; readTimeout = 10_000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn!!.responseCode
                if (code in 300..399 && hops++ < 5) {
                    url = java.net.URL(url, conn!!.getHeaderField("Location")); conn!!.disconnect(); continue
                }
                if (code != 200) return@withContext Failed("HTTP $code")
                break
            }
            val c = conn!!
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            c.disconnect()
            val remoteCode = o.getInt("versionCode")
            val remoteName = o.optString("versionName", remoteCode.toString())
            val apkUrl = o.optString("apkUrl").ifBlank { versionedApkUrl(remoteName) }
            if (remoteCode > BuildConfig.VERSION_CODE) Available(remoteName, apkUrl) else UpToDate(BuildConfig.VERSION_NAME)
        } catch (e: java.io.IOException) {
            Failed(OFFLINE)
        } catch (e: Exception) {
            Failed(e.message ?: UNKNOWN)
        }
    }
}

/** Copia de seguridad en JSON: elementos (con pauta y estado), historial y mediciones. */
object Backup {
    private const val FORMAT = 2

    fun suggestedName() = "meditag-${LocalDate.now()}.json"

    fun export(ctx: Context, uri: Uri): String {
        val meds = JSONArray().apply { MedRepo.all(ctx).forEach { put(it.toJson()) } }
        val events = Store.events(ctx)
        val readings = Store.readings(ctx)
        val root = JSONObject()
            .put("app", "MediTag")
            .put("format", FORMAT)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("exportedAt", LocalDateTime.now().toString())
            .put("medications", meds)
            .put("events", JSONArray().apply { events.forEach { put(it.toJson()) } })
            .put("readings", JSONArray().apply { readings.forEach { put(it.toJson()) } })
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(root.toString(1).toByteArray()) }
        return Lang.wrap(ctx).getString(R.string.exported_summary, MedRepo.all(ctx).size, events.size, readings.size)
    }

    /** Lee y valida el archivo; no cambia nada hasta llamar a [apply]. Acepta copias antiguas. */
    fun read(ctx: Context, uri: Uri): Pending {
        val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val root = JSONObject(text)
        require(root.optString("app") == "MediTag") { Lang.wrap(ctx).getString(R.string.not_a_backup) }
        val arr = root.getJSONArray("medications")
        val meds = (0 until arr.length()).map { Medication.fromJson(arr.getJSONObject(it)) }
        val events = root.optJSONArray("events")?.let { e -> (0 until e.length()).map { Event.fromJson(e.getJSONObject(it)) } }
            ?: (root.optJSONArray("history") ?: JSONArray()).let { h -> // formato 1: historial en texto
                (0 until h.length()).mapNotNull { MedRepo.parseLegacy(h.getString(it), meds) }
            }
        val readings = (root.optJSONArray("readings") ?: JSONArray()).let { r ->
            (0 until r.length()).map { Reading.fromJson(r.getJSONObject(it)) }
        }
        return Pending(meds, events, readings, root.optString("exportedAt").take(16).replace('T', ' '))
    }

    data class Pending(val meds: List<Medication>, val events: List<Event>, val readings: List<Reading>, val exportedAt: String)

    fun apply(ctx: Context, p: Pending) {
        MedRepo.all(ctx).forEach {
            AlarmScheduler.cancel(ctx, it.id)
            for (i in it.slots.indices) AlarmService.stop(Occ.key(it.id, i))
        }
        MedRepo.replaceAll(ctx, p.meds, p.events, p.readings)
        MedRepo.log(ctx, "Importada copia de seguridad (${p.meds.size} elementos, ${p.readings.size} mediciones)")
        AlarmScheduler.scheduleAll(ctx)
    }
}

/** Naranja de AHIDA (fondo del logo). */
private val AhidaOrange = androidx.compose.ui.graphics.Color(0xFFED6436)
/** Naranja AHIDA oscurecido para textos y botones sobre fondo claro: contraste 4,9:1 con el blanco. */
private val AhidaOrangeText = androidx.compose.ui.graphics.Color(0xFFC24A20)

/** Color AHIDA para textos y botones: en modo oscuro, el naranja del logo (se lee mejor sobre fondo oscuro). */
@Composable
private fun ahidaColor() = if (androidx.compose.foundation.isSystemInDarkTheme()) AhidaOrange else AhidaOrangeText

@Composable
fun AboutDialog(act: MainActivity, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateCheck.Result?>(null) }
    var auto by remember { mutableStateOf(AutoUpdate.enabled(act)) }
    var lastCheck by remember { mutableStateOf(AutoUpdate.lastCheckText(act)) }
    val orange = ahidaColor()
    val orangeButton = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = orange, contentColor = androidx.compose.ui.graphics.Color.White)
    val orangeText = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = orange)
    val orangeOutlined = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = orange)
    val orangeBorder = androidx.compose.foundation.BorderStroke(1.dp, orange)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(act.getString(R.string.about_title), color = orange) },
        text = {
            Column(
                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // ---- Bloque 1: AHIDA, la app y su autor ----
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.ahida_logo),
                    contentDescription = act.getString(R.string.ahida_logo_desc),
                    contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .background(AhidaOrange)
                )
                Text(act.getString(R.string.version_x, BuildConfig.VERSION_NAME), fontWeight = FontWeight.SemiBold)
                Text(act.getString(R.string.ahida_text), fontWeight = FontWeight.Bold, color = orange)
                Text(act.getString(R.string.about_intro))
                Text(act.getString(R.string.about_features_title), fontWeight = FontWeight.SemiBold, color = orange)
                Text(
                    listOf(
                        R.string.feat_1, R.string.feat_2, R.string.feat_3, R.string.feat_4, R.string.feat_5, R.string.feat_6,
                        R.string.feat_7, R.string.feat_8, R.string.feat_9, R.string.feat_10, R.string.feat_11,
                    ).joinToString("\n") { act.getString(it) },
                    style = MaterialTheme.typography.bodySmall
                )
                Text(act.getString(R.string.about_license), style = MaterialTheme.typography.bodySmall)
                Text(
                    act.getString(R.string.code_by),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // ---- Bloque 2: manual y QR para instalar la app en otro móvil ----
                androidx.compose.material3.OutlinedCard(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    border = orangeBorder
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MANUAL_URL))) } },
                            colors = orangeButton,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(act.getString(R.string.manual)) }
                        Text(act.getString(R.string.qr_title), fontWeight = FontWeight.SemiBold, color = orange)
                        // El QR lleva su propio fondo blanco: se lee también en modo oscuro
                        androidx.compose.foundation.Image(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.qr_apk),
                            contentDescription = act.getString(R.string.qr_desc),
                            modifier = Modifier.size(200.dp)
                        )
                        Text(
                            act.getString(R.string.qr_hint),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }

                // ---- Actualizaciones y enlaces ----
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(act.getString(R.string.auto_update_switch), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.material3.Switch(
                        checked = auto,
                        onCheckedChange = { auto = it; AutoUpdate.setEnabled(act, it) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = orange)
                    )
                }
                Text(
                    (if (auto) act.getString(R.string.auto_update_on) else "") +
                        act.getString(R.string.last_check, lastCheck ?: act.getString(R.string.last_check_none)),
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    enabled = !checking,
                    colors = orangeOutlined,
                    border = orangeBorder,
                    onClick = {
                        checking = true; result = null
                        scope.launch {
                            val r = UpdateCheck.check()
                            AutoUpdate.recordCheck(act, r); lastCheck = AutoUpdate.lastCheckText(act)
                            result = r; checking = false
                        }
                    }
                ) { Text(act.getString(if (checking) R.string.checking else R.string.check_updates)) }
                when (val r = result) {
                    is UpdateCheck.UpToDate -> Text(act.getString(R.string.up_to_date, r.name), color = orange)
                    is UpdateCheck.Available -> {
                        Text(act.getString(R.string.new_version, r.name), fontWeight = FontWeight.SemiBold, color = orange)
                        Text(
                            act.getString(R.string.new_version_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(colors = orangeButton, onClick = {
                            runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url))) }
                        }) { Text(act.getString(R.string.download_x, r.name)) }
                    }
                    is UpdateCheck.Failed -> Text(
                        act.getString(R.string.check_failed, UpdateCheck.reasonText(act, r.reason)),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
                    )
                    null -> {}
                }
                TextButton(colors = orangeText, onClick = {
                    runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))) }
                }) { Text(act.getString(R.string.source_code)) }
                TextButton(colors = orangeText, onClick = {
                    runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$REPO_URL/issues"))) }
                }) { Text(act.getString(R.string.report_issue)) }
            }
        },
        confirmButton = { TextButton(colors = orangeText, onClick = onDismiss) { Text(act.getString(R.string.close)) } }
    )
}

@Composable
fun BackupDialog(act: MainActivity, onDismiss: () -> Unit) {
    var auto by remember { mutableStateOf(AutoBackup.enabled(act)) }
    var days by remember { mutableStateOf(AutoBackup.days(act)) }
    var excel by remember { mutableStateOf(AutoBackup.withExcel(act)) }
    var keep by remember { mutableStateOf(AutoBackup.keep(act).toString()) }
    val folderName = act.backupFolderName
    val last = AutoBackup.lastRun(act)
    fun saveAuto() = AutoBackup.set(act, auto, days, excel, keep.toIntOrNull() ?: 10)

    AlertDialog(
        onDismissRequest = { saveAuto(); onDismiss() },
        title = { Text(act.getString(R.string.backup_title)) },
        text = {
            Column(
                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Copia inmediata, arriba del todo (cuando la copia automática tiene carpeta)
                if (auto && folderName != null) {
                    androidx.compose.material3.Button(
                        onClick = {
                            saveAuto(); AutoBackup.runNow(act)
                            android.widget.Toast.makeText(act, act.getString(R.string.backup_running), android.widget.Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(act.getString(R.string.backup_now)) }
                    if (last > 0) Text(
                        act.getString(
                            R.string.last_backup,
                            java.time.Instant.ofEpochMilli(last).atZone(java.time.ZoneId.systemDefault())
                                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")),
                            AutoBackup.lastResult(act) ?: ""
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                Text(act.getString(R.string.backup_intro))
                TextButton(onClick = { onDismiss(); act.exportBackup() }) { Text(act.getString(R.string.export_file)) }
                TextButton(onClick = { onDismiss(); act.importBackup() }) { Text(act.getString(R.string.import_file)) }
                Text(
                    act.getString(R.string.import_warning),
                    style = MaterialTheme.typography.bodySmall
                )

                androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(act.getString(R.string.auto_backup), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    androidx.compose.material3.Switch(checked = auto, onCheckedChange = { auto = it; saveAuto() })
                }
                Text(
                    act.getString(R.string.auto_backup_hint),
                    style = MaterialTheme.typography.bodySmall
                )
                if (auto) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(act.getString(R.string.folder_x, folderName ?: act.getString(R.string.folder_none)), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { act.pickBackupFolder() }) { Text(act.getString(if (folderName == null) R.string.choose else R.string.change)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1 to act.getString(R.string.every_day), 7 to act.getString(R.string.every_week)).forEach { (d, label) ->
                            androidx.compose.material3.FilterChip(
                                selected = days == d, onClick = { days = d; saveAuto() }, label = { Text(label) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = excel, onCheckedChange = { excel = it; saveAuto() })
                        Text(act.getString(R.string.include_excel), style = MaterialTheme.typography.bodyMedium)
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = keep, onValueChange = { v -> keep = v.filter { it.isDigit() }.take(3) },
                        label = { Text(act.getString(R.string.copies_kept)) }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(act.getString(R.string.oldest_deleted), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { saveAuto(); onDismiss() }) { Text(act.getString(R.string.close)) } }
    )
}

@Composable
fun ImportConfirmDialog(p: Backup.Pending, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(ctx.getString(R.string.import_q)) },
        text = {
            Text(
                ctx.getString(
                    R.string.import_text,
                    if (p.exportedAt.isNotBlank()) ctx.getString(R.string.import_of_date, p.exportedAt) else "",
                    p.meds.size,
                    if (p.meds.isNotEmpty()) " (${p.meds.joinToString { it.name }})" else "",
                    p.events.size, p.readings.size
                )
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(ctx.getString(R.string.btn_import)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(ctx.getString(R.string.cancel)) } }
    )
}
