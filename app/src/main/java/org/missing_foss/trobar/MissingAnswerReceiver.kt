// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The notification's Download again and Remove from sync: a sync starts at
 * once and tells the server the answer first (SyncWorker.answerFromNotification). */
class MissingAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val answer = intent.action?.takeIf { it == SyncWorker.ANSWER_AGAIN || it == SyncWorker.ANSWER_REMOVE } ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                answerWith(context.applicationContext, answer)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** Starts the sync with the answer; tests record the answer instead. */
        internal var answerWith: suspend (Context, String) -> Unit = SyncWorker::answerFromNotification
    }
}
