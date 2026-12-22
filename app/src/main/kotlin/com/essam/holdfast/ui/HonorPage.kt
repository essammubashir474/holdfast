package com.essam.holdfast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.R

/** The two switches on Honor phones that only their owner can set. */
@Composable
fun HonorPage(kept: List<String>, catalog: Catalog, maker: Maker, onDone: () -> Unit, onBack: () -> Unit) {
    val settled = maker.settled()
    // Holdfast first: if it is swept away, nobody is left to look after the others.
    val open = (listOf(BuildConfig.APPLICATION_ID) + kept).filter { it !in settled }
    Page(stringResource(R.string.honor_title), onBack) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(pagePadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.honor_intro), style = Type.body, color = tones.soft,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Card {
                Text(stringResource(R.string.honor_launch_title), style = Type.title, color = tones.ink)
                Space(4.dp)
                Text(stringResource(R.string.honor_launch_text), style = Type.body, color = tones.soft)
                Space(12.dp)
                // Once everything is settled the page is still worth a look: show all of them again.
                for (key in open.ifEmpty { listOf(BuildConfig.APPLICATION_ID) + kept }) {
                    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(rememberIcon(catalog, key), 32.dp)
                        Text(
                            rememberName(catalog, key), style = Type.name, color = tones.ink,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
                Space(16.dp)
                MainButton(stringResource(R.string.honor_launch_button), { maker.openAppLaunch() })
            }
            Card {
                Text(stringResource(R.string.honor_sleep_title), style = Type.title, color = tones.ink)
                Space(4.dp)
                Text(stringResource(R.string.honor_sleep_text), style = Type.body, color = tones.soft)
                Space(16.dp)
                MainButton(stringResource(R.string.honor_sleep_button), { maker.openBattery() })
            }
            QuietButton(
                stringResource(R.string.honor_done),
                {
                    maker.settle(open)
                    onDone()
                },
                Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}
