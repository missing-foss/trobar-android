// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import java.io.IOException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/** How each request the app makes ends, as it ends: with an answer (any
 * status, a refusal included) or with none. The shell's server probe
 * listens, so the line that says the server can't be reached goes as soon as
 * any screen's request is answered, and comes as soon as one goes
 * unanswered, rather than waiting for the next probe. */
object ServerAnswers {
    private val events = MutableSharedFlow<Pair<HttpUrl, Boolean>>(
        extraBufferCapacity = BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** [answered] false: no answer at all (no connection, a timeout). */
    fun record(url: HttpUrl, answered: Boolean) {
        events.tryEmit(url to answered)
    }

    /** True for each answer from [server], false for each request to it
     * that got none. Requests to anywhere else (a cover elsewhere) are left
     * out: they say nothing about the server. */
    fun from(server: HttpUrl): Flow<Boolean> = events
        .filter { (url, _) -> url.scheme == server.scheme && url.host == server.host && url.port == server.port }
        .map { (_, answered) -> answered }

    private const val BUFFER = 16
}

/** Records each request's ending in [ServerAnswers]. A call cancelled by
 * the app (an image scrolled away) is no answer from anyone, so it is left
 * out. */
class ServerAnswersInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        val response = try {
            chain.proceed(chain.request())
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) ServerAnswers.record(url, answered = false)
            throw e
        }
        ServerAnswers.record(url, answered = true)
        return response
    }
}
