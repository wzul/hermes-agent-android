package com.wanzul.hermesagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures are real `hermes sessions list` output: the default profile prints a
 * Workspace column, a named profile prints Preview. The parser must survive both,
 * otherwise opening a bot shows a garbled or empty session list.
 */
class SessionTableTest {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    @Test
    fun defaultProfileTableUsesWorkspaceColumn() {
        val rows = SessionTable.parse(fixture("sessions-default.txt"), "sessions")
        assertTrue("expected rows, got ${rows.size}", rows.isNotEmpty())

        val first = rows.first()
        assertTrue("title was '${first.title}'", first.title.startsWith("Compile Hermes"))
        assertTrue("id was '${first.id}'", first.id.startsWith("local-"))
        assertEquals("", first.preview)
        assertEquals("sessions", first.group)
        assertTrue("time was '${first.subtitle}'", first.subtitle.contains("ago") || first.subtitle.contains("now"))
    }

    @Test
    fun profileTableUsesPreviewColumn() {
        val rows = SessionTable.parse(fixture("sessions-profile.txt"), "chip")
        assertTrue("expected rows, got ${rows.size}", rows.isNotEmpty())

        val first = rows.first()
        assertTrue("title was '${first.title}'", first.title.startsWith("Sama ada chat"))
        assertEquals("20261201_024816_1e1ac7cb", first.id)
        assertTrue("preview was '${first.preview}'", first.preview.startsWith("[Liyana Amil"))
        assertEquals("chip", first.group)
        assertTrue("time was '${first.subtitle}'", first.subtitle.endsWith("ago"))
    }

    @Test
    fun everyRowHasAnIdWithoutSpaces() {
        for (name in listOf("sessions-default.txt", "sessions-profile.txt")) {
            for (row in SessionTable.parse(fixture(name), "x")) {
                assertTrue("bad id '${row.id}' in $name", row.id.isNotBlank() && !row.id.contains(" "))
                assertTrue("bad title '${row.title}' in $name", row.title.isNotBlank())
            }
        }
    }
}
