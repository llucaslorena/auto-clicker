package com.example.autob1.script

/**
 * The text form of a script (phase 5), pure Kotlin and unit-tested.
 *
 * It uses exactly the lines of the "Actions help (-h)" screen (see ActionCatalog), plus two header
 * lines and comments:
 *
 * ```
 * name "Open and farm"
 * limit 2m
 * # a comment
 * open com.example.game
 * wait 3000
 * loop 3 {
 *   touch 15
 *   wait 300
 * }
 * run "Close popup"
 * ```
 *
 * Line breaks and indentation don't matter (`loop 3 { touch 15  wait 300 }` is fine), but each
 * value must be on the same line as its word. [parse] collects every error with its line number
 * instead of stopping at the first one.
 */
object ScriptText {

    /** What [parse] needs to know about the saved data. The defaults accept everything. */
    interface Lookup {
        /** Ids of the saved scripts with this exact name (case ignored). */
        fun scriptIds(name: String): List<Long> = emptyList()
        /** False when running this script would lead back to the script being written. */
        fun canRun(scriptId: Long): Boolean = true
        fun touchExists(touchId: Long): Boolean = true
    }

    class Parsed(
        /** From the `name` line, or null when there is none. */
        val name: String?,
        /** From the `limit` line, or null when there is none. */
        val timeLimitMs: Long?,
        val steps: MutableList<Step>,
        /** "line 7: unknown key VOLUMEUP". The script can only be saved when this is empty. */
        val errors: List<String>,
        /** Things that work but deserve a look, e.g. touches that are not recorded on this phone. */
        val warnings: List<String>,
        /** Every `shell` command, in order, so they can be shown before saving. */
        val shellCommands: List<String>
    ) {
        val ok get() = errors.isEmpty()
    }

    const val MAX_ERRORS = 30

    // ── Script → text ────────────────────────────────────────────────────

    /**
     * Writes [script] as text. [scriptName] resolves `run` steps; [touchName] adds a touch's name
     * as a comment. A step whose script was deleted is written as a comment, since it can't be run.
     */
    fun format(
        script: Script,
        scriptName: (Long) -> String? = { null },
        touchName: (Long) -> String? = { null }
    ): String {
        val sb = StringBuilder()
        sb.append("name ").append(quote(script.name)).append('\n')
        sb.append("limit ").append(formatLimit(script.timeLimitMs)).append('\n')
        if (script.steps.isNotEmpty()) sb.append('\n')
        fun write(steps: List<Step>, indent: String) {
            for (s in steps) {
                sb.append(indent)
                when (s) {
                    is Step.Touch -> {
                        sb.append("touch ").append(s.touchId)
                        touchName(s.touchId)?.takeIf { it.isNotBlank() }?.let {
                            sb.append("  # ").append(it.replace('\n', ' '))
                        }
                    }
                    is Step.Wait -> sb.append("wait ").append(s.ms)
                    is Step.Loop -> {
                        sb.append("loop ").append(s.times).append(" {\n")
                        write(s.steps, "$indent  ")
                        sb.append(indent).append('}')
                    }
                    is Step.RunScript -> {
                        val name = scriptName(s.scriptId)
                        if (name != null) sb.append("run ").append(quote(name))
                        else sb.append("# run: missing script (it was deleted)")
                    }
                    is Step.Key -> sb.append("key ").append(s.key)
                    is Step.TypeText -> sb.append("type ").append(quote(s.text))
                    is Step.OpenApp -> sb.append("open ").append(s.packageName)
                    is Step.CloseApp -> sb.append("close ").append(s.packageName)
                    is Step.Shell -> sb.append("shell ").append(quote(s.command))
                }
                sb.append('\n')
            }
        }
        write(script.steps, "")
        return sb.toString()
    }

