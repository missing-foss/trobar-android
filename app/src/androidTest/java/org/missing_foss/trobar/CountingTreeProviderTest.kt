// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
// The test tree provider refuses every path that would leave its tree: a
// document id, a test:add path and a new display name. Each refusal is
// paired with an in-tree control, so a refusal for any other reason (a
// missing directory, a typo in the id) cannot pass for the check.

package org.missing_foss.trobar

import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CountingTreeProviderTest {
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val tree = CountingTreeProvider.treeUri()

    @Before
    fun setUp() {
        call(CountingTreeProvider.TEST_RESET)
        // The directory the escapes climb out of exists, so "a/../../x"
        // can't fail just because "a" is missing.
        add("a/inside.bin")
    }

    @After
    fun tearDown() {
        call(CountingTreeProvider.TEST_RESET)
    }

    private fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        resolver.call(tree, method, arg, extras)

    private fun add(path: String) = call(CountingTreeProvider.TEST_ADD, path, Bundle().apply { putInt("size", 3) })

    private fun doc(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun size(id: String): Long? =
        resolver.query(doc(id), arrayOf(Document.COLUMN_SIZE), null, null, null)!!.use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }

    private fun assertRefused(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what was not refused")
        } catch (e: SecurityException) {
            assertTrue("$what: ${e.message}", e.message.orEmpty().isNotEmpty())
        }
    }

    @Test
    fun aDocumentIdOutsideTheTreeIsRefused() {
        assertEquals("control: an id inside the tree is read", 3L, size("root/a/inside.bin"))
        assertEquals("control: '..' that stays inside is read", 3L, size("root/a/../a/inside.bin"))
        assertRefused("root/a/../../x") { size("root/a/../../x") }
        assertRefused("root/..") { size("root/..") }
        assertRefused("an id not under root") { size("elsewhere/x") }
    }

    @Test
    fun aTestAddPathOutsideTheTreeIsRefused() {
        add("a/b/new.bin")
        assertEquals("control: an in-tree add is there", 3L, size("root/a/b/new.bin"))
        assertRefused("a/../../escaped.bin") { add("a/../../escaped.bin") }
        assertRefused("../escaped.bin") { add("../escaped.bin") }
    }

    @Test
    fun aNewNameThatClimbsOutOfTheTreeIsRefused() {
        val made = DocumentsContract.createDocument(resolver, doc("root/a"), "application/octet-stream", "made.bin")
        assertNotNull("control: a plain name is created", made)
        assertRefused("create ../../made.bin") {
            DocumentsContract.createDocument(resolver, doc("root/a"), "application/octet-stream", "../../made.bin")
        }
        assertRefused("rename to ../../moved.bin") {
            DocumentsContract.renameDocument(resolver, doc("root/a/inside.bin"), "../../moved.bin")
        }
        assertEquals("the refused rename left the file where it was", 3L, size("root/a/inside.bin"))
    }
}
