package com.essam.holdfast.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.essam.holdfast.R
import com.essam.holdfast.guard.Kind

/** Apps that are not kept: they may end, but messages are to reach them. */
@Composable
fun OthersPage(snapshot: Snapshot, catalog: Catalog, onSwitch: (Boolean) -> Unit, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val guard = snapshot.guard
    // Newest first, and each app once.
    val woken = snapshot.events.filter { it.kind == Kind.FREED.name }.groupBy { it.app }.values.toList()
    Page(stringResource(R.string.others_title), onBack) {
        LazyColumn(contentPadding = pagePadding()) {
            item("switch") {
                Card(pad = 0.dp) {
                    Text(
                        stringResource(R.string.others_text), style = Type.body, color = tones.soft,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
                    )
                    SwitchRow(stringResource(R.string.others_switch), null, guard.reach, onSwitch)
                }
            }
            if (guard.reach && guard.silenced.isNotEmpty()) {
                item("by hand") {
                    SectionTitle(stringResource(R.string.others_by_hand))
                    Text(
                        stringResource(R.string.others_by_hand_text), style = Type.small, color = tones.soft,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                    )
                }
                items(guard.silenced, key = { "silent $it" }) { app ->
                    OtherApp(app, catalog, null) { QuietButton(stringResource(R.string.open), { onOpen(app) }) }
                }
            }
            if (guard.reach) {
                item("lately") { SectionTitle(stringResource(R.string.others_lately)) }
                if (woken.isEmpty()) item("none") {
                    Text(
                        stringResource(R.string.others_none), style = Type.body, color = tones.soft,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                items(woken, key = { it.first().app }) { times ->
                    val last = times.first()
                    val time = DateUtils.formatDateTime(LocalContext.current, last.at, DateUtils.FORMAT_SHOW_TIME)
                    val cause = Words.cause(LocalResources.current, last.detail)
                    OtherApp(
                        last.app, catalog,
                        if (times.size == 1) stringResource(R.string.event_joined, time, cause)
                        else pluralStringResource(R.plurals.others_times, times.size, times.size, time, cause),
                    )
                }
            }
        }
    }
}

@Composable
private fun OtherApp(key: String, catalog: Catalog, note: String?, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(rememberIcon(catalog, key), 40.dp)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(rememberName(catalog, key), style = Type.name, color = tones.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, style = Type.small, color = tones.soft)
        }
        trailing()
    }
}
