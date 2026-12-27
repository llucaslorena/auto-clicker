package com.example.autob1.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionCatalogTest {

    @Test
    fun shellCommandsForEachAction() {
        assertEquals("input keyevent KEYCODE_BACK", ActionCatalog.shellCommand(Step.Key("back")))
        assertEquals("input keyevent KEYCODE_APP_SWITCH", ActionCatalog.shellCommand(Step.Key("RECENTS")))
        assertEquals(
            "monkey -p com.whatsapp -c android.intent.category.LAUNCHER 1",
            ActionCatalog.shellCommand(Step.OpenApp("com.whatsapp"))
        )
        assertEquals("am force-stop com.android.chrome", ActionCatalog.shellCommand(Step.CloseApp("com.android.chrome")))
        assertEquals("ls /sdcard", ActionCatalog.shellCommand(Step.Shell("ls /sdcard")))
    }

    @Test
    fun typedTextIsQuotedSoTheShellCannotRunAnythingElse() {
        assertEquals("input text 'hello%sworld'", ActionCatalog.shellCommand(Step.TypeText("hello world")))
        // Quotes, semicolons and $ stay literal text.
        assertEquals(
            "input text 'it'\\''s%s;%srm%s\$HOME'",
            ActionCatalog.shellCommand(Step.TypeText("it's ; rm \$HOME"))
        )
    }

    @Test
    fun unsafeOrImpossibleActionsHaveNoShellCommand() {
        assertNull(ActionCatalog.shellCommand(Step.Key("NOT_A_KEY")))
        assertNull(ActionCatalog.shellCommand(Step.TypeText("olá")))          // not typeable
        assertNull(ActionCatalog.shellCommand(Step.TypeText("")))
        assertNull(ActionCatalog.shellCommand(Step.OpenApp("com.x; reboot")))  // not a package name
        assertNull(ActionCatalog.shellCommand(Step.CloseApp("whatsapp")))
        assertNull(ActionCatalog.shellCommand(Step.Shell("   ")))
    }

    @Test
    fun packageNames() {
        assertTrue(ActionCatalog.isValidPackage("com.whatsapp"))
        assertTrue(ActionCatalog.isValidPackage("com.example.autob1"))
        assertFalse(ActionCatalog.isValidPackage("whatsapp"))
        assertFalse(ActionCatalog.isValidPackage("com.x y"))
        assertFalse(ActionCatalog.isValidPackage("1com.x"))
    }

    @Test
    fun describeUsesTheTextSyntax() {
        assertEquals("key BACK", ActionCatalog.describe(Step.Key("BACK")))
        assertEquals("type \"say \\\"hi\\\"\"", ActionCatalog.describe(Step.TypeText("say \"hi\"")))
        assertEquals("open WhatsApp (com.whatsapp)", ActionCatalog.describe(Step.OpenApp("com.whatsapp")) { "WhatsApp" })
        assertEquals("close com.whatsapp", ActionCatalog.describe(Step.CloseApp("com.whatsapp")))
        assertEquals("shell \"ls\"", ActionCatalog.describe(Step.Shell("ls")))
    }

    @Test
    fun keyNamesAreUniqueAndMapToAndroidKeycodes() {
        val names = ActionCatalog.KEYS.map { it.name }
        assertEquals(names.size, names.toSet().size)
        assertTrue(ActionCatalog.KEYS.all { it.code.startsWith("KEYCODE_") })
    }

    @Test
    fun everyHelpExampleStartsWithItsCommandWord() {
        for (e in ActionCatalog.STRUCTURE + ActionCatalog.ACTIONS) {
            val word = e.syntax.substringBefore(' ')
            assertTrue("${e.name}: ${e.example}", e.example.startsWith("$word "))
        }
    }

    @Test
    fun everyEntryIsCompleteAndConditionsHaveTheirOwnList() {
        val all = ActionCatalog.STRUCTURE + ActionCatalog.ACTIONS + ActionCatalog.CONDITIONS +
            ActionCatalog.CONTROL + ActionCatalog.TEXT
        for (e in all) {
            assertTrue(e.name, e.name.isNotBlank() && e.syntax.isNotBlank() && e.example.isNotBlank())
            assertTrue(e.name, e.notes?.isNotBlank() ?: true)
        }
        assertEquals(listOf("Tap", "Tap in an area", "Button", "Color", "And"), ActionCatalog.CONDITIONS.map { it.name })
        assertTrue(ActionCatalog.CONTROL.none { it.name.startsWith("Condition") })
        assertTrue(ActionCatalog.CONTROL.first { it.name == "While" }.notes!!.contains("start of each round"))
    }
}
