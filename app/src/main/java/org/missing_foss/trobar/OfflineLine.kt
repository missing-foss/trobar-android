// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Why what follows is dimmed: when it was last read from the server, and another try. */
@Composable
internal fun OfflineLine(readAt: Long, onRetry: () -> Unit, tag: String) {
    val context = LocalContext.current
    val locale = remember(context) { AppLanguage.locale(context) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.library_offline, relativeSyncTime(readAt, System.currentTimeMillis(), locale)),
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) { Text(stringResource(R.string.library_retry)) }
    }
}

/** How much a list read earlier is dimmed. */
internal const val OFFLINE_ALPHA = 0.6f
