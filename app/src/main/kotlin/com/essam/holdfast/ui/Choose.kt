package com.essam.holdfast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.essam.holdfast.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tap takes effect at once; there is nothing to save or to lose. */
@Composable
fun Choose(
    kept: Set<String>, catalog: Catalog, round: Int, onAsk: () -> Unit,
    onKeep: (String) -> Unit, onDrop: (String) -> Unit, onBack: () -> Unit,
) {
    // Loaded again after the owner has answered whether Holdfast may see the list.
    val loaded by produceState<List<Listed>?>(null, round) { value = withContext(Dispatchers.IO) { catalog.all() } }
    val all = loaded.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    // Shows a tap immediately, while the guard is still working on it.
    var tapped by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    fun isOn(key: String) = tapped[key] ?: (key in kept)

    Page(stringResource(R.string.choose_apps), onBack) {
        SearchField(query, { query = it }, Modifier.padding(horizontal = 16.dp))
        val shown = remember(all, query) {
            val q = query.trim()
            if (q.isEmpty()) all else all.filter { it.name.contains(q, ignoreCase = true) || it.key.pkg.contains(q, ignoreCase = true) }
        }
        val (messengers, others) = remember(shown) { shown.partition { it.isMessenger } }

        LazyColumn(Modifier.weight(1f), contentPadding = pagePadding()) {
            fun toggle(app: Listed, on: Boolean) {
                val key = app.key.toString()
                tapped = tapped + (key to on)
                if (on) onKeep(key) else onDrop(key)
            }
            section(R.string.section_messengers, messengers, catalog, ::isOn, ::toggle)
            section(R.string.section_other, others, catalog, ::isOn, ::toggle)
            if (loaded?.isEmpty() == true) item("hidden") {
                Card {
                    Text(stringResource(R.string.apps_hidden), style = Type.body, color = tones.ink)
                    Space(16.dp)
                    MainButton(stringResource(R.string.apps_hidden_button), onAsk)
                }
            }
            if (all.isNotEmpty() && shown.isEmpty()) item("none") {
                Text(stringResource(R.string.nothing_found), style = Type.body, color = tones.soft, modifier = Modifier.padding(vertical = 24.dp, horizontal = 4.dp))
            }
        }

        val count = (kept + tapped.filterValues { it }.keys - tapped.filterValues { !it }.keys).size
        Row(
            Modifier.fillMaxWidth().background(tones.card)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                pluralStringResource(R.plurals.chosen, count, count), style = Type.body, color = tones.ink,
                modifier = Modifier.weight(1f),
            )
            MainButton(stringResource(R.string.done), onBack)
        }
    }
}

private fun LazyListScope.section(
    title: Int, apps: List<Listed>, catalog: Catalog, isOn: (String) -> Boolean, toggle: (Listed, Boolean) -> Unit,
) {
    if (apps.isEmpty()) return
    item("title$title") { SectionTitle(stringResource(title)) }
    items(apps, key = { "$title/${it.key}" }) { app ->
        val key = app.key.toString()
        val on = isOn(key)
        Row(
            Modifier.fillMaxWidth().clip(CardShape)
                .toggleable(on, role = Role.Checkbox) { toggle(app, it) }
                .heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(rememberIcon(catalog, key))
            Text(
                app.name, style = Type.name, color = tones.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
            )
            Tick(on)
        }
    }
}

@Composable
private fun Tick(on: Boolean) {
    val shape = CircleShape
    Box(
        Modifier.size(28.dp).clip(shape)
            .background(if (on) tones.live else tones.ground)
            .border(2.dp, if (on) tones.live else tones.line, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = tones.ground)
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    BasicTextField(
        value, onChange, modifier.fillMaxWidth(), singleLine = true,
        textStyle = Type.body.copy(color = tones.ink), cursorBrush = SolidColor(tones.live),
    ) { field ->
        Row(
            Modifier.clip(CircleShape).background(tones.card).heightIn(min = 48.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp), tint = tones.soft)
            Box(Modifier.weight(1f).padding(start = 12.dp)) {
                if (value.isEmpty()) Text(stringResource(R.string.search), style = Type.body, color = tones.soft)
                field()
            }
        }
    }
}
