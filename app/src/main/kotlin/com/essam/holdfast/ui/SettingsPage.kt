package com.essam.holdfast.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.GuardState
import com.essam.holdfast.R
import com.essam.holdfast.guard.GuardService
import java.io.File

private const val SOURCE = "https://github.com/essammubashir474/holdfast"
private const val KOFI = "https://ko-fi.com/essam474"
private const val LIBERAPAY = "https://liberapay.com/essam474"

@Composable
fun SettingsPage(rights: Rights, guard: GuardState?, link: GuardLink, maker: Maker, go: (Place) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var writing by remember { mutableStateOf(false) }
    fun open(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
    Page(stringResource(R.string.settings), onBack) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(pagePadding())) {
            Card(pad = 0.dp) {
                Line(
                    stringResource(R.string.setup),
                    stringResource(if (rights.complete) R.string.setup_done_title else R.string.right_missing),
                    trouble = !rights.complete,
                ) { go(Place.Setup) }
                if (maker.isStrict) {
                    Divider()
                    Line(stringResource(R.string.honor_title), stringResource(R.string.honor_note)) { go(Place.Honor) }
                }
                if (rights.canWriteSettings) {
                    Divider()
                    val possible = guard?.canNoDoze != false
                    SwitchRow(
                        stringResource(R.string.doze_title),
                        stringResource(if (possible) R.string.doze_text else R.string.doze_impossible),
                        guard?.noDoze == true, link::setNoDoze, enabled = possible,
                    )
                    Divider()
                    SwitchRow(
                        stringResource(R.string.anchor_title), stringResource(R.string.anchor_text),
                        guard?.anchor == true, link::setAnchor,
                    )
                }
                Divider()
                Line(stringResource(R.string.icon_title), stringResource(R.string.icon_text)) {
                    openNotificationSettings(context, GuardService.CHANNEL)
                }
            }
            SectionTitle(stringResource(R.string.support_title))
            Card(pad = 0.dp) {
                Text(
                    stringResource(R.string.support_text), style = Type.body, color = tones.soft,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
                )
                Line("Ko-fi") { open(KOFI) }
                Divider()
                Line("Liberapay") { open(LIBERAPAY) }
            }
            Space(24.dp)
            Card(pad = 0.dp) {
                Line(
                    stringResource(R.string.report_title),
                    stringResource(if (writing) R.string.report_writing else R.string.report_text),
                ) {
                    if (!writing) {
                        writing = true
                        link.report { path ->
                            writing = false
                            if (path.isNotEmpty()) share(context, File(path))
                        }
                    }
                }
                Divider()
                Line(stringResource(R.string.source_title), "GitHub") { open(SOURCE) }
            }
            Text(
                stringResource(R.string.version, BuildConfig.VERSION_NAME), style = Type.small, color = tones.soft,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 16.dp),
            )
        }
    }
}

/** The owner chooses where it goes. */
private fun share(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    runCatching { context.startActivity(Intent.createChooser(send, null)) }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().padding(start = 20.dp).heightIn(1.dp, 1.dp).background(tones.line))

@Composable
private fun Line(title: String, note: String? = null, trouble: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.name, color = tones.ink)
            if (note != null) Text(note, style = Type.small, color = if (trouble) tones.alarm else tones.soft)
        }
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = tones.soft)
    }
}
