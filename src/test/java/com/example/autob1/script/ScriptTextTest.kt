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
            is Step.Wait -> "W${it.ms}"
            is Step.Loop -> "L${it.times}[${show(it.steps)}]"
            is Step.RunScript -> "R${it.scriptId}"
            is Step.Key -> "K:${it.key}"
            is Step.TypeText -> "Y:${it.text}"
            is Step.OpenApp -> "O:${it.packageName}"
            is Step.CloseApp -> "C:${it.packageName}"
            is Step.Shell -> "S:${it.command}"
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
        assertEquals("O:com.example.game W3000 T12 L3[T15 W300] K:BACK Y:hi \"you\" C:com.example.game R7", show(p.steps))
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
            Step.Touch(3), Step.Wait(250),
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
                "line 1: unknown key VOLUMEUP (see the key list in Actions help)",
                "line 2: \"soon\" is not a time (use e.g. 500, 2s or 1m)",
                "line 3: unknown step \"jump\" (see Actions help)",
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
            "b.txt, line 4: unknown key NOPE (see the key list in Actions help)",
        ), m.allErrors)
    }

    @Test
    fun namesAcrossFilesMustDiffer() {
        val m = ScriptText.parseMany(listOf(src("1.txt", "name \"X\"\ntouch 1"), src("x.txt", "touch 2")))
        assertEquals(listOf("1.txt, x.txt are all called \"X\"; names must differ"), m.errors)
    }
}
