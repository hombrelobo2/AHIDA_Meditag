package com.meditag

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.ZoneId

/** Qué exportar y de qué periodo. [days] = 0 para todo. */
data class ExportOptions(val days: Int, val kinds: Set<Kind>)

/** Exportación a Excel pensada para entregar al médico: una hoja por tipo. */
object Export {
    val PERIODS = listOf(30 to R.string.period_30d, 90 to R.string.period_3m, 365 to R.string.period_12m, 0 to R.string.period_all)

    /** Nombre del grupo de cada tipo en los informes ("Medicación", "Hábitos"…). */
    fun groupName(ctx: Context, k: Kind): String = ctx.getString(
        when (k) {
            Kind.MEDICATION -> R.string.grp_medication
            Kind.SUPPLEMENT -> R.string.grp_supplements
            Kind.MEASUREMENT -> R.string.grp_measurements
            Kind.HABIT -> R.string.grp_habits
        }
    )

    fun fileName() = "meditag-seguimiento-${LocalDate.now()}.xlsx"

    private fun date(ts: Long) = java.time.Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())

    private fun dt(ts: Long): List<Xlsx.Cell> {
        val z = date(ts)
        return listOf(Xlsx.Date(z.toLocalDate()), Xlsx.Time(z.toLocalTime().withSecond(0).withNano(0)))
    }

    private fun num(v: Number?): Xlsx.Cell = v?.let { Xlsx.Num(it.toDouble()) } ?: Xlsx.Empty
    private fun txt(v: String?): Xlsx.Cell = if (v.isNullOrEmpty()) Xlsx.Empty else Xlsx.Text(v)

    /** Inicio del periodo elegido (epoch millis); 0 = todo. */
    fun since(o: ExportOptions): Long = if (o.days <= 0) 0L
        else LocalDate.now().minusDays(o.days.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun write(base: Context, uri: Uri, o: ExportOptions): String {
        val ctx = Lang.wrap(base)
        fun s(id: Int) = ctx.getString(id)
        val since = since(o)
        val D = s(R.string.col_date); val T = s(R.string.col_time); val NOTE = s(R.string.col_note); val ITEM = s(R.string.col_item)
        val logHeader = listOf(D, T, s(R.string.col_event), s(R.string.col_name), s(R.string.col_slot), s(R.string.col_detail))
        val sheets = mutableListOf<Xlsx.Sheet>()
        var total = 0

        // Tomas y eventos de medicación, complementos y hábitos (de más antiguo a más reciente)
        val events = Store.events(ctx, since).reversed()
        listOf(Kind.MEDICATION, Kind.SUPPLEMENT, Kind.HABIT).forEach { k ->
            if (k !in o.kinds) return@forEach
            val rows = events.filter { it.kind == k }.map { e ->
                dt(e.ts) + listOf(Xlsx.Text(eventLabel(ctx, e.event)), txt(e.itemName), txt(e.slot), txt(detailLabel(ctx, e.detail)))
            }
            if (rows.isNotEmpty()) {
                sheets += Xlsx.Sheet(groupName(ctx, k), logHeader, listOf(12, 7, 30, 26, 13, 40), rows)
                total += rows.size
            }
        }

        // Mediciones: una hoja por tipo de medida
        if (Kind.MEASUREMENT in o.kinds) {
            val rs = Store.readings(ctx, since).reversed()
            fun add(title: String, header: List<String>, widths: List<Int>, rows: List<List<Xlsx.Cell>>) {
                if (rows.isNotEmpty()) { sheets += Xlsx.Sheet(title, header, widths, rows); total += rows.size }
            }
            add(
                s(R.string.sh_bp), listOf(D, T, s(R.string.col_sys), s(R.string.col_dia), s(R.string.col_pulse), NOTE, ITEM),
                listOf(12, 7, 16, 17, 12, 30, 20),
                rs.filter { it.sys != null || it.dia != null }.map {
                    dt(it.ts) + listOf(num(it.sys), num(it.dia), num(it.pulse), txt(it.note), txt(it.itemName))
                }
            )
            add(
                s(R.string.sh_spo2), listOf(D, T, s(R.string.col_spo2), s(R.string.col_pulse), NOTE, ITEM),
                listOf(12, 7, 11, 12, 30, 20),
                rs.filter { it.spo2 != null }.map {
                    dt(it.ts) + listOf(num(it.spo2), num(it.pulse), txt(it.note), txt(it.itemName))
                }
            )
            add(
                s(R.string.sh_glucose), listOf(D, T, s(R.string.col_glucose), s(R.string.col_moment), NOTE, ITEM),
                listOf(12, 7, 15, 18, 30, 20),
                rs.filter { it.glucose != null }.map {
                    dt(it.ts) + listOf(num(it.glucose), txt(it.glucoseCtx?.let { c -> glucoseCtxLabel(ctx, c) }), txt(it.note), txt(it.itemName))
                }
            )
            add(
                s(R.string.sh_weight), listOf(D, T, s(R.string.col_weight), NOTE, ITEM), listOf(12, 7, 11, 30, 20),
                rs.filter { it.weight != null }.map { dt(it.ts) + listOf(num(it.weight), txt(it.note), txt(it.itemName)) }
            )
            add(
                s(R.string.sh_temp), listOf(D, T, s(R.string.col_temp), NOTE, ITEM), listOf(12, 7, 16, 30, 20),
                rs.filter { it.temp != null }.map { dt(it.ts) + listOf(num(it.temp), txt(it.note), txt(it.itemName)) }
            )
            // Cumplimiento de las mediciones (no realizadas, canceladas…)
            val ev = events.filter { it.kind == Kind.MEASUREMENT && it.event != "Medición registrada" }
                .map { e -> dt(e.ts) + listOf(Xlsx.Text(eventLabel(ctx, e.event)), txt(e.itemName), txt(e.slot), txt(detailLabel(ctx, e.detail))) }
            add(s(R.string.sh_measure_log), logHeader, listOf(12, 7, 30, 20, 13, 40), ev)
        }

        if (sheets.isEmpty()) {
            sheets += Xlsx.Sheet(s(R.string.sh_empty), listOf(s(R.string.no_data)), listOf(40), emptyList())
        }
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { Xlsx.write(it, sheets) }
        return if (total == 0) s(R.string.no_data) else ctx.getString(R.string.exported_rows, total, sheets.size)
    }
}

