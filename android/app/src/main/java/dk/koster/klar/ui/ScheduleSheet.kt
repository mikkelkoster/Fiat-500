package dk.koster.klar.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.Weekdays
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import dk.koster.klar.model.ScheduleTiming
import dk.koster.klar.model.SyncNote
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale

/**
 * The schedules, one card each with its own on/off, and Add (ScheduleSheet.swift). Tapping one
 * opens the editor: the time to leave, the days, and whether to skip when the car isn't plugged
 * in. The car is warm at the time shown; the start goes 20 minutes before, which the owner never
 * has to think about.
 *
 * @param askNotifications asks for the notification permission (a schedule Klar couldn't start
 *   says so in a notification).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSheet(controller: CarController, state: CarState, onDismiss: () -> Unit, askNotifications: () -> Unit) {
    // With no schedules yet the sheet opens straight on a new one.
    val startsEmpty = remember { state.schedules.isEmpty() && state.otherCarTimers.isEmpty() }
    var editing by remember { mutableStateOf(if (startsEmpty) Editing(ScheduleTiming.newSchedule(emptyList()), isNew = true) else null) }
    LaunchedEffect(Unit) { controller.syncCarTimers() }

    fun close() {
        if (state.schedules.isEmpty()) onDismiss() else editing = null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        // One height for every step, so the sheet doesn't jump between them.
        AnimatedContent(
            editing,
            transitionSpec = {
                val forward = targetState != null
                (slideInHorizontally(tween(400)) { if (forward) it else -it } + fadeIn()) togetherWith
                    (slideOutHorizontally(tween(400)) { if (forward) -it else it } + fadeOut())
            },
            contentKey = { it != null },
            modifier = Modifier.fillMaxSize(),
            label = "schedule",
        ) { page ->
            if (page == null) {
                ScheduleList(
                    controller, state, onDismiss,
                    edit = { editing = Editing(it, isNew = false) },
                    add = { editing = Editing(ScheduleTiming.newSchedule(state.schedules), isNew = true) },
                )
            } else {
                ScheduleEditor(
                    page.schedule, page.isNew, carKeepsTimers = state.carKeepsTimers,
                    onSave = {
                        controller.saveSchedule(it)
                        if (!state.isDemo) askNotifications()
                        editing = null
                    },
                    onDelete = {
                        controller.deleteSchedule(it.id)
                        if (state.schedules.size <= 1) onDismiss() else editing = null
                    },
                    onClose = ::close,
                )
            }
        }
    }
}

private data class Editing(val schedule: PreheatSchedule, val isNew: Boolean)

@Composable
private fun ScheduleList(controller: CarController, state: CarState, onDismiss: () -> Unit, edit: (PreheatSchedule) -> Unit, add: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        VSheetHeader(stringResource(R.string.schedule), stringResource(R.string.ready_when_you_leave), onDismiss)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal = V.gutter).padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (schedule in state.schedules) {
                    ScheduleRow(schedule, onToggle = { controller.saveSchedule(schedule.copy(isEnabled = it)) }, onEdit = { edit(schedule) })
                }
            }

            val note = state.syncNote
            if (state.schedules.isNotEmpty() && note != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = V.gutter + 4.dp).padding(top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val text = when (note) {
                        SyncNote.Saving -> context.getString(R.string.saving_to_car)
                        is SyncNote.Failed -> context.getString(R.string.sync_failed, note.reason)
                        SyncNote.Unsupported -> context.getString(R.string.sync_unsupported)
                        SyncNote.AllInCar -> context.getString(R.string.saved_in_car)
                        is SyncNote.SomeInCar -> context.getString(R.string.sync_some, note.count)
                        SyncNote.Reminders -> context.getString(R.string.sync_reminders)
                    }
                    Text(text, style = V.label, color = V.textMuted, modifier = Modifier.weight(1f, fill = false))
                    if (note is SyncNote.Failed) {
                        Text(
                            stringResource(R.string.try_again), style = V.label, color = V.text,
                            modifier = Modifier.pressable { scope.launch { controller.syncCarTimers() } }.padding(vertical = 8.dp),
                        )
                    }
                }
            }

            if (state.otherCarTimers.isNotEmpty()) {
                // Timers switched on in the car that aren't in the list above. The Fiat app doesn't
                // show them, so this is the one place the owner can see and stop them.
                Column(Modifier.padding(horizontal = V.gutter).padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.also_on_in_car), style = V.label, color = V.textMuted, modifier = Modifier.padding(horizontal = 4.dp))
                    for (timer in state.otherCarTimers) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(V.text.copy(alpha = 0.05f)).padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(timer.title, style = V.body, color = V.text)
                                Text(timer.days, style = V.label, color = V.textMuted)
                            }
                            Text(
                                stringResource(R.string.turn_off), style = V.label, color = V.text,
                                modifier = Modifier.pressable { controller.turnOffCarTimer(timer.slot) }.padding(vertical = 12.dp, horizontal = 16.dp),
                            )
                        }
                    }
                }
            }
        }
        VButton(
            stringResource(R.string.add_schedule), icon = R.drawable.ph_plus, prominent = false,
            modifier = Modifier.padding(horizontal = V.gutter).padding(top = 20.dp, bottom = 24.dp),
            onClick = add,
        )
    }
}

/** One schedule in the list: the time large, the days under it, its own switch. */
@Composable
private fun ScheduleRow(schedule: PreheatSchedule, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(88.dp)
            .clip(RoundedCornerShape(V.radiusCard))
            .background(V.raised)
            .pressable(onClick = onEdit)
            .semantics { contentDescription = context.getString(R.string.edit) + ", " + schedule.readyTimeText }
            .padding(start = 20.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                schedule.readyTimeText, style = V.sora(34.sp, FontWeight.Light, (-1).sp),
                color = if (schedule.isEnabled) V.text else V.textFaint,
            )
            Text(schedule.daysText(), style = V.label, color = V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        VSwitch(schedule.isEnabled, onToggle, label = schedule.readyTimeText)
        PhIcon(R.drawable.ph_caret_right, 14.dp, V.textFaint)
    }
}

