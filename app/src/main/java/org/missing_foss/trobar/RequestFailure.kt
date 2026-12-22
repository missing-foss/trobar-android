// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later

package org.missing_foss.trobar

import android.util.Log
import java.io.IOException
import org.json.JSONException

private const val TAG = "TrobarRequest"

/**
 * What a failed request to the server says on screen, never the exception's
 * own text: a failure with no answer names the host, its addresses and the
 * ports (OkHttp's *failed to connect to …*), in no one's language.
 *
 * - **An answer** keeps its message: the server's own `error` text, which the
 *   server writes in the request's language, or the app's translated
 *   *request failed (code)* when it gave none.
 * - **No answer at all** says the server couldn't be reached.
 * - **An answer that doesn't read** as JSON says so.
 *
 * [text] is a string resource's text (`Context::getString`); [unreachable]
 * is what no answer says, for a screen that has more to say about it.
 */
internal fun requestFailureText(
    e: Throwable,
    text: (Int) -> String,
    unreachable: Int = R.string.request_unreachable,
): String = when (e) {
    is ServerErrorException, is UnauthorizedException -> e.message?.takeIf { it.isNotBlank() } ?: text(unreachable)
    is JSONException -> text(R.string.home_load_unreadable)
    else -> text(unreachable)
}

/** [requestFailureText], with the exception itself in the log: [what] says
 * which request failed. */
internal fun requestFailure(
    what: String,
    e: Throwable,
    text: (Int) -> String,
    unreachable: Int = R.string.request_unreachable,
): String {
    Log.w(TAG, "$what failed", e)
    return requestFailureText(e, text, unreachable)
}

/** A request that got no answer at all: no connection, a timeout. An HTTP
 * error, a refusal included, is an answer; so is a body that does not read.
 * The app's own IOExceptions are never "no answer": they carry an answer
 * (an error code, a range refused, plays refused, the server's message) or
 * a failure on the phone (storage). */
internal fun gotNoAnswer(e: Throwable): Boolean =
    e is IOException && e !is ServerErrorException && e !is UnauthorizedException &&
        e !is RangeNotSatisfiableException && e !is PlaysRefusedException &&
        e !is SyncMessageException && e !is StorageException