    /** A string in double quotes, with `\`, `"` and line breaks escaped. */
    fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "") + "\""

    /** "90s", "2m", "1h" or "1500ms": the shortest exact form. */
    fun formatLimit(ms: Long): String = when {
        ms % 3_600_000L == 0L -> "${ms / 3_600_000L}h"
        ms % 60_000L == 0L -> "${ms / 60_000L}m"
        ms % 1000L == 0L -> "${ms / 1000L}s"
        else -> "${ms}ms"
    }

    // ── Several files at once ────────────────────────────────────────────

    /** One file to import: [label] names it in errors (e.g. the file name), [text] is its content. */
    class Source(val label: String, val text: String)

    /** One imported script. [tempId] (negative) is how the other files' `run` steps refer to it. */
    class Item(val tempId: Long, val source: Source, val name: String, val parsed: Parsed)

    class ParsedMany(val items: List<Item>, val errors: List<String>) {
        val ok get() = allErrors.isEmpty()
        /** Every problem, each starting with its file, e.g. "Farm.txt, line 3: unknown key X". */
        val allErrors get() = errors + items.flatMap { i -> i.parsed.errors.map { "${i.source.label}, $it" } }
        val warnings get() = items.flatMap { i -> i.parsed.warnings.map { "${i.source.label}, $it" } }
        val shellCommands get() = items.flatMap { it.parsed.shellCommands }
    }

    /**
     * Reads several files, one new script each, together. `run "<name>"` first looks for a script
     * among these files, then for a saved one; such steps get the other file's negative
     * [Item.tempId] (see [remapScripts]). No script may lead back to itself through the others.
     * A file without a `name` line is named after [Source.label] (minus ".txt").
     */
    fun parseMany(sources: List<Source>, lookup: Lookup = object : Lookup {}): ParsedMany {
        if (sources.isEmpty()) return ParsedMany(emptyList(), listOf("no files to import"))
        val errors = mutableListOf<String>()

        // Pass 1: names only.
        val names = sources.map { src ->
            parse(src.text).name ?: src.label.removeSuffix(".txt").ifBlank { "Imported script" }
        }
        names.indices.groupBy { names[it].lowercase() }.filter { it.value.size > 1 }.forEach { (_, same) ->
            errors.add("${same.joinToString { sources[it].label }} are all called ${quote(names[same[0]])}; " +
                "names must differ")
        }
        val ids = names.indices.map { -(it + 1).toLong() }
        fun ownId(name: String): Long? =
            names.indexOfFirst { it.equals(name, ignoreCase = true) }.takeIf { it >= 0 }?.let { ids[it] }

        // Pass 2: steps with calls between these files resolved, to know who runs whom.
        val firstSteps = sources.map { src ->
            parse(src.text, object : Lookup {
                override fun scriptIds(name: String) = ownId(name)?.let { listOf(it) } ?: lookup.scriptIds(name)
            }).steps
        }
        val stepsOf = { id: Long -> if (id < 0) firstSteps.getOrNull((-id - 1).toInt()) else null }

        // Pass 3: the real check, refusing calls that would lead back. Saved scripts can never lead
        // to these new ones, so only calls between the files can.
        val items = sources.mapIndexed { i, src ->
            val parsed = parse(src.text, object : Lookup {
                override fun scriptIds(name: String) = ownId(name)?.let { listOf(it) } ?: lookup.scriptIds(name)
                override fun canRun(scriptId: Long) = scriptId >= 0 || ScriptTree.canCall(ids[i], scriptId, stepsOf)
                override fun touchExists(touchId: Long) = lookup.touchExists(touchId)
            })
            Item(ids[i], src, names[i], parsed)
        }
        return ParsedMany(items, errors)
    }

    /** Changes the script id of every `run` step in [steps] (e.g. temporary ids → saved ids). */
    fun remapScripts(steps: List<Step>, map: (Long) -> Long) {
        for (s in steps) when (s) {
            is Step.RunScript -> s.scriptId = map(s.scriptId)
            is Step.Loop -> remapScripts(s.steps, map)
            else -> {}
        }
    }

    // ── Text → script ────────────────────────────────────────────────────

    private enum class Kind { WORD, STRING, OPEN, CLOSE }

    private class Token(val kind: Kind, val text: String, val line: Int)

    private class Tokens(val list: List<Token>) {
        var pos = 0
        fun peek(): Token? = list.getOrNull(pos)
        fun next(): Token? = list.getOrNull(pos++)
        /** The next token only if it is on [line] (values must sit next to their word). */
        fun nextOnLine(line: Int): Token? = peek()?.takeIf { it.line == line }?.also { pos++ }
        /** Skips the rest of a bad line, but not braces, so loops stay balanced. */
        fun skipLine(line: Int) {
            while (true) {
                val t = peek() ?: return
                if (t.line != line || t.kind == Kind.OPEN || t.kind == Kind.CLOSE) return
                pos++
            }
        }
    }

    fun parse(text: String, lookup: Lookup = object : Lookup {}): Parsed {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val shell = mutableListOf<String>()
        fun err(line: Int, msg: String) { if (errors.size < MAX_ERRORS) errors.add("line $line: $msg") }

        val tokens = Tokens(tokenize(text, ::err))
        var name: String? = null
        var limit: Long? = null

        fun parseBlock(depth: Int, openLine: Int): MutableList<Step> {
            val steps = mutableListOf<Step>()
            while (true) {
                val t = tokens.next()
                if (t == null) {
                    if (depth > 0) err(openLine, "this loop's { is never closed with }")
                    return steps
                }
                when (t.kind) {
                    Kind.CLOSE -> {
                        if (depth > 0) return steps
                        err(t.line, "} without a loop to close")
                        continue
                    }
                    Kind.OPEN -> { err(t.line, "{ without a loop before it"); continue }
                    Kind.STRING -> { err(t.line, "expected a step, found ${quote(t.text)}"); tokens.skipLine(t.line); continue }
                    Kind.WORD -> {}
                }
                val line = t.line
                fun word(what: String): String? {
                    val v = tokens.nextOnLine(line)
                    if (v == null || v.kind != Kind.WORD) {
                        err(line, "${t.text.lowercase()} needs $what")
                        if (v != null && (v.kind == Kind.OPEN || v.kind == Kind.CLOSE)) tokens.pos-- // keep braces balanced
                        else tokens.skipLine(line)
                        return null
                    }
                    return v.text
                }
                fun string(what: String): String? {
                    val v = tokens.nextOnLine(line)
                    if (v == null || v.kind != Kind.STRING) {
                        err(line, "${t.text.lowercase()} needs $what in double quotes, e.g. ${t.text.lowercase()} \"…\"")
                        if (v != null && v.kind != Kind.OPEN && v.kind != Kind.CLOSE) tokens.skipLine(line)
                        else if (v != null) tokens.pos--
                        return null
                    }
                    return v.text
                }

                when (t.text.lowercase()) {
                    "name" -> {
                        val v = string("the script's name") ?: continue
                        when {
                            depth > 0 -> err(line, "name must be outside loops")
                            name != null -> err(line, "the name is already set")
                            v.isBlank() -> err(line, "the name is empty")
                            else -> name = v.trim()
                        }
                    }
                    "limit" -> {
                        val v = word("a time, e.g. limit 60s, limit 5m or limit 1h") ?: continue
                        val ms = parseDuration(v, defaultUnitMs = 1000L)
                        when {
                            depth > 0 -> err(line, "limit must be outside loops")
                            limit != null -> err(line, "the limit is already set")
                            ms == null -> err(line, "\"$v\" is not a time (use e.g. 60s, 5m, 1h)")
                            ms < Script.MIN_TIME_LIMIT_MS || ms > Script.MAX_TIME_LIMIT_MS ->
                                err(line, "the limit must be between 1 s and 24 h")
                            ms % 1000L != 0L -> err(line, "the limit must be whole seconds")
                            else -> limit = ms
                        }
                    }
                    "touch" -> {
                        val v = word("a touch id, e.g. touch 12") ?: continue
                        val id = v.toLongOrNull()
                        if (id == null || id < 0) err(line, "\"$v\" is not a touch id (a number from Touch Recorder)")
                        else {
                            if (!lookup.touchExists(id)) warnings.add("line $line: touch $id is not recorded on this phone; it will be skipped")
                            steps.add(Step.Touch(id))
                        }
                    }
                    "wait" -> {
                        val v = word("a time in milliseconds, e.g. wait 500") ?: continue
                        val ms = parseDuration(v, defaultUnitMs = 1L)
                        when {
                            ms == null -> err(line, "\"$v\" is not a time (use e.g. 500, 2s or 1m)")
                            ms < 1 || ms > Script.MAX_WAIT_MS -> err(line, "a wait must be between 1 ms and 1 hour")
                            else -> steps.add(Step.Wait(ms))
                        }
                    }
                    "loop" -> {
                        val v = word("a number of times, e.g. loop 3 { … }")
                        val times = v?.toIntOrNull()
                        if (v != null && (times == null || times < 1 || times > Script.MAX_LOOP_TIMES)) {
                            err(line, "loop times must be a number from 1 to ${Script.MAX_LOOP_TIMES}")
                        }
                        val brace = tokens.peek()
                        if (brace?.kind != Kind.OPEN) {
                            if (v != null) err(line, "loop needs { after the number")
                            continue
                        }
                        tokens.next()
                        val inner = parseBlock(depth + 1, brace.line)
                        if (times != null && times in 1..Script.MAX_LOOP_TIMES) steps.add(Step.Loop(times, inner))
                    }
                    "run" -> {
                        val v = string("a script name") ?: continue
                        val ids = lookup.scriptIds(v.trim())
                        when {
                            ids.isEmpty() -> err(line, "no saved script is called ${quote(v)}")
                            ids.size > 1 -> err(line, "${ids.size} scripts are called ${quote(v)}; rename one of them first")
                            !lookup.canRun(ids[0]) -> err(line, "${quote(v)} can't be run from here: it would lead back to this script")
                            else -> steps.add(Step.RunScript(ids[0]))
                        }
                    }
                    "key" -> {
                        val v = word("a key name, e.g. key BACK") ?: continue
                        val key = ActionCatalog.keyByName(v)
                        if (key == null) err(line, "unknown key $v (see the key list in Actions help)")
                        else steps.add(Step.Key(key.name))
                    }
                    "type" -> {
                        val v = string("the text") ?: continue
                        when {
                            v.isEmpty() -> err(line, "the text to type is empty")
                            !ActionCatalog.isTypeable(v) -> err(line, "only keyboard characters can be typed (no emoji or accents)")
                            else -> steps.add(Step.TypeText(v))
                        }
                    }
                    "open", "close" -> {
                        val v = word("a package name, e.g. ${t.text.lowercase()} com.whatsapp") ?: continue
                        when {
                            !ActionCatalog.isValidPackage(v) -> err(line, "\"$v\" is not a package name (like com.whatsapp)")
                            t.text.equals("open", ignoreCase = true) -> steps.add(Step.OpenApp(v))
                            else -> steps.add(Step.CloseApp(v))
                        }
                    }
                    "shell" -> {
                        val v = string("the command") ?: continue
                        if (v.isBlank()) err(line, "the shell command is empty")
                        else { steps.add(Step.Shell(v)); shell.add(v) }
                    }
                    else -> {
                        err(line, "unknown step \"${t.text}\" (see Actions help)")
                        tokens.skipLine(line)
                        continue
                    }
                }
                // Anything left on the line after a complete step is a mistake.
                val extra = tokens.peek()
                if (extra != null && extra.line == line && extra.kind != Kind.OPEN && extra.kind != Kind.CLOSE &&
                    !(extra.kind == Kind.WORD && extra.text.lowercase() in STEP_WORDS)
                ) {
                    err(line, "unexpected \"${extra.text}\" after ${t.text.lowercase()}")
                    tokens.skipLine(line)
                }
            }
        }

        val steps = parseBlock(0, 1)
        if (steps.isEmpty() && errors.isEmpty()) errors.add("the script has no steps")
        return Parsed(name, limit, steps, errors, warnings, shell)
    }

    private val STEP_WORDS = setOf("name", "limit", "touch", "wait", "loop", "run", "key", "type", "open", "close", "shell")

    /** "500" (in [defaultUnitMs]), "500ms", "2s", "5m", "1h"; null when it isn't a time or is too big. */
    fun parseDuration(s: String, defaultUnitMs: Long): Long? {
        val m = Regex("""(\d{1,9})(ms|s|m|h)?""").matchEntire(s.lowercase()) ?: return null
        val n = m.groupValues[1].toLong()
        val unit = when (m.groupValues[2]) {
            "ms" -> 1L
            "s" -> 1000L
            "m" -> 60_000L
            "h" -> 3_600_000L
            else -> defaultUnitMs
        }
        return n * unit
    }

    private fun tokenize(text: String, err: (Int, String) -> Unit): List<Token> {
        val out = mutableListOf<Token>()
        var line = 1
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\n' -> { line++; i++ }
                c.isWhitespace() -> i++
                c == '#' -> { while (i < text.length && text[i] != '\n') i++ }
                c == '{' -> { out.add(Token(Kind.OPEN, "{", line)); i++ }
                c == '}' -> { out.add(Token(Kind.CLOSE, "}", line)); i++ }
                c == '"' || c == '“' || c == '”' -> {
                    // Phone keyboards often type curly quotes; accept them too.
                    val sb = StringBuilder()
                    i++
                    var closed = false
                    while (i < text.length && text[i] != '\n') {
                        val d = text[i]
                        if (d == '\\' && i + 1 < text.length && text[i + 1] != '\n') {
                            sb.append(when (val e = text[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> e })
                            i += 2
                            continue
                        }
                        if (d == '"' || d == '“' || d == '”') { closed = true; i++; break }
                        sb.append(d)
                        i++
                    }
                    if (closed) out.add(Token(Kind.STRING, sb.toString(), line))
                    else err(line, "a text in quotes is not closed with \"")
                }
                else -> {
                    val start = i
                    while (i < text.length && !text[i].isWhitespace() && text[i] !in "{}\"#“”") i++
                    out.add(Token(Kind.WORD, text.substring(start, i), line))
                }
            }
        }
        return out
    }
}
