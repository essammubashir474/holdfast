package com.essam.holdfast.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.essam.holdfast.AppState
import com.essam.holdfast.R
import com.essam.holdfast.guard.Grip

@Composable
fun AppPage(
    app: AppState, snapshot: Snapshot, catalog: Catalog, ready: Boolean,
    onGrip: (Grip) -> Unit, onOpen: () -> Unit, onDrop: () -> Unit, onBack: () -> Unit,
) {
    val res = LocalResources.current
    val events = snapshot.events.filter { it.app == app.key }
    val happenings = History.happenings(res, events)

    Page(rememberName(catalog, app.key), onBack) {
        LazyColumn(contentPadding = pagePadding()) {
            item("now") {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(rememberIcon(catalog, app.key), 52.dp, dimmed = ready && !app.alive)
                        Text(
                            // The numbers follow right below, so the count is left out here.
                            if (ready) Words.state(res, app, withCount = false) else stringResource(R.string.state_chosen),
                            style = Type.name, color = if (ready && Words.isTrouble(app)) tones.alarm else tones.ink,
                            modifier = Modifier.weight(1f).padding(start = 16.dp),
                        )
                    }
                    if (!ready) return@Card
                    Space(20.dp)
                    HoldLine(History.gaps(events, app), snapshot.takenAt, app.alive, thickness = 4.dp)
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                        Text(stringResource(R.string.axis_day_ago), style = Type.small, color = tones.soft, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.axis_now), style = Type.small, color = tones.soft)
                    }
                    Space(20.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Fact(Words.count(res, app.goneToday), stringResource(R.string.fact_closed), Modifier.weight(1f))
                        Fact(
                            History.typicalReturn(events, app.key)?.let { Words.duration(res, it) } ?: "–",
                            stringResource(R.string.fact_back), Modifier.weight(1f),
                        )
                        Fact(
                            when {
                                app.messagesToday == 0 -> "–"
                                app.lateToday == 0 -> stringResource(R.string.fact_none)
                                else -> stringResource(R.string.fact_of, app.lateToday, app.messagesToday)
                            },
                            stringResource(R.string.fact_late), Modifier.weight(1f),
                        )
                    }
                }
            }

            item("grip") {
                SectionTitle(stringResource(R.string.grip_title))
                Column(Modifier.selectableGroup().clip(CardShape).background(tones.card)) {
                    Choice(Grip.of(app.grip) == Grip.FIRM, R.string.grip_firm, R.string.grip_firm_text) { onGrip(Grip.FIRM) }
                    Box(Modifier.fillMaxWidth().padding(start = 56.dp).heightIn(min = 1.dp, max = 1.dp).background(tones.line))
                    Choice(Grip.of(app.grip) == Grip.LIGHT, R.string.grip_light, R.string.grip_light_text) { onGrip(Grip.LIGHT) }
                }
            }

            item("history") { SectionTitle(stringResource(R.string.history)) }
            if (happenings.isEmpty()) {
                item("empty") {
                    Text(stringResource(R.string.history_empty), style = Type.body, color = tones.soft, modifier = Modifier.padding(horizontal = 4.dp))
                }
            } else {
                items(happenings.take(60)) { HappeningRow(it) }
            }

            item("actions") {
                FlowRow(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    QuietButton(stringResource(R.string.open_app), onOpen)
                    QuietButton(stringResource(R.string.let_go), onDrop, ink = tones.alarm)
                }
            }
        }
    }
}

@Composable
private fun Choice(on: Boolean, title: Int, text: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = onClick)
            .padding(start = 16.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            on, null, Modifier.padding(top = 1.dp, end = 16.dp).size(24.dp),
            colors = RadioButtonDefaults.colors(selectedColor = tones.live, unselectedColor = tones.soft),
        )
        Column {
            Text(stringResource(title), style = Type.name, color = tones.ink)
            Text(stringResource(text), style = Type.small, color = tones.soft)
        }
    }
}

@Composable
private fun HappeningRow(h: Happening) {
    val context = LocalContext.current
    val time = DateUtils.getRelativeDateTimeString(
        context, h.at, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 9.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 7.dp, end = 14.dp).size(8.dp).clip(CircleShape)
                .background(if (h.isGood) tones.live else tones.alarm),
        )
        Column {
            Text(
                if (h.note == null) h.text else stringResource(R.string.event_joined, h.text, h.note),
                style = Type.body, color = tones.ink,
            )
            Text(time, style = Type.small, color = tones.soft)
        }
    }
}
