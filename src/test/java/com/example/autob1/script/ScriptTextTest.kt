package com.example.autob1.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTextTest {

    /** Compact form of a step tree, e.g. "T12 W500 L3[T15 W300] K:BACK". */
    private fun show(steps: List<Step>): String = steps.joinToString(" ") {
        when (it) {
            is Step.Touch -> "T${it.touchId}"
            is Step.Switch -> if (it.isPause) "W${it.withinMs}"
                else "SW${it.withinMs}{" + it.branches.joinToString("|") { b ->
                    (b.condition?.let { c -> ActionCatalog.describe(c) } ?: "else") + ":[" + show(b.steps) + "]"
                } + "}"
            is Step.Branch -> "?branch"
            is Step.While -> "WH(${ActionCatalog.describe(it.condition)}${it.forMs?.let { ms -> " for$ms" } ?: ""})[${show(it.steps)}]"
            is Step.Comment -> "#${it.text}"
            is Step.On -> "ON(${ActionCatalog.describe(it.condition)})[${show(it.steps)}]"
            is Step.Stop -> "STOP"
            is Step.Break -> "BRK"
            is Step.Loop -> "L${it.times}[${show(it.steps)}]"
            is Step.RunScript -> "R${it.scriptId}"
            is Step.Key -> "K:${it.key}"
            is Step.TypeText -> "Y:${it.text}"
            is Step.OpenApp -> "O:${it.packageName}"
            is Step.CloseApp -> "C:${it.packageName}"
            is Step.Shell -> "S:${it.command}"
            is Step.Photo -> "P:" + ActionCatalog.describe(it)
            is Step.Video -> "V:" + ActionCatalog.describe(it)
        }
    }

    private val scripts = object : ScriptText.Lookup {
        override fun scriptIds(name: String) = when (name.lowercase()) {
            "close popup" -> listOf(7L)
            "twin" -> listOf(8L, 9L)
            "caller" -> listOf(10L)
            else -> emptyList()
        }
        override fun canRun(scriptId: Long) = scriptId != 10L
        override fun touchExists(touchId: Long) = touchId != 99L
    }

    @Test
    fun parsesTheReadmeExample() {
        val p = ScriptText.parse(
            """
            # Open and farm
            name "Farm"
            limit 2m
            open com.example.game
            wait 3000
            touch 12
            loop 3 {
              touch 15
              wait 300
            }
            key back
            type "hi \"you\""
            close com.example.game
            run "Close popup"
            """.trimIndent(), scripts
        )
        assertEquals(emptyList<String>(), p.errors)
        assertEquals("Farm", p.name)
        assertEquals(120_000L, p.timeLimitMs)
        // A whole-line comment is kept as a step.
        assertEquals("#Open and farm O:com.example.game W3000 T12 L3[T15 W300] K:BACK Y:hi \"you\" C:com.example.game R7", show(p.steps))
    }

    @Test
    fun loopsCanBeWrittenOnOneLineAndNested() {
        val p = ScriptText.parse("loop 2 { touch 1  wait 5  loop 3 { key HOME } }")
        assertTrue(p.errors.toString(), p.ok)
        assertEquals("L2[T1 W5 L3[K:HOME]]", show(p.steps))
        assertNull(p.name)
        assertNull(p.timeLimitMs)
    }

    @Test
    fun formatThenParseGivesTheSameScript() {
        val s = Script(1, "My \"best\" script", 90_000L, mutableListOf(
            Step.Touch(3), Step.pause(250),
            Step.Loop(4, mutableListOf(Step.Key("ENTER"), Step.Loop(2, mutableListOf(Step.TypeText("a\\b"))))),
            Step.OpenApp("com.a.b"), Step.Shell("echo 'x' \"y\""), Step.RunScript(7)
        ))
        val text = ScriptText.format(s, scriptName = { if (it == 7L) "Close popup" else null }, touchName = { "Open menu" })
        assertTrue(text, text.contains("touch 3  # Open menu"))
        assertTrue(text, text.contains("limit 90s"))
        val p = ScriptText.parse(text, scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals(s.name, p.name)
        assertEquals(90_000L, p.timeLimitMs)
        assertEquals(show(s.steps), show(p.steps))
        assertEquals(listOf("echo 'x' \"y\""), p.shellCommands)
    }

    @Test
    fun errorsHaveLineNumbersAndAllAreReported() {
        val p = ScriptText.parse(
            """
            key VOLUMEUP
            wait soon
            jump 3
            touch 5
            open not a package
            type ""
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "line 1: unknown key VOLUMEUP (see the key list in Help)",
                "line 2: \"soon\" is not a time (use e.g. 500, 2s or 1m)",
                "line 3: unknown step \"jump\" (see Help)",
                "line 5: \"not\" is not a package name (like com.whatsapp)",
                "line 5: unexpected \"a\" after open",
                "line 6: the text to type is empty",
            ),
            p.errors
        )
        assertEquals("T5", show(p.steps)) // only valid steps are kept
    }

    @Test
    fun valuesMustBeOnTheSameLineAsTheirWord() {
        val p = ScriptText.parse("wait\n500")
        assertEquals("line 1: wait needs a time in milliseconds, e.g. wait 500", p.errors[0])
    }

    @Test
    fun bracesAreChecked() {
        assertEquals(listOf("line 1: this loop's { is never closed with }"), ScriptText.parse("loop 2 {\n touch 1").errors)
        assertEquals(listOf("line 2: } without a loop to close"), ScriptText.parse("touch 1\n}").errors)
        assertEquals(
            listOf("line 1: loop times must be a number from 1 to 10000"),
            ScriptText.parse("loop 0 { touch 1 }\ntouch 2").errors
        )
        assertEquals(listOf("line 1: loop needs a number of times, e.g. loop 3 { … }"), ScriptText.parse("loop { touch 1 }").errors)
    }

    @Test
    fun runChecksNamesAndRecursion() {
        val p = ScriptText.parse("run \"nope\"\nrun \"twin\"\nrun \"Caller\"\nrun Close", scripts)
        assertEquals(
            listOf(
                "line 1: no saved script is called \"nope\"",
                "line 2: 2 scripts are called \"twin\"; rename one of them first",
                "line 3: \"Caller\" can't be run from here: it would lead back to this script",
                "line 4: run needs a script name in double quotes, e.g. run \"…\"",
            ),
            p.errors
        )
    }

    @Test
    fun limitsAndWaitsAcceptUnits() {
        val p = ScriptText.parse("limit 90\nwait 2s\nwait 1m\nwait 40ms")
        assertTrue(p.errors.toString(), p.ok)
        assertEquals(90_000L, p.timeLimitMs)
        assertEquals("W2000 W60000 W40", show(p.steps))
        assertEquals(listOf("line 1: the limit must be between 1 s and 24 h"), ScriptText.parse("limit 25h\ntouch 1").errors)
        assertEquals(listOf("line 1: a wait must be between 1 ms and 1 hour"), ScriptText.parse("wait 2h").errors)
        assertEquals(listOf("line 1: the limit must be whole seconds"), ScriptText.parse("limit 1500ms\ntouch 1").errors)
    }

    @Test
    fun curlyQuotesFromPhoneKeyboardsWork() {
        val p = ScriptText.parse("name “Phone”\ntype “ok”")
        assertTrue(p.errors.toString(), p.ok)
        assertEquals("Phone", p.name)
        assertEquals("Y:ok", show(p.steps))
    }

    @Test
    fun missingTouchesAreWarningsAndShellIsCollected() {
        val p = ScriptText.parse("touch 99\nshell \"rm -rf /sdcard/x\"", scripts)
        assertTrue(p.ok)
        assertEquals(listOf("line 1: touch 99 is not recorded on this phone; it will be skipped"), p.warnings)
        assertEquals(listOf("rm -rf /sdcard/x"), p.shellCommands)
    }

    @Test
    fun emptyScriptIsAnError() {
        assertEquals(listOf("the script has no steps"), ScriptText.parse("# nothing\nname \"x\"").errors)
    }

    private fun src(label: String, text: String) = ScriptText.Source(label, text)

    @Test
    fun severalFilesCanRunEachOther() {
        val m = ScriptText.parseMany(listOf(
            src("Main.txt", "name \"Main\"\nrun \"Helper\"\nrun \"Close popup\""),
            src("Helper.txt", "touch 1"), // no name line: named after the file
        ), scripts)
        assertTrue(m.allErrors.toString(), m.ok)
        assertEquals(listOf("Main", "Helper"), m.items.map { it.name })
        assertEquals("R-2 R7", show(m.items[0].parsed.steps)) // Helper from the files, Close popup saved
        val saved = mapOf(-1L to 101L, -2L to 102L)
        ScriptText.remapScripts(m.items[0].parsed.steps) { saved[it] ?: it }
        assertEquals("R102 R7", show(m.items[0].parsed.steps))
    }

    @Test
    fun filesCantLeadBackAndErrorsNameTheFile() {
        val m = ScriptText.parseMany(listOf(
            src("a.txt", "name \"A\"\nrun \"B\""),
            src("b.txt", "name \"B\"\nwait 1\nrun \"A\"\nkey NOPE"),
        ))
        assertEquals(listOf(
            "a.txt, line 2: \"B\" can't be run from here: it would lead back to this script",
            "b.txt, line 3: \"A\" can't be run from here: it would lead back to this script",
            "b.txt, line 4: unknown key NOPE (see the key list in Help)",
        ), m.allErrors)
    }

    @Test
    fun namesAcrossFilesMustDiffer() {
        val m = ScriptText.parseMany(listOf(src("1.txt", "name \"X\"\ntouch 1"), src("x.txt", "touch 2")))
        assertEquals(listOf("1.txt, x.txt are all called \"X\"; names must differ"), m.errors)
    }

    @Test
    fun waitForLinesRoundTrip() {
        val text = """
            wait for tap
            wait for tap in 0 0 540 400 max 30 else continue
            wait for button volume_up max 2m
            wait for color 540 1200 33cc66 tolerance 10 else stop
            wait for color 1 2 0x00FF00
            wait 500
        """.trimIndent()
        val p = ScriptText.parse(text)
        assertTrue(p.errors.toString(), p.ok)
        // Old phase 6 lines become switches: one empty branch, and else stop unless "else continue".
        assertEquals(
            "SWnull{tap:[]|else:[STOP]} SW30000{tap in 0 0 540 400:[]} " +
                "SW120000{button VOLUME_UP:[]|else:[STOP]} SWnull{color 540 1200 33CC66 tolerance 10:[]|else:[STOP]} " +
                "SWnull{color 1 2 00FF00:[]|else:[STOP]} W500",
            show(p.steps)
        )
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 60_000, p.steps)))
        assertEquals(show(p.steps), show(again.steps))
    }

    @Test
    fun waitForErrors() {
        val p = ScriptText.parse(
            """
            wait for
            wait for sound
            wait for button POWER
            wait for color 5 5 green
            wait for tap in 10 10 5 50
            wait for tap max soon
            wait for tap else maybe
            """.trimIndent()
        )
        assertEquals(listOf(
            "line 1: wait for needs tap, button or color (see Help)",
            "line 2: can't wait for \"sound\" (use tap, button or color)",
            "line 3: unknown button POWER (use VOLUME_UP or VOLUME_DOWN)",
            "line 4: \"green\" is not a color like 33CC66 (red, green, blue in hex)",
            "line 5: the area must have right > left and bottom > top",
            "line 6: max needs a time from 1 s to 24 h, e.g. max 30s",
            "line 7: else must be followed by continue or stop",
        ), p.errors)
    }

    @Test
    fun photoLines() {
        val p = ScriptText.parse("photo 0\nphoto 0:4 flash AUTO\nphoto front\nphoto 1 flash maybe")
        assertEquals("P:photo 0 P:photo 0:4 flash auto", show(p.steps))
        assertEquals(listOf(
            "line 3: \"front\" is not a camera id like 0 or 1 (see Help)",
            "line 4: flash must be off, on or auto",
        ), p.errors)
    }

    @Test
    fun photoZoomAndVideoLines() {
        val p = ScriptText.parse(
            """
            photo 0 zoom 2x flash auto
            photo 1 flash on zoom 1.5
            video 0 30s
            video 1 2m zoom 3x light on mute
            touch 5
            """.trimIndent()
        )
        assertTrue(p.errors.toString(), p.ok)
        assertEquals(
            "P:photo 0 zoom 2x flash auto P:photo 1 zoom 1.5x flash on V:video 0 30s " +
                "V:video 1 2m zoom 3x light on mute T5",
            show(p.steps)
        )
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 600_000, p.steps)))
        assertEquals(show(p.steps), show(again.steps))
    }

    @Test
    fun photoAndVideoErrors() {
        val p = ScriptText.parse(
            """
            photo 0 zoom 20x
            video 0
            video 0 30s flash on
            photo 0 mute
            video 0 5s light maybe
            """.trimIndent()
        )
        assertEquals(listOf(
            "line 1: zoom must be from 1x to 10x, e.g. zoom 2x",
            "line 2: video needs a time from 1 s to 1 h after the camera, e.g. video 0 30s",
            "line 3: unknown video option \"flash\" (zoom, light on, mute, follow)",
            "line 4: unknown photo option \"mute\" (zoom, flash)",
            "line 5: light must be on or off",
        ), p.errors)
    }

    // ── Phase 8: switch, while, on, stop, break ──────────────────────────

    @Test
    fun controlFlowRoundTrips() {
        val text = """
            on button VOLUME_DOWN { key HOME  stop }
            switch within 30s {
              tap in 0 0 500 500 { key BACK }
              button VOLUME_UP { run "Close popup" }
              color 540 1200 33CC66 tolerance 10 { stop }
              else { type "nothing" }
            }
            switch within 2s
            switch within 30 s { tap { } }
            switch { tap { touch 1 } }
            while color 1 2 FFFFFF { touch 2 }
            while not tap { touch 3  wait 1s }
            while 1 { loop 2 { break } break }
            while not not button VOLUME_UP { touch 4 }
        """.trimIndent()
        val p = ScriptText.parse(text, scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals(
            "ON(button VOLUME_DOWN)[K:HOME STOP] " +
                "SW30000{tap in 0 0 500 500:[K:BACK]|button VOLUME_UP:[R7]|color 540 1200 33CC66 tolerance 10:[STOP]|else:[Y:nothing]} " +
                "W2000 SW30000{tap:[]} SWnull{tap:[T1]} WH(color 1 2 FFFFFF)[T2] WH(not tap)[T3 W1000] " +
                "WH(1)[L2[BRK] BRK] WH(not not button VOLUME_UP)[T4]",
            show(p.steps)
        )
        val again = ScriptText.parse(
            ScriptText.format(Script(1, "x", 60_000, p.steps), scriptName = { if (it == 7L) "Close popup" else null }), scripts)
        assertTrue(again.errors.toString(), again.ok)
        assertEquals(show(p.steps), show(again.steps))
    }

    @Test
    fun controlFlowErrors() {
        val p = ScriptText.parse(
            """
            break
            loop 2 { on tap { stop } }
            switch within soon { tap { } }
            switch { else { } tap { } }
            switch { else { } else { } }
            switch { 1 { } }
            on not tap { }
            while { touch 1 }
            switch { sound { } }
            switch
            while tap
            touch 1
            """.trimIndent()
        )
        assertEquals(listOf(
            "line 1: break must be inside a loop, while or on",
            "line 2: on must be at the top of the script, not inside { }",
            "line 3: within needs a time from 1 ms to 24 h, e.g. switch within 30s",
            "line 4: else must be the last branch",
            "line 5: a switch can have only one else",
            "line 6: 1 and not only work in while",
            "line 7: 1 and not only work in while",
            "line 8: while needs a condition: tap, button or color (or 1, not)",
            "line 9: \"sound\" is not a condition (use tap, button, color or else)",
            "line 10: switch needs { … } with its conditions, e.g. switch within 30s { tap { … } }",
            "line 11: while needs { … } after its condition",
        ), p.errors)
    }

    @Test
    fun combosRoundTripAndOldVideoHoldsAreConverted() {
        val text = """
            switch within 30s {
              button VOLUME_DOWN and button VOLUME_UP { photo 0 }
              tap and tap { key BACK }
              else { stop }
            }
            on tap in 0 0 540 2392 and tap in 540 0 1080 2392 { stop }
            while not tap and button VOLUME_UP and color 1 2 FFFFFF { touch 1 }
            video 0 60s when tap
            video 1 5m light on while button VOLUME_UP and tap in 0 0 10 10
            video 0 30s while tap { touch 2 }
        """.trimIndent()
        val p = ScriptText.parse(text, scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals(
            "SW30000{button VOLUME_DOWN and button VOLUME_UP:[P:photo 0]|tap and tap:[K:BACK]|else:[STOP]} " +
                "ON(tap in 0 0 540 2392 and tap in 540 0 1080 2392)[STOP] " +
                "WH(not tap and button VOLUME_UP and color 1 2 FFFFFF)[T1] " +
                // Old videos with their own condition become a video that follows a while.
                "WH(not tap)[] WH(tap)[V:video 0 1m follow BRK] " +
                "WH(button VOLUME_UP and tap in 0 0 10 10)[V:video 1 5m light on follow BRK] " +
                // A while loop on the same line after a video is a step of its own.
                "V:video 0 30s WH(tap)[T2]",
            show(p.steps)
        )
        assertEquals(2, p.warnings.count { "converted" in it })
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 60_000, p.steps), scriptName = { null }), scripts)
        assertTrue(again.errors.toString(), again.ok)
        assertEquals(show(p.steps), show(again.steps))
        assertTrue(again.warnings.none { "converted" in it })
    }

    @Test
    fun comboErrors() {
        val p = ScriptText.parse(
            """
            switch { tap and not button VOLUME_UP { } }
            while tap and { touch 1 }
            video 0 10s while
            video 0 10s when sound
            """.trimIndent()
        )
        assertEquals(listOf(
            "line 1: 1 and not only work in while",
            "line 2: and needs a condition: tap, button or color (or 1, not)",
            "line 3: while needs a condition: tap, button or color (or 1, not)",
            "line 4: \"sound\" is not a condition (use tap, button or color, 1 or not)",
        ), p.errors)
    }

    @Test
    fun aSwitchWithOnlyElseRoundTrips() {
        val p = ScriptText.parse("switch within 5s { else { touch 1 } }\nswitch within 2s { }", scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals("SW5000{else:[T1]} W2000", show(p.steps))
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 60_000, p.steps), scriptName = { null }), scripts)
        assertTrue(again.errors.toString(), again.ok)
        assertEquals(show(p.steps), show(again.steps))
    }

    @Test
    fun wholeLineCommentsAreKeptAndComeBack() {
        val text = """
            # first
            touch 1   # Open menu
            loop 2 {
              # inside the loop
              touch 2
            }
            while tap { # not kept: after a step word
              # in the while
              touch 3
            }
            switch within 5s {
              # between conditions: not kept
              tap {
                # in a branch
                stop
              }
            }
        """.trimIndent()
        val p = ScriptText.parse(text, scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals("#first T1 L2[#inside the loop T2] WH(tap)[#in the while T3] SW5000{tap:[#in a branch STOP]}", show(p.steps))
        assertTrue(p.warnings.any { "between a switch's conditions" in it })
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 60_000, p.steps)), scripts)
        assertEquals(show(p.steps), show(again.steps))
    }

    @Test
    fun aScriptOfOnlyCommentsHasNoSteps() {
        assertEquals(listOf("the script has no steps"), ScriptText.parse("# just a note\n# another").errors)
    }

    @Test
    fun whileForAndVideoFollowRoundTrip() {
        val p = ScriptText.parse("while 1 for 30s { touch 1 }\nwhile tap for 2 m { video 0 60s light on follow }", scripts)
        assertTrue(p.errors.toString(), p.ok)
        assertEquals("WH(1 for30000)[T1] WH(tap for120000)[V:video 0 1m light on follow]", show(p.steps))
        val again = ScriptText.parse(ScriptText.format(Script(1, "x", 60_000, p.steps)), scripts)
        assertEquals(show(p.steps), show(again.steps))
        assertEquals(listOf("line 1: for needs a time from 1 ms to 24 h, e.g. while 1 for 30s { … }"),
            ScriptText.parse("while 1 for soon { touch 1 }").errors)
    }
}