/**
 * Pantalla de informes: se elige periodo y contenido y se genera un Excel o un PDF.
 * Debajo se ve el historial completo del último año.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportsScreen(
    history: List<String>,
    onExcel: (ExportOptions) -> Unit,
    onPdf: (ExportOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var days by remember { mutableStateOf(90) }
    var kinds by remember { mutableStateOf(Kind.entries.toSet()) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ctx.getString(R.string.reports_title), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).padding(start = 8.dp)
                    )
                    TextButton(onClick = onDismiss) { Text(ctx.getString(R.string.close)) }
                }
                HorizontalDivider()
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Text(
                            ctx.getString(R.string.reports_intro),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    item {
                        Text(ctx.getString(R.string.period), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Export.PERIODS.forEach { (d, label) ->
                                FilterChip(selected = days == d, onClick = { days = d }, label = { Text(ctx.getString(label)) })
                            }
                        }
                    }
                    item {
                        Text(ctx.getString(R.string.include), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Kind.entries.forEach { k ->
                                FilterChip(
                                    selected = k in kinds,
                                    onClick = { kinds = if (k in kinds) kinds - k else kinds + k },
                                    label = {
                                        Text("${k.icon} " + Export.groupName(ctx, k))
                                    }
                                )
                            }
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ExportCard(
                                icon = "📗", title = "Excel", subtitle = ctx.getString(R.string.excel_sub),
                                color = Color(0xFF1E7B45), enabled = kinds.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) { onExcel(ExportOptions(days, kinds)) }
                            ExportCard(
                                icon = "📕", title = "PDF", subtitle = ctx.getString(R.string.pdf_sub),
                                color = Color(0xFFB3261E), enabled = kinds.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) { onPdf(ExportOptions(days, kinds)) }
                        }
                    }
                    item {
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                        Text(
                            ctx.getString(R.string.history_n, history.size), style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 10.dp)
                        )
                        Text(
                            ctx.getString(R.string.history_kept),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (history.isEmpty()) item { Text(ctx.getString(R.string.history_empty)) }
                    items(history) { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

/** Botón grande de exportación (icono, título y descripción). */
@Composable
private fun ExportCard(
    icon: String, title: String, subtitle: String, color: Color, enabled: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = if (enabled) color else color.copy(alpha = 0.35f),
        contentColor = Color.White,
        shadowElevation = 3.dp,
        modifier = modifier.heightIn(min = 128.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(icon, fontSize = 30.sp)
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 15.sp)
        }
    }
}
