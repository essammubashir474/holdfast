package com.essam.holdfast.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.essam.holdfast.R
import com.essam.holdfast.setup.LocalAdb
import com.essam.holdfast.setup.PairingService
import com.essam.holdfast.setup.SetupScript
import com.essam.holdfast.setup.Wireless

/**
 * @param waiting apps chosen since the last setup, which it has to be run for once more
 * @param refused the owner does not want notifications, but the code is typed into one
 * @param onStart tells whether the phone may still know us from the last time
 */
@Composable
fun SetupPage(
    rights: Rights, waiting: List<String>, catalog: Catalog, refused: Boolean,
    onStart: (known: Boolean) -> Unit, onBack: () -> Unit,
) {
    Page(stringResource(R.string.setup), onBack) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(pagePadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (rights.complete && waiting.isEmpty()) {
                Card(color = tones.deep, pad = 24.dp) {
                    Text(stringResource(R.string.setup_done_title), style = Type.title, color = tones.onDeep)
                    Space(6.dp)
                    Text(stringResource(R.string.setup_done_text), style = Type.body, color = tones.onDeepSoft)
                }
            } else {
                Text(
                    if (rights.complete) {
                        val names = waiting.map { rememberName(catalog, it) }.filter { it.isNotEmpty() }
                        stringResource(R.string.setup_waiting, names.joinToString(stringResource(R.string.comma)))
                    } else {
                        stringResource(R.string.setup_intro)
                    },
                    style = Type.body, color = tones.soft,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
                OnThisPhone(refused && !rights.canNotify, onStart)
                WithComputer()
            }

            SectionTitle(stringResource(R.string.rights_title))
            Card(pad = 8.dp) {
                Right(rights.look, R.string.right_look)
                Right(rights.watch, R.string.right_watch)
                Right(rights.pin, R.string.right_pin)
                Right(rights.battery, R.string.right_battery)
                Right(rights.listen, R.string.right_listen, R.string.right_listen_note)
            }

            // Also after a setup that worked only in part: it may have changed something already.
            if (rights.any) {
                SectionTitle(stringResource(R.string.undo_title))
                Card {
                    Text(stringResource(R.string.undo_text), style = Type.body, color = tones.soft)
                    Command(SetupScript.UNDO_COMMAND)
                }
            }
        }
    }
}

@Composable
private fun OnThisPhone(silent: Boolean, onStart: (known: Boolean) -> Unit) {
    val context = LocalContext.current
    val state by PairingService.state.collectAsStateWithLifecycle()
    // Once paired, the phone usually still knows us, and one tap does it all.
    var known by remember { mutableStateOf(LocalAdb(context).isPaired) }
    LaunchedEffect(state) {
        if (state == Wireless.State.Waiting || state == Wireless.State.CodeWanted) known = false
    }
    Card {
        Text(stringResource(R.string.setup_phone_title), style = Type.title, color = tones.ink)
        Space(4.dp)
        Text(
            stringResource(if (known) R.string.setup_known_text else R.string.setup_phone_text),
            style = Type.body, color = tones.soft,
        )
        Space(16.dp)
        val steps = listOf(R.string.setup_phone_1, R.string.setup_phone_2, R.string.setup_phone_3, R.string.setup_phone_4)
        if (!known) steps.forEachIndexed { i, text ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(tones.ground), contentAlignment = Alignment.Center) {
                    Text(Words.count(LocalResources.current, i + 1), style = Type.small, color = tones.ink)
                }
                Text(
                    stringResource(text), style = Type.body, color = tones.ink,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
            }
        }
        Space(12.dp)
        val message = when (val s = state) {
            Wireless.State.Off, Wireless.State.Done -> null
            Wireless.State.Waiting -> R.string.pairing_waiting_title
            Wireless.State.CodeWanted -> R.string.pairing_code_title
            Wireless.State.Working -> R.string.pairing_working_title
            is Wireless.State.Failed -> when (s.why) {
                Wireless.Why.WRONG_CODE -> R.string.pairing_wrong_code
                Wireless.Why.NO_CONNECTION -> R.string.pairing_no_connection
                Wireless.Why.REFUSED -> R.string.pairing_refused
            }
        }
        if (silent) {
            Text(stringResource(R.string.pairing_silent), style = Type.body, color = tones.alarm)
            Space(12.dp)
        } else if (message != null) {
            Text(
                stringResource(message), style = Type.body,
                color = if (state is Wireless.State.Failed) tones.alarm else tones.live,
            )
            Space(12.dp)
        }
        val button = if (silent) R.string.pairing_silent_button else if (known) R.string.attention_finish else R.string.setup_phone_button
        MainButton(stringResource(button), { if (silent) openNotificationSettings(context) else onStart(known) })
        if (!known) {
            Space(12.dp)
            Text(stringResource(R.string.setup_developer_hint), style = Type.small, color = tones.soft)
        }
    }
}

/** The page for all of Holdfast's notifications, or for one kind of them. */
fun openNotificationSettings(context: Context, channel: String? = null) {
    val exists = channel != null &&
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(channel) != null
    val page = Intent(if (exists) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channel)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(page) }
}

/**
 * Opens the page with the wireless debugging switch, scrolled to it where the phone supports that.
 * As long as the developer options are hidden, it opens the page with the build number instead:
 * tapping that seven times brings them out. Asking for them then only gets a message that is gone
 * in a moment.
 */
fun openDeveloperOptions(context: Context) {
    val hidden = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0
    if (hidden && runCatching { context.startActivity(aboutPhone()) }.isSuccess) {
        Toast.makeText(context, R.string.setup_hidden_hint, Toast.LENGTH_LONG).show()
        return
    }
    val highlight = Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") }
    val developer = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        .putExtra(":settings:show_fragment_args", highlight)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    runCatching { context.startActivity(developer) }.onFailure { runCatching { context.startActivity(aboutPhone()) } }
}

private fun aboutPhone() = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

@Composable
private fun WithComputer() {
    Card {
        Text(stringResource(R.string.setup_computer_title), style = Type.title, color = tones.ink)
        Space(4.dp)
        Text(stringResource(R.string.setup_computer_text), style = Type.body, color = tones.soft)
        Command(SetupScript.COMPUTER_COMMAND)
    }
}

@Composable
private fun Command(text: String) {
    val context = LocalContext.current
    val copied = stringResource(R.string.copied)
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(tones.ground)) {
        // A command reads left to right in every language.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            SelectionContainer {
                Text(text, style = Type.code, color = tones.ink, modifier = Modifier.fillMaxWidth().padding(14.dp))
            }
        }
        QuietButton(stringResource(R.string.copy), {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("adb", text))
            Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
        }, Modifier.align(Alignment.End))
    }
}

@Composable
private fun Right(given: Boolean, text: Int, note: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 1.dp).size(22.dp).clip(CircleShape).background(if (given) tones.live else tones.line),
            contentAlignment = Alignment.Center,
        ) {
            if (given) Icon(
                painterResource(R.drawable.ic_check), stringResource(R.string.right_given), Modifier.size(14.dp), tint = tones.card,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(stringResource(text), style = Type.body, color = tones.ink)
            if (note != null) Text(stringResource(note), style = Type.small, color = tones.soft)
        }
        if (!given) Text(stringResource(R.string.right_missing), style = Type.small, color = tones.alarm)
    }
}
