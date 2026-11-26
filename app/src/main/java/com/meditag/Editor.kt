package com.meditag

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.TextStyle

private val MODE_LABELS = listOf(
    Mode.DAILY to R.string.mode_daily,
    Mode.WEEKDAYS to R.string.mode_weekdays,
    Mode.INTERVAL to R.string.mode_interval,
    Mode.DATES to R.string.mode_dates,
    Mode.ON_DEMAND to R.string.mode_on_demand,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorDialog(initial: Medication?, act: MainActivity, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val today = LocalDate.now()
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var kind by remember { mutableStateOf(initial?.kind ?: Kind.MEDICATION) }
    var alarm by remember { mutableStateOf(initial?.alarm ?: true) }
    var measures by remember { mutableStateOf(initial?.measures ?: setOf(Measure.BP)) }
    var tag by remember { mutableStateOf(initial?.tagId ?: "") }
    // Tomas del día (franjas horarias)
    val slots = remember { mutableStateListOf<Slot>().apply { addAll(initial?.slots ?: listOf(Slot(8 * 60, 10 * 60))) } }
    var mode by remember { mutableStateOf(initial?.mode ?: Mode.DAILY) }
    var weekdays by remember { mutableIntStateOf(initial?.weekdays ?: 0b0011111) }
    var interval by remember { mutableIntStateOf(initial?.intervalDays ?: 2) }
    var anchor by remember { mutableStateOf(initial?.anchorDate?.let(LocalDate::parse) ?: today) }
    var dates by remember { mutableStateOf(initial?.dates ?: emptySet()) }
    var month by remember { mutableStateOf(YearMonth.now()) }
    var error by remember { mutableStateOf<String?>(null) }
    var timeMsg by remember { mutableStateOf<Pair<Int, String>?>(null) } // (toma, mensaje)
    var confirmDelete by remember { mutableStateOf(false) }
    var tagWarning by remember { mutableStateOf<String?>(null) }
    val waiting = act.tagCapture != null

    DisposableEffect(Unit) { onDispose { act.tagCapture = null } }

    // Vista previa: qué días tendrían toma con la pauta actual
    val preview = Medication(
        id = 0, name = "", tagId = "", slots = slots.toList(), mode = mode,
        weekdays = weekdays, intervalDays = interval, anchorDate = anchor.toString(), dates = dates,
    )

    fun save(force: Boolean = false) {
        val sorted = slots.sortedBy { it.start }
        val overlap = (1 until sorted.size).firstOrNull { sorted[it].start < sorted[it - 1].end }
        error = when {
            name.isBlank() -> ctx.getString(R.string.err_name)
            kind == Kind.MEASUREMENT && measures.isEmpty() -> ctx.getString(R.string.err_measures)
            tag.isBlank() -> ctx.getString(R.string.err_tag)
            mode != Mode.ON_DEMAND && sorted.any { it.end - it.start < MIN_RANGE } ->
                ctx.getString(R.string.err_min_range, MIN_RANGE)
            mode != Mode.ON_DEMAND && overlap != null ->
                ctx.getString(R.string.err_overlap, sorted[overlap - 1].label, sorted[overlap].label)
            mode == Mode.WEEKDAYS && weekdays == 0 -> ctx.getString(R.string.err_weekdays)
            mode == Mode.DATES && dates.none { it >= today.toString() } -> ctx.getString(R.string.err_dates)
            else -> null
        }
        if (error != null) return
        val base = initial ?: Medication(id = MedRepo.nextId(ctx), name = "", tagId = "", slots = sorted)
        val newDates = dates.filter { it >= today.minusDays(30).toString() }.toSet()
        // Las tomas que no cambian conservan su estado de hoy (tomada, cancelada…)
        val oldStates = initial?.todayStates().orEmpty()
        val states = sorted.map { sl ->
            initial?.slots?.indexOf(sl)?.takeIf { it >= 0 }?.let { oldStates.getOrNull(it) } ?: SlotState()
        }
        // Si cambian horarios o pauta, las tomas cuya hora ya pasó hoy no cuentan
        // (así no suena nada nada más guardar).
        val changed = initial == null || initial.slots != sorted || initial.mode != mode ||
            initial.weekdays != weekdays || initial.intervalDays != interval ||
            initial.anchorDate != anchor.toString() || initial.dates != newDates
        val med = base.copy(
            name = name.trim(), tagId = tag, slots = sorted,
            kind = kind, measures = if (kind == Kind.MEASUREMENT) measures else emptySet(),
            alarm = alarm,
            mode = mode, weekdays = weekdays, intervalDays = interval,
            anchorDate = anchor.toString(), dates = newDates,
            activeSince = if (changed) System.currentTimeMillis() else base.activeSince,
            stateDate = today.toString(), states = states,
        )
        // Aviso: otro elemento con la misma pegatina coincide en día y hora (un escaneo marcaría los dos)
        if (!force) {
            sharedTagConflict(ctx, med, MedRepo.all(ctx))?.let { tagWarning = it; return }
        }
        MedRepo.upsert(ctx, med)
        // Para las alarmas que ya no correspondan (toma borrada o que ya no cuenta)
        for (k in 0 until MAX_SLOTS) {
            val st = if (k < med.slots.size) med.slotStatus(k) else null
            if (st != DoseStatus.DUE && st != DoseStatus.OVERDUE) AlarmService.stop(Occ.key(med.id, k))
        }
        MedRepo.logItem(ctx, if (initial == null) "Añadido" else "Modificado", med, null, med.describe(ctx))
        AlarmScheduler.schedule(ctx, med)
        onDismiss()
    }

    tagWarning?.let { w ->
        AlertDialog(
            onDismissRequest = { tagWarning = null },
            title = { Text(ctx.getString(R.string.shared_tag_title)) },
            text = { Text(w) },
            confirmButton = { TextButton(onClick = { tagWarning = null; save(force = true) }) { Text(ctx.getString(R.string.save_anyway)) } },
            dismissButton = { TextButton(onClick = { tagWarning = null }) { Text(ctx.getString(R.string.review)) } }
        )
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text(ctx.getString(R.string.cancel)) }
                    Text(
                        if (initial == null) ctx.getString(R.string.new_kind, ctx.getString(kind.label).lowercase()) else ctx.getString(R.string.edit),
                        Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Button(onClick = { save() }) { Text(ctx.getString(R.string.save)) }
                }
                HorizontalDivider()
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Section(ctx.getString(R.string.sec_type))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Kind.entries.forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text("${k.icon} ${ctx.getString(k.label)}") })
                        }
                    }
                    run {
                        Section(ctx.getString(R.string.sec_notice))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = alarm, onClick = { alarm = true }, label = { Text(ctx.getString(R.string.alarm_and_notif)) })
                            FilterChip(selected = !alarm, onClick = { alarm = false }, label = { Text(ctx.getString(R.string.notif_only)) })
                        }
                        Hint(
                            if (alarm) ctx.getString(R.string.hint_alarm)
                            else ctx.getString(R.string.hint_notif_only)
                        )
                    }
                    if (kind == Kind.MEASUREMENT) {
                        Section(ctx.getString(R.string.sec_measures))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Measure.entries.forEach { me ->
                                FilterChip(
                                    selected = me in measures,
                                    onClick = { measures = if (me in measures) measures - me else measures + me },
                                    label = { Text(ctx.getString(me.label)) }
                                )
                            }
                        }
                        Hint(ctx.getString(R.string.hint_measure_form))
                        if (Measure.BP in measures) Text(
                            ctx.getString(R.string.hint_bp_units),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        label = { Text(ctx.getString(R.string.name)) }, singleLine = true,
                        placeholder = {
                            Text(
                                when (kind) {
                                    Kind.MEDICATION -> ctx.getString(R.string.ph_medication)
                                    Kind.SUPPLEMENT -> ctx.getString(R.string.ph_supplement)
                                    Kind.MEASUREMENT -> ctx.getString(R.string.ph_measurement)
                                    Kind.HABIT -> ctx.getString(R.string.ph_habit)
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Section(ctx.getString(R.string.sec_tag))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (waiting) ctx.getString(R.string.tag_waiting) else tag.ifBlank { ctx.getString(R.string.tag_none) },
                            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium
                        )
                        if (waiting) TextButton(onClick = { act.tagCapture = null }) { Text(ctx.getString(R.string.cancel)) }
                        else Button(onClick = { act.tagCapture = { tag = it } }) { Text(ctx.getString(R.string.scan)) }
                    }

                    Section(ctx.getString(R.string.sec_schedule))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MODE_LABELS.forEach { (m, label) ->
                            FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(ctx.getString(label)) })
                        }
                    }

                    when (mode) {
                        Mode.DAILY -> Hint(ctx.getString(R.string.hint_daily))
                        Mode.WEEKDAYS -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                weekdayLetters(ctx).forEachIndexed { i, l ->
                                    val on = weekdays and (1 shl i) != 0
                                    DayBubble(l, on, Modifier.weight(1f)) { weekdays = weekdays xor (1 shl i) }
                                }
                            }
                        }
                        Mode.INTERVAL -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(ctx.getString(R.string.every), Modifier.padding(end = 8.dp))
                                OutlinedButton(onClick = { if (interval > 2) interval-- }) { Text("−") }
                                Text("$interval", Modifier.width(40.dp), textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.titleLarge)
                                OutlinedButton(onClick = { if (interval < 60) interval++ }) { Text("+") }
                                Text(ctx.getString(if (interval == 2) R.string.days_alternate else R.string.days), Modifier.padding(start = 8.dp))
                            }
                            Hint(ctx.getString(R.string.hint_interval, fmtDay(ctx, anchor)))
                        }
                        Mode.DATES -> Hint(ctx.getString(R.string.hint_dates, dates.count { it >= today.toString() }))
                        Mode.ON_DEMAND -> Hint(ctx.getString(R.string.hint_on_demand))
                    }

                    if (mode != Mode.ON_DEMAND) {
                        MonthCalendar(
                            month = month,
                            onMonth = { month = it },
                            marked = { preview.isScheduledOn(it) && it >= today },
                            onDay = when (mode) {
                                Mode.DATES -> { d ->
                                    val k = d.toString()
                                    if (d >= today) dates = if (k in dates) dates - k else dates + k
                                }
                                Mode.INTERVAL -> { d -> anchor = d }
                                else -> null
                            }
                        )

                        Section(if (slots.size == 1) ctx.getString(R.string.sec_one_slot) else ctx.getString(R.string.sec_slots, slots.size))
                        slots.forEachIndexed { idx, sl ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (slots.size > 1) Text("${idx + 1}.", fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
                                OutlinedButton(onClick = {
                                    pickTime(ctx, sl.start) { picked ->
                                        val st = picked.coerceAtMost(LAST_START)
                                        val duration = (sl.end - sl.start).coerceAtLeast(60)
                                        var msg: String? = if (picked > LAST_START) ctx.getString(R.string.err_max_start, fmt(LAST_START)) else null
                                        var en = sl.end
                                        // Si el fin queda antes del inicio, se mueve para mantener la duración.
                                        if (en < st + MIN_RANGE) {
                                            en = (st + duration).coerceAtMost(LAST_MIN)
                                            msg = (msg?.plus(" ") ?: "") + ctx.getString(R.string.end_adjusted, fmt(en))
                                        }
                                        slots[idx] = Slot(st, en)
                                        timeMsg = msg?.let { idx to it }
                                    }
                                }, modifier = Modifier.weight(1f)) { Text(ctx.getString(R.string.from_time, fmt(sl.start))) }
                                OutlinedButton(onClick = {
                                    pickTime(ctx, sl.end) { picked ->
                                        if (picked < sl.start + MIN_RANGE) {
                                            timeMsg = idx to ctx.getString(R.string.err_end_before, fmt(sl.start), fmt(sl.start + MIN_RANGE))
                                        } else {
                                            slots[idx] = Slot(sl.start, picked)
                                            timeMsg = null
                                        }
                                    }
                                }, modifier = Modifier.weight(1f)) { Text(ctx.getString(R.string.to_time, fmt(sl.end))) }
                                if (slots.size > 1) TextButton(
                                    onClick = { slots.removeAt(idx); timeMsg = null },
                                    modifier = Modifier.width(44.dp)
                                ) { Text("✕", color = MaterialTheme.colorScheme.error) }
                            }
                            timeMsg?.takeIf { it.first == idx }?.let {
                                Text(it.second, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (slots.size < MAX_SLOTS) OutlinedButton(onClick = {
                            val last = slots.maxBy { it.end }
                            val st = (last.end + 60).coerceAtMost(LAST_START)
                            slots.add(Slot(st, (st + 60).coerceAtMost(LAST_MIN)))
                            timeMsg = null
                        }) { Text(ctx.getString(R.string.add_slot)) }
                        Hint(
                            if (!alarm) ctx.getString(R.string.hint_slot_notif_only)
                            else if (slots.size == 1) ctx.getString(R.string.hint_slot_one, fmt(slots[0].end))
                            else ctx.getString(R.string.hint_slots_many)
                        )
                    }

                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }

                    if (initial != null) {
                        TextButton(onClick = {
                            if (!confirmDelete) confirmDelete = true
                            else {
                                AlarmScheduler.cancel(ctx, initial.id)
                                for (k in 0 until MAX_SLOTS) AlarmService.stop(Occ.key(initial.id, k))
                                MedRepo.delete(ctx, initial.id)
                                MedRepo.logItem(ctx, "Eliminado", initial)
                                onDismiss()
                            }
                        }) {
                            Text(
                                ctx.getString(if (confirmDelete) R.string.delete_again else R.string.delete_item),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun Section(text: String) =
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall)

@Composable
private fun DayBubble(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier.aspectRatio(1f).clip(CircleShape)
            .background(if (on) c.primary else c.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (on) c.onPrimary else c.onSurfaceVariant, fontWeight = FontWeight.Bold)
    }
}

/** Calendario mensual (lunes primero). [marked] = días con toma; [onDay] null = solo lectura. */
@Composable
fun MonthCalendar(
    month: YearMonth,
    onMonth: (YearMonth) -> Unit,
    marked: (LocalDate) -> Boolean,
    onDay: ((LocalDate) -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val today = LocalDate.now()
    Column(
        Modifier.fillMaxWidth().border(BorderStroke(1.dp, c.outlineVariant), MaterialTheme.shapes.medium).padding(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onMonth(month.minusMonths(1)) }, enabled = month > YearMonth.now()) { Text("‹", style = MaterialTheme.typography.titleLarge) }
            Text(
                month.month.getDisplayName(TextStyle.FULL_STANDALONE, Lang.locale(ctx)).replaceFirstChar { it.uppercase() } + " ${month.year}",
                Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall
            )
            TextButton(onClick = { onMonth(month.plusMonths(1)) }) { Text("›", style = MaterialTheme.typography.titleLarge) }
        }
        Row {
            weekdayLetters(ctx).forEach {
                Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, color = c.outline)
            }
        }
        val offset = month.atDay(1).dayOfWeek.value - 1
        val days = month.lengthOfMonth()
        val rows = (offset + days + 6) / 7
        for (r in 0 until rows) {
            Row {
                for (col in 0 until 7) {
                    val dayNum = r * 7 + col - offset + 1
                    Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp), contentAlignment = Alignment.Center) {
                        if (dayNum in 1..days) {
                            val d = month.atDay(dayNum)
                            val on = marked(d)
                            val past = d < today
                            var m = Modifier.fillMaxSize().clip(CircleShape)
                            if (on) m = m.background(c.primary)
                            if (d == today) m = m.border(2.dp, c.tertiary, CircleShape)
                            if (onDay != null && !past) m = m.clickable { onDay(d) }
                            Box(m, contentAlignment = Alignment.Center) {
                                Text(
                                    "$dayNum",
                                    color = when {
                                        on -> c.onPrimary
                                        past -> c.outline.copy(alpha = 0.5f)
                                        else -> c.onSurface
                                    },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SoundDialog(act: MainActivity, onDismiss: () -> Unit) {
    val isDefault = AlarmSound.uri(act) == null
    var maxMin by remember { mutableStateOf(AlarmSettings.maxMinutes(act).toString()) }
    var every by remember { mutableStateOf(AlarmSettings.repeatEvery(act).toString()) }
    var times by remember { mutableStateOf(AlarmSettings.repeatTimes(act).toString()) }
    val dnd = act.dndAccess

    fun num(v: String) = v.filter(Char::isDigit).take(4)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(act.getString(R.string.alarm_settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Section(act.getString(R.string.sec_sound))
                Text(act.getString(R.string.current_sound, act.soundName), style = MaterialTheme.typography.bodySmall)
                SoundOption(act.getString(R.string.sound_default), isDefault) {
                    AlarmSound.set(act, null, null); act.refreshSound()
                }
                SoundOption(act.getString(R.string.sound_ringtone), false) { act.pickRingtone() }
                SoundOption(act.getString(R.string.sound_file), false) { act.pickAudioFile() }

                Spacer(Modifier.height(8.dp))
                Section(act.getString(R.string.sec_duration))
                NumberField(maxMin, { maxMin = num(it) }, act.getString(R.string.max_ringing), "min")
                Hint(act.getString(R.string.hint_max))
                if ((maxMin.toIntOrNull() ?: 0) > 0) {
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField(every, { every = num(it) }, act.getString(R.string.repeat_every), "min", Modifier.weight(1f))
                        NumberField(times, { times = num(it) }, act.getString(R.string.times), "", Modifier.weight(1f))
                    }
                    Hint(act.getString(R.string.hint_repeat))
                }

                Spacer(Modifier.height(8.dp))
                Section(act.getString(R.string.sec_test))
                Hint(act.getString(R.string.hint_test))
                OutlinedButton(onClick = {
                    AlarmSettings.set(act, maxMin.toIntOrNull() ?: 0, every.toIntOrNull() ?: 0, times.toIntOrNull() ?: 0)
                    onDismiss()
                    AlarmService.startTest(act)
                }) { Text(act.getString(R.string.test_alarm)) }

                Spacer(Modifier.height(8.dp))
                Section(act.getString(R.string.sec_dnd))
                if (dnd) Hint(act.getString(R.string.dnd_ok))
                else {
                    Hint(act.getString(R.string.dnd_hint))
                    TextButton(onClick = { act.requestDndAccess() }) { Text(act.getString(R.string.dnd_allow)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                AlarmSettings.set(act, maxMin.toIntOrNull() ?: 0, every.toIntOrNull() ?: 0, times.toIntOrNull() ?: 0)
                onDismiss()
            }) { Text(act.getString(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(act.getString(R.string.cancel)) } }
    )
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, suffix: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true,
        label = { Text(label) },
        suffix = { if (suffix.isNotEmpty()) Text(suffix) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
private fun SoundOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

/** Rango mínimo entre inicio y fin (min). */
private const val MIN_RANGE = 5
private const val LAST_MIN = 23 * 60 + 59
private const val LAST_START = LAST_MIN - MIN_RANGE

fun pickTime(ctx: Context, current: Int, onPicked: (Int) -> Unit) {
    TimePickerDialog(ctx, { _, h, m -> onPicked(h * 60 + m) }, current / 60, current % 60, true).show()
}

/**
 * Si otro elemento activo usa la misma pegatina y coincide con [med] el mismo día en franjas
 * que se solapan (en los próximos 60 días), devuelve un aviso; si no, null.
 */
fun sharedTagConflict(ctx: Context, med: Medication, all: List<Medication>): String? {
    if (med.mode == Mode.ON_DEMAND || med.isMeasurement) return null
    val others = all.filter {
        it.id != med.id && it.enabled && it.mode != Mode.ON_DEMAND && !it.isMeasurement &&
            it.tagId.equals(med.tagId, ignoreCase = true)
    }
    val today = LocalDate.now()
    for (o in others) {
        for (d in 0L until 60L) {
            val day = today.plusDays(d)
            if (!med.isScheduledOn(day) || !o.isScheduledOn(day)) continue
            for (a in med.slots) for (b in o.slots) {
                if (a.start < b.end && b.start < a.end) {
                    return ctx.getString(R.string.shared_tag_text, o.name, fmtDay(ctx, day), a.label, b.label)
                }
            }
        }
    }
    return null
}