/** Editing one schedule. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditor(
    initial: PreheatSchedule,
    isNew: Boolean,
    carKeepsTimers: Boolean,
    onSave: (PreheatSchedule) -> Unit,
    onDelete: (PreheatSchedule) -> Unit,
    onClose: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var draft by remember { mutableStateOf(initial) }
    var pickingDay by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val canSave = if (draft.isOnce) !draft.hasPassed() else draft.weekdays.isNotEmpty()

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        VSheetHeader(stringResource(R.string.schedule), stringResource(if (isNew) R.string.new_schedule else R.string.edit_schedule), onClose)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = V.gutter).padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(V.raised).padding(bottom = 8.dp)) {
                Text(stringResource(R.string.leave_at), style = V.label, color = V.textMuted, modifier = Modifier.padding(start = 22.dp, top = 18.dp))
                TimeWheel(draft.readyHour, draft.readyMinute) { h, m ->
                    if (h != draft.readyHour || m != draft.readyMinute) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    draft = draft.copy(readyHour = h, readyMinute = m)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeButton(stringResource(R.string.repeat), selected = !draft.isOnce, Modifier.weight(1f)) {
                    draft = draft.copy(onceOn = null, weekdays = draft.weekdays.ifEmpty { setOf(2, 3, 4, 5, 6) })
                }
                ModeButton(stringResource(R.string.once), selected = draft.isOnce, Modifier.weight(1f)) {
                    // Today if the time is still ahead, otherwise tomorrow.
                    val today = LocalDate.now(zone)
                    val onToday = draft.copy(onceOn = today.atStartOfDay(zone).toInstant())
                    draft = if (onToday.hasPassed()) draft.copy(onceOn = today.plusDays(1).atStartOfDay(zone).toInstant()) else onToday
                }
            }

            if (draft.isOnce) {
                Row(
                    Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(V.radiusCard)).background(V.raised)
                        .pressable { pickingDay = true }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.day), style = V.body, color = V.text, modifier = Modifier.weight(1f))
                    Text(
                        draft.daysText(), style = V.body, color = V.text,
                        modifier = Modifier.clip(CircleShape).background(V.outline).padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
                if (draft.hasPassed()) {
                    Text(stringResource(R.string.time_passed), style = V.label, color = V.textMuted)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (day in PreheatSchedule.weekOrder) {
                        val on = day in draft.weekdays
                        val dow = Weekdays.dayOfWeek(day)
                        Box(
                            Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(if (on) V.text else V.raised)
                                .pressable {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    draft = draft.copy(weekdays = if (on) draft.weekdays - day else draft.weekdays + day)
                                }
                                .semantics {
                                    contentDescription = dow.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())
                                    selected = on
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                dow.getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault()),
                                style = V.sora(14.sp, if (on) FontWeight.SemiBold else FontWeight.Normal),
                                color = if (on) V.ground else V.textMuted,
                            )
                        }
                    }
                }
            }

            // The car's own timers decide that themselves; this is for the starts Klar sends.
            if (!carKeepsTimers) {
                VSwitchRow(stringResource(R.string.only_when_plugged_in), draft.onlyWhenPluggedIn, { draft = draft.copy(onlyWhenPluggedIn = it) })
            }
        }

        Column(Modifier.padding(horizontal = V.gutter).padding(top = 24.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            VButton(stringResource(R.string.save_schedule), enabled = canSave) { onSave(draft) }
            if (!isNew) {
                Text(
                    stringResource(R.string.delete_schedule), style = V.label, color = V.danger,
                    modifier = Modifier.padding(top = 8.dp).height(44.dp).pressable { onDelete(draft) }.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }

    if (pickingDay) {
        val today = LocalDate.now(zone)
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = (draft.onceOn?.atZone(zone)?.toLocalDate() ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(today)
                override fun isSelectableYear(year: Int) = year >= today.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickingDay = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { millis ->
                        val day = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        draft = draft.copy(onceOn = day.atStartOfDay(zone).toInstant())
                    }
                    pickingDay = false
                }) { Text(stringResource(R.string.done), style = V.body, color = V.text) }
            },
            dismissButton = { TextButton(onClick = { pickingDay = false }) { Text(stringResource(R.string.cancel), style = V.body, color = V.textMuted) } },
            colors = DatePickerDefaults.colors(containerColor = V.surface),
        ) {
            DatePicker(picker, colors = DatePickerDefaults.colors(containerColor = V.surface, selectedDayContainerColor = V.text, selectedDayContentColor = V.ground, todayDateBorderColor = V.textMuted))
        }
    }
}

@Composable
private fun ModeButton(title: String, selected: Boolean, modifier: Modifier, action: () -> Unit) {
    Box(
        modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(if (selected) V.text else V.raised)
            .pressable(enabled = !selected, onClick = action)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(title, style = V.sora(14.sp, if (selected) FontWeight.SemiBold else FontWeight.Normal), color = if (selected) V.ground else V.textMuted)
    }
}

private val ROW = 36.dp
private const val VISIBLE = 5

/** Hours and minutes on two wheels, like iOS's time picker: the middle row is the time. */
@Composable
private fun TimeWheel(hour: Int, minute: Int, onChange: (Int, Int) -> Unit) {
    Box(Modifier.fillMaxWidth().height(ROW * VISIBLE), contentAlignment = Alignment.Center) {
        // The band behind the chosen time.
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(ROW).clip(RoundedCornerShape(10.dp)).background(V.outline.copy(alpha = 0.5f)))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Wheel(24, hour) { onChange(it, minute) }
            Text(":", style = V.sora(22.sp), color = V.text, modifier = Modifier.padding(horizontal = 6.dp))
            Wheel(60, minute) { onChange(hour, it) }
        }
    }
}

@Composable
private fun Wheel(count: Int, value: Int, onChange: (Int) -> Unit) {
    val loops = 400
    val latest by rememberUpdatedState(onChange)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = count * (loops / 2) + value - VISIBLE / 2)
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    val center by remember {
        derivedStateOf { state.firstVisibleItemIndex + VISIBLE / 2 + if (state.firstVisibleItemScrollOffset > rowPx / 2) 1 else 0 }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.filter { !it }.collect { latest(center % count) }
    }
    LaunchedEffect(center) { if (state.isScrollInProgress) latest(center % count) }
    LazyColumn(
        state = state,
        flingBehavior = rememberSnapFlingBehavior(state),
        modifier = Modifier.width(72.dp).height(ROW * VISIBLE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(count * loops) { index ->
            Box(Modifier.height(ROW).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    "%02d".format(Locale.ROOT, index % count),
                    style = V.sora(22.sp, if (index == center) FontWeight.Medium else FontWeight.Light),
                    color = if (index == center) V.text else V.textMuted.copy(alpha = if (Math.abs(index - center) >= 2) 0.45f else 0.8f),
                )
            }
        }
    }
}
