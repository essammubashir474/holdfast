package com.essam.holdfast.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.essam.holdfast.AppState
import com.essam.holdfast.GuardState
import com.essam.holdfast.R
import com.essam.holdfast.guard.Kind

@Composable
fun Home(
    snapshot: Snapshot?, rights: Rights, catalog: Catalog, maker: Maker, list: LazyListState,
    onListener: () -> Unit, go: (Place) -> Unit,
) {
    Page(
        title = stringResource(R.string.app_name), onBack = null,
        actions = { IconAction(R.drawable.ic_settings, R.string.settings) { go(Place.Settings) } },
    ) {
        val apps = snapshot?.guard?.apps.orEmpty()
        LazyColumn(state = list, contentPadding = pagePadding()) {
            item("hero") { Hero(snapshot, rights, go) }
            if (snapshot != null && apps.isNotEmpty() && rights.canWork) attention(snapshot, rights, maker, onListener, go)
            if (apps.isNotEmpty() && rights.canWork && snapshot!!.guard.line == LINE_DOWN) item("line down") {
                Card(Modifier.padding(top = 12.dp), color = tones.alarmWash) {
                    Text(stringResource(R.string.line_down_title), style = Type.name, color = tones.ink)
                    Space(4.dp)
                    Text(stringResource(R.string.line_down_text), style = Type.body, color = tones.soft)
                }
            }
            if (apps.isNotEmpty()) {
                item("title") {
                    SectionTitle(stringResource(R.string.your_apps)) {
                        QuietButton(stringResource(R.string.add_apps), { go(Place.Choose) })
                    }
                }
                items(apps, key = { it.key }) { app ->
                    AppRow(app, snapshot!!, catalog, rights.canWork) { go(Place.App(app.key)) }
                }
                if (rights.canWork) {
                    item("others") { Others(snapshot!!) { go(Place.Others) } }
                    if (snapshot!!.guard.line == LINE_UP) item("line") { LineNote(snapshot.guard) }
                }
            }
        }
    }
}

// GuardState.line
private const val LINE_DOWN = 1
private const val LINE_UP = 2

/** What happens to the apps that are not in the list. */
@Composable
private fun Others(snapshot: Snapshot, onClick: () -> Unit) {
    val woken = snapshot.events.filter { it.kind == Kind.FREED.name }.distinctBy { it.app }.size
    val by = snapshot.guard.silenced.size
    Column {
        Space(16.dp)
        Row(
            Modifier.fillMaxWidth().clip(CardShape).background(tones.card).clickable(onClick = onClick)
                .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(stringResource(R.string.others_title), style = Type.name, color = tones.ink)
                Text(
                    when {
                        !snapshot.guard.reach -> stringResource(R.string.others_off)
                        by > 0 -> pluralStringResource(R.plurals.others_silent, by, by)
                        woken == 0 -> stringResource(R.string.others_fine)
                        else -> pluralStringResource(R.plurals.others_woken, woken, woken)
                    },
                    style = Type.small, color = if (snapshot.guard.reach && by > 0) tones.alarm else tones.soft,
                )
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = tones.soft)
        }
    }
}

/** Push messages arrive over one connection for all apps. Worth a line, not a card, while it works. */
@Composable
private fun LineNote(guard: GuardState) {
    val up = if (guard.lineUpForMs < 0) stringResource(R.string.line_up_only)
    else stringResource(R.string.line_up, Words.duration(LocalResources.current, guard.lineUpForMs))
    val record = when {
        guard.lineDrops < 0 -> ""
        guard.lineDrops == 0 && guard.lineDelayed == 0 -> stringResource(R.string.line_record_clean)
        else -> stringResource(R.string.line_record, guard.lineDrops, guard.lineDelayed)
    }
    Text(
        "$up $record".trim(), style = Type.small, color = tones.soft,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 20.dp),
    )
}

@Composable
private fun Hero(snapshot: Snapshot?, rights: Rights, go: (Place) -> Unit) {
    val t = tones
    Card(Modifier.animateContentSize(), color = t.deep, pad = 24.dp) {
        val apps = snapshot?.guard?.apps.orEmpty()
        when {
            snapshot == null -> Text(stringResource(R.string.hero_looking), style = Type.title, color = t.onDeep)

            // First the apps, then the setup: it takes them along, and has to be done only once.
            apps.isEmpty() -> Invitation(
                stringResource(R.string.hero_empty_title), stringResource(R.string.hero_empty_text),
                stringResource(R.string.choose_apps),
            ) { go(Place.Choose) }

            !rights.canWork -> Invitation(
                stringResource(R.string.hero_setup_title), stringResource(R.string.hero_setup_text),
                stringResource(R.string.hero_setup_button),
            ) { go(Place.Setup) }

            else -> {
                val up = apps.count { it.alive }
                Text(
                    if (up == apps.size) pluralStringResource(R.plurals.hero_all_running, up, up)
                    else stringResource(R.string.hero_some_running, up, apps.size),
                    style = Type.hero, color = t.onDeep,
                )
                Space(20.dp)
                // An app that was let go of takes its history along.
                val keys = apps.mapTo(HashSet()) { it.key }
                val events = snapshot.events.filter { it.app in keys }
                val gaps = apps.flatMap { History.gaps(events, it) }.sortedBy { it.from }
                HoldLine(
                    gaps, snapshot.takenAt, isUp = up == apps.size,
                    live = t.liveOnDeep, mark = t.alarmOnDeep, ground = t.deep, thickness = 4.dp,
                )
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Text(stringResource(R.string.axis_day_ago), style = Type.small, color = t.onDeepSoft, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.axis_now), style = Type.small, color = t.onDeepSoft)
                }
                Space(16.dp)
                val closed = events.count { it.kind == Kind.GONE.name }
                val typical = History.typicalReturn(events)
                Text(
                    when {
                        closed == 0 -> stringResource(R.string.hero_quiet)
                        typical == null -> pluralStringResource(R.plurals.hero_closed_only, closed, closed)
                        else -> pluralStringResource(
                            R.plurals.hero_closed, closed, closed, Words.duration(LocalResources.current, typical),
                        )
                    },
                    style = Type.body, color = t.onDeepSoft,
                )
            }
        }
    }
}

@Composable
private fun Invitation(title: String, text: String, button: String, onClick: () -> Unit) {
    val t = tones
    Text(title, style = Type.hero, color = t.onDeep)
    Space(10.dp)
    Text(text, style = Type.body, color = t.onDeepSoft)
    Space(20.dp)
    MainButton(button, onClick, fill = t.liveOnDeep, ink = t.deep)
}

/** The one thing that is most worth doing now, if there is any. Never a list of complaints. */
private fun LazyListScope.attention(
    snapshot: Snapshot, rights: Rights, maker: Maker, onListener: () -> Unit, go: (Place) -> Unit,
) {
    val guard = snapshot.guard
    val apps = guard.apps
    val waiting = apps.count { it.installed && !it.exempt }
    when {
        !guard.canLook && snapshot.takenAt - guard.runningSince > PATIENCE_MS -> item("attention") {
            Attention(stringResource(R.string.attention_blind_title), R.string.attention_blind_text) { go(Place.Setup) }
        }
        !rights.pin -> item("attention") {
            Attention(stringResource(R.string.attention_partial_title), R.string.attention_partial_text) { go(Place.Setup) }
        }
        !rights.listen -> item("attention") {
            Attention(stringResource(R.string.attention_listener_title), R.string.attention_listener_text, onClick = onListener)
        }
        !rights.complete -> item("attention") {
            Attention(stringResource(R.string.attention_slow_title), R.string.attention_partial_text) { go(Place.Setup) }
        }
        // Also for apps that are said to be settled, if the phone refuses to start them.
        maker.isStrict && apps.any { it.key !in maker.settled() || it.stuck } -> item("attention") {
            Attention(
                stringResource(R.string.attention_honor_title), R.string.attention_honor_text, R.string.attention_show,
            ) { go(Place.Honor) }
        }
        waiting > 0 -> item("attention") {
            Attention(
                pluralStringResource(R.plurals.attention_new_title, waiting, waiting), R.string.attention_new_text,
                R.string.attention_finish,
            ) { go(Place.Setup) }
        }
        // Nothing can be done about it, so it comes last, and without a button.
        guard.trouble.isNotEmpty() -> item("attention") {
            Attention(stringResource(R.string.attention_retired_title), R.string.attention_retired_text)
        }
    }
}

/** The guard has just started: its first look may take a moment. */
private const val PATIENCE_MS = 30_000L

@Composable
private fun Attention(title: String, text: Int, button: Int = R.string.attention_fix, onClick: (() -> Unit)? = null) {
    Card(Modifier.padding(top = 12.dp), color = tones.alarmWash) {
        Text(title, style = Type.name, color = tones.ink)
        Space(4.dp)
        Text(stringResource(text), style = Type.body, color = tones.soft)
        if (onClick != null) QuietButton(stringResource(button), onClick, Modifier.align(Alignment.End), ink = tones.alarm)
    }
}

@Composable
private fun AppRow(app: AppState, snapshot: Snapshot, catalog: Catalog, ready: Boolean, onClick: () -> Unit) {
    // Before the setup nobody knows how the app is doing.
    val trouble = ready && Words.isTrouble(app)
    Column(
        Modifier.fillMaxWidth().clip(CardShape).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(rememberIcon(catalog, app.key), dimmed = ready && !app.alive)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    rememberName(catalog, app.key), style = Type.name, color = tones.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (ready) Words.state(LocalResources.current, app) else stringResource(R.string.state_chosen),
                    style = Type.small, color = if (trouble) tones.alarm else tones.soft,
                )
                if (ready) HoldLine(
                    History.gaps(snapshot.events, app), snapshot.takenAt, app.alive,
                    Modifier.padding(top = 6.dp), ground = tones.ground,
                )
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = tones.soft)
        }
    }
}
