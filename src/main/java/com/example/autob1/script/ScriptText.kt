package com.example.autob1.script

/**
 * The text form of a script (phase 5), pure Kotlin and unit-tested.
 *
 * It uses exactly the lines of the Help screen (see ActionCatalog), plus two header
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
            fun block(header: String, inner: List<Step>) {
                sb.append(header)
                if (inner.isEmpty()) { sb.append(" { }"); return }
                sb.append(" {\n")
                write(inner, "$indent  ")
                sb.append(indent).append('}')
            }
            for (s in steps) {
                sb.append(indent)
                when (s) {
                    is Step.Touch -> {
                        sb.append("touch ").append(s.touchId)
                        touchName(s.touchId)?.takeIf { it.isNotBlank() }?.let {
                            sb.append("  # ").append(it.replace('\n', ' '))
                        }
                    }
                    is Step.Loop -> block("loop ${s.times}", s.steps)
                    is Step.Switch -> when {
                        s.isPause && s.withinMs != null -> sb.append("wait ").append(s.withinMs)
                        else -> {
                            sb.append(ActionCatalog.describeSwitch(s)).append(" {")
                            if (s.branches.isEmpty()) sb.append(" }")
                            else {
                                sb.append('\n')
                                for (b in s.branches) {
                                    sb.append(indent).append("  ")
                                    val inner = "$indent  "
                                    // Branch bodies are written one level deeper than their condition.
                                    sb.append(b.condition?.let { ActionCatalog.describe(it) } ?: "else")
                                    if (b.steps.isEmpty()) sb.append(" { }")
                                    else {
                                        sb.append(" {\n")
                                        write(b.steps, "$inner  ")
                                        sb.append(inner).append('}')
                                    }
                                    sb.append('\n')
                                }
                                sb.append(indent).append('}')
                            }
                        }
                    }
                    is Step.Branch -> sb.append("# (a branch outside its switch)")
                    is Step.While -> block("while ${ActionCatalog.describe(s.condition)}" +
                        (s.forMs?.let { " for ${formatLimit(it)}" } ?: ""), s.steps)
                    is Step.Comment -> sb.append("# ").append(s.text.replace('\n', ' '))
                    is Step.On -> block("on ${ActionCatalog.describe(s.condition)}", s.steps)
                    is Step.Stop -> sb.append("stop")
                    is Step.Break -> sb.append("break")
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
                    is Step.Photo -> sb.append(ActionCatalog.describe(s))
                    is Step.Video -> sb.append(ActionCatalog.describe(s))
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
        for (s in ScriptTree.all(steps)) if (s is Step.RunScript) s.scriptId = map(s.scriptId)
    }

    // ── Text → script ────────────────────────────────────────────────────

    /** COMMENT: a whole line that starts with # (kept as a step); a # after a step is skipped. */
    private enum class Kind { WORD, STRING, OPEN, CLOSE, COMMENT }

    private class Token(val kind: Kind, val text: String, val line: Int)

    private class Tokens(val list: List<Token>) {
        var pos = 0
        fun peek(): Token? = list.getOrNull(pos)
        fun next(): Token? = list.getOrNull(pos++)
        /** The next token only if it is on [line] (values must sit next to their word). */
        fun nextOnLine(line: Int): Token? = peek()?.takeIf { it.line == line }?.also { pos++ }
        /** The next word on [line], leaving anything else (e.g. a brace) in place. */
        fun nextWordOnLine(line: Int): String? = peek()?.takeIf { it.line == line && it.kind == Kind.WORD }?.also { pos++ }?.text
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

        // Set below: switch blocks and step blocks contain each other.
        var parseBranchesRef: ((Int, Boolean) -> MutableList<Step.Branch>?)? = null

        /** [inLoop]: a break here leaves a loop, while or handler. */
        fun parseBlock(depth: Int, openLine: Int, inLoop: Boolean = false, what: String = "loop"): MutableList<Step> {
            val steps = mutableListOf<Step>()
            while (true) {
                val t = tokens.next()
                if (t == null) {
                    if (depth > 0) err(openLine, "this $what's { is never closed with }")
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
                    Kind.COMMENT -> { steps.add(Step.Comment(t.text)); continue }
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
                        val nextTok = tokens.peek()
                        if (nextTok != null && nextTok.line == line && nextTok.kind == Kind.WORD &&
                            nextTok.text.equals("for", ignoreCase = true)
                        ) {
                            tokens.next()
                            val w = parseWaitFor(tokens, line, ::err)
                            if (w == null) tokens.skipLine(line) else steps.add(w)
                            continue
                        }
                        val v = word("a time in milliseconds, e.g. wait 500") ?: continue
                        val ms = parseDuration(v, defaultUnitMs = 1L)
                        when {
                            ms == null -> err(line, "\"$v\" is not a time (use e.g. 500, 2s or 1m)")
                            ms < 1 || ms > Script.MAX_WAIT_MS -> err(line, "a wait must be between 1 ms and 1 hour")
                            else -> steps.add(Step.pause(ms))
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
                        val inner = parseBlock(depth + 1, brace.line, inLoop = true)
                        if (times != null && times in 1..Script.MAX_LOOP_TIMES) steps.add(Step.Loop(times, inner))
                    }
                    "switch" -> {
                        var within: Long? = null
                        var bad = false
                        val p = tokens.peek()
                        if (p != null && p.line == line && p.kind == Kind.WORD && p.text.equals("within", ignoreCase = true)) {
                            tokens.next()
                            within = readTime(tokens, line)
                            if (within == null || within < 1 || within > Script.MAX_TIME_LIMIT_MS) {
                                err(line, "within needs a time from 1 ms to 24 h, e.g. switch within 30s")
                                bad = true
                                tokens.skipLine(line)
                            }
                        }
                        val brace = tokens.peek()
                        if (brace?.kind != Kind.OPEN) {
                            // `switch within 2s` with no braces: a pause.
                            if (within != null && !bad) steps.add(Step.Switch(within))
                            else if (!bad) err(line, "switch needs { … } with its conditions, e.g. switch within 30s { tap { … } }")
                            continue
                        }
                        tokens.next()
                        val branches = parseBranchesRef!!(brace.line, inLoop) ?: continue
                        if (!bad) steps.add(Step.Switch(within, branches))
                        continue
                    }
                    "while", "on" -> {
                        val isWhile = t.text.equals("while", ignoreCase = true)
                        val kw = t.text.lowercase()
                        val cond = parseCondition(tokens, line, ::err, kw, allowWhileOnly = isWhile)
                        if (cond == null) tokens.skipLine(line)
                        var forMs: Long? = null
                        var badFor = false
                        val f = tokens.peek()
                        if (cond != null && isWhile && f != null && f.line == line && f.kind == Kind.WORD &&
                            f.text.equals("for", ignoreCase = true)
                        ) {
                            tokens.next()
                            forMs = readTime(tokens, line)
                            if (forMs == null || forMs < 1 || forMs > Script.MAX_TIME_LIMIT_MS) {
                                err(line, "for needs a time from 1 ms to 24 h, e.g. while 1 for 30s { … }")
                                badFor = true
                                if (tokens.peek()?.let { it.line == line && it.kind != Kind.OPEN } == true) tokens.skipLine(line)
                            }
                        }
                        val brace = tokens.peek()
                        if (brace?.kind != Kind.OPEN) {
                            if (cond != null) err(line, "$kw needs { … } after its condition")
                            continue
                        }
                        tokens.next()
                        val inner = parseBlock(depth + 1, brace.line, inLoop = true, what = kw)
                        when {
                            cond == null || badFor -> {}
                            !isWhile && depth > 0 -> err(line, "on must be at the top of the script, not inside { }")
                            isWhile -> steps.add(Step.While(cond, inner, forMs))
                            else -> steps.add(Step.On(cond, inner))
                        }
                        continue
                    }
                    "stop" -> steps.add(Step.Stop())
                    "break" -> {
                        if (!inLoop) err(line, "break must be inside a loop, while or on")
                        else steps.add(Step.Break())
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
                        if (key == null) err(line, "unknown key $v (see the key list in Help)")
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
                    "photo", "video" -> {
                        val isVideo = t.text.equals("video", ignoreCase = true)
                        val v = word(if (isVideo) "a camera id and a time, e.g. video 0 30s" else "a camera id, e.g. photo 0 (see Help)") ?: continue
                        if (!ActionCatalog.isValidCamera(v)) {
                            err(line, "\"$v\" is not a camera id like 0 or 1 (see Help)")
                            tokens.skipLine(line)
                            continue
                        }
                        var duration = 0L
                        if (isVideo) {
                            val d = tokens.nextOnLine(line)?.takeIf { it.kind == Kind.WORD }?.text
                            val ms = d?.let { parseDuration(it, defaultUnitMs = 1000L) }
                            if (ms == null || ms < Script.MIN_VIDEO_MS || ms > Script.MAX_VIDEO_MS) {
                                err(line, "video needs a time from 1 s to 1 h after the camera, e.g. video 0 30s")
                                tokens.skipLine(line)
                                continue
                            }
                            duration = ms
                        }
                        var flash = Step.Flash.OFF
                        var zoom = 1f
                        var light = false
                        var sound = true
                        var hold: Condition? = null
                        var waitForHold = false
                        var follow = false
                        var bad: String? = null
                        while (bad == null) {
                            val p = tokens.peek() ?: break
                            if (p.line != line || p.kind != Kind.WORD) break
                            val opt = p.text.lowercase()
                            if (isVideo && hold == null && (opt == "while" || opt == "when")) {
                                // Old form "video 0 30s while tap" (converted below). But "while … {" on the
                                // same line is a while loop after the video: leave it for the next step.
                                val start = tokens.pos
                                tokens.next()
                                val c = parseCondition(tokens, line, ::err, opt, allowWhileOnly = true)
                                if (c == null) { bad = ""; break } // already reported
                                if (opt == "while" && tokens.peek()?.let { it.line == line && (it.kind == Kind.OPEN ||
                                        it.kind == Kind.WORD && it.text.equals("for", ignoreCase = true)) } == true) {
                                    tokens.pos = start
                                    break
                                }
                                hold = c
                                waitForHold = opt == "when"
                                continue
                            }
                            if (opt in STEP_WORDS) break
                            tokens.next()
                            fun value() = tokens.nextOnLine(line)?.takeIf { it.kind == Kind.WORD }?.text
                            when {
                                opt == "zoom" -> zoom = value()?.let { ActionCatalog.parseZoom(it) }
                                    ?: run { bad = "zoom must be from 1x to 10x, e.g. zoom 2x"; zoom }
                                opt == "flash" && !isVideo -> flash = value()?.let { f ->
                                    runCatching { Step.Flash.valueOf(f.uppercase()) }.getOrNull()
                                } ?: run { bad = "flash must be off, on or auto"; flash }
                                opt == "light" && isVideo -> when (value()?.lowercase()) {
                                    "on" -> light = true
                                    "off" -> light = false
                                    else -> bad = "light must be on or off"
                                }
                                opt == "mute" && isVideo -> sound = false
                                opt == "follow" && isVideo -> follow = true
                                else -> bad = if (isVideo) "unknown video option \"${p.text}\" (zoom, light on, mute, follow)"
                                    else "unknown photo option \"${p.text}\" (zoom, flash)"
                            }
                        }
                        if (bad != null) {
                            if (bad!!.isNotEmpty()) err(line, bad!!) // empty: the condition already reported it
                            tokens.skipLine(line)
                            continue
                        }
                        if (!isVideo) steps.add(Step.Photo(v, flash, zoom))
                        else {
                            val video = Step.Video(v, duration, zoom, light, sound, follow)
                            if (hold == null) steps.add(video)
                            else {
                                steps.addAll(Step.oldHeldVideo(video, hold!!, waitForHold))
                                warnings.add("line $line: \"video … ${if (waitForHold) "when" else "while"} …\" is now written " +
                                    "with a while around the video; it was converted")
                            }
                        }
                    }
                    "shell" -> {
                        val v = string("the command") ?: continue
                        if (v.isBlank()) err(line, "the shell command is empty")
                        else { steps.add(Step.Shell(v)); shell.add(v) }
                    }
                    else -> {
                        err(line, "unknown step \"${t.text}\" (see Help)")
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

        /** The inside of `switch … {`: `<condition> { … }` lines and an optional last `else { … }`. */
        fun parseBranches(openLine: Int, inLoop: Boolean): MutableList<Step.Branch>? {
            val branches = mutableListOf<Step.Branch>()
            var ok = true
            while (true) {
                val t = tokens.next()
                if (t == null) { err(openLine, "this switch's { is never closed with }"); return null }
                if (t.kind == Kind.CLOSE) break
                if (t.kind == Kind.COMMENT) {
                    warnings.add("line ${t.line}: a comment between a switch's conditions is not kept; put it inside a condition's { }")
                    continue
                }
                if (t.kind != Kind.WORD) {
                    err(t.line, "expected a condition (tap, button, color) or else inside the switch")
                    if (t.kind == Kind.OPEN) parseBlock(1, t.line, inLoop) else tokens.skipLine(t.line)
                    ok = false
                    continue
                }
                val isElse = t.text.equals("else", ignoreCase = true)
                val cond = if (isElse) null else {
                    tokens.pos--
                    parseCondition(tokens, t.line, ::err, "switch", allowWhileOnly = false, inSwitch = true)
                        ?: run { tokens.skipLine(t.line); ok = false; null }
                }
                val brace = tokens.peek()
                if (brace?.kind != Kind.OPEN) {
                    if (isElse || cond != null) err(t.line, "${if (isElse) "else" else ActionCatalog.describe(cond!!)} needs { … } with its steps")
                    ok = false
                    continue
                }
                tokens.next()
                val inner = parseBlock(2, brace.line, inLoop, what = "branch")
                if (!isElse && cond == null) continue
                if (branches.any { it.condition == null }) {
                    err(t.line, if (isElse) "a switch can have only one else" else "else must be the last branch")
                    ok = false
                    continue
                }
                branches.add(Step.Branch(cond, inner))
            }
            return if (ok) branches else null
        }

        parseBranchesRef = ::parseBranches
        val steps = parseBlock(0, 1)
        if (steps.none { it !is Step.Comment } && errors.isEmpty()) errors.add("the script has no steps")
        return Parsed(name, limit, steps, errors, warnings, shell)
    }

    internal val STEP_WORDS = setOf("name", "limit", "touch", "wait", "loop", "run", "key", "type", "open", "close",
        "shell", "photo", "video", "switch", "while", "on", "stop", "break")

    /** A time after `within`: "30s", "30" (seconds) or "30 s" (number and unit apart). */
    private fun readTime(tokens: Tokens, line: Int): Long? {
        val v = tokens.nextWordOnLine(line) ?: return null
        val unit = tokens.peek()?.takeIf {
            it.line == line && it.kind == Kind.WORD && v.all(Char::isDigit) && it.text.lowercase() in setOf("ms", "s", "m", "h", "sec", "min")
        }
        if (unit != null) {
            tokens.next()
            val u = when (unit.text.lowercase()) { "sec" -> "s"; "min" -> "m"; else -> unit.text.lowercase() }
            return parseDuration(v + u, 1000L)
        }
        return parseDuration(v, defaultUnitMs = 1000L)
    }

    /**
     * Reads a condition on [line]: `tap`, `tap in l t r b`, `button KEY`, `color x y RRGGBB
     * [tolerance n]`, and in a while also `1` and `not <condition>`, any of them joined with `and`
     * (`not` goes with the condition right after it). [who] names the step in errors.
     * Returns null after reporting an error.
     */
    private fun parseCondition(
        tokens: Tokens, line: Int, err: (Int, String) -> Unit, who: String,
        allowWhileOnly: Boolean, inSwitch: Boolean = false
    ): Condition? {
        val parts = mutableListOf(parseOneCondition(tokens, line, err, who, allowWhileOnly, inSwitch) ?: return null)
        while (true) {
            val p = tokens.peek() ?: break
            if (p.line != line || p.kind != Kind.WORD || !p.text.equals("and", ignoreCase = true)) break
            tokens.next()
            parts.add(parseOneCondition(tokens, line, err, "and", allowWhileOnly, inSwitch = false) ?: return null)
        }
        return Condition.all(parts)
    }

    private fun parseOneCondition(
        tokens: Tokens, line: Int, err: (Int, String) -> Unit, who: String,
        allowWhileOnly: Boolean, inSwitch: Boolean = false
    ): Condition? {
        fun next(): String? = tokens.nextWordOnLine(line)
        fun int(what: String): Int? {
            val v = next()
            val n = v?.toIntOrNull()
            if (n == null || n < 0) { err(line, if (v == null) "$who needs $what" else "\"$v\" is not $what"); return null }
            return n
        }
        val kind = next()?.lowercase()
        return when (kind) {
            "tap" -> {
                val p = tokens.peek()
                if (p != null && p.line == line && p.kind == Kind.WORD && p.text.equals("in", ignoreCase = true)) {
                    tokens.next()
                    val l = int("a left edge (pixels)") ?: return null
                    val t = int("a top edge (pixels)") ?: return null
                    val r = int("a right edge (pixels)") ?: return null
                    val b = int("a bottom edge (pixels)") ?: return null
                    if (r <= l || b <= t) { err(line, "the area must have right > left and bottom > top"); return null }
                    Condition.TapIn(l, t, r, b)
                } else Condition.Tap
            }
            "button" -> {
                val v = next()
                val key = v?.let { ButtonKey.byName(it) }
                if (key == null) {
                    err(line, if (v == null) "$who button needs VOLUME_UP or VOLUME_DOWN"
                        else "unknown button $v (use VOLUME_UP or VOLUME_DOWN)")
                    return null
                }
                Condition.Button(key.name)
            }
            "color" -> {
                val x = int("an x position (pixels)") ?: return null
                val y = int("a y position (pixels)") ?: return null
                val v = next()
                val hex = v?.removePrefix("0x")?.removePrefix("0X")
                if (hex == null || !Regex("[0-9A-Fa-f]{6}").matches(hex)) {
                    err(line, if (v == null) "$who color needs a color like 33CC66 (red, green, blue in hex)"
                        else "\"$v\" is not a color like 33CC66 (red, green, blue in hex)")
                    return null
                }
                var tolerance = Condition.Color.DEFAULT_TOLERANCE
                val p = tokens.peek()
                if (p != null && p.line == line && p.kind == Kind.WORD && p.text.equals("tolerance", ignoreCase = true)) {
                    tokens.next()
                    val tv = int("a tolerance from 0 to 255") ?: return null
                    if (tv > Condition.Color.MAX_TOLERANCE) { err(line, "the tolerance must be from 0 to 255"); return null }
                    tolerance = tv
                }
                Condition.Color(x, y, hex.toInt(16), tolerance)
            }
            "1", "not" -> {
                if (!allowWhileOnly) { err(line, "1 and not only work in while"); return null }
                if (kind == "1") Condition.Always
                else Condition.Not(parseOneCondition(tokens, line, err, who, allowWhileOnly) ?: return null)
            }
            null -> {
                err(line, if (who == "wait for") "wait for needs tap, button or color (see Help)"
                    else "$who needs a condition: tap, button or color${if (allowWhileOnly) " (or 1, not)" else ""}")
                return null
            }
            else -> {
                err(line, if (who == "wait for") "can't wait for \"$kind\" (use tap, button or color)"
                    else if (inSwitch) "\"$kind\" is not a condition (use tap, button, color or else)"
                    else "\"$kind\" is not a condition (use tap, button or color${if (allowWhileOnly) ", 1 or not" else ""})")
                return null
            }
        }
    }

    /**
     * Reads the phase 6 form `wait for <condition> [max <time>] [else continue|stop]`, still accepted
     * in old files, as a switch: one empty branch, plus `else { stop }` unless "else continue".
     */
    private fun parseWaitFor(tokens: Tokens, line: Int, err: (Int, String) -> Unit): Step.Switch? {
        fun next(): String? = tokens.nextOnLine(line)?.takeIf { it.kind == Kind.WORD }?.text
        val condition = parseCondition(tokens, line, err, "wait for", allowWhileOnly = false) ?: return null
        var maxMs: Long? = null
        var elseContinue = false
        while (true) {
            val p = tokens.peek() ?: break
            if (p.line != line || p.kind != Kind.WORD) break
            when (p.text.lowercase()) {
                "max" -> {
                    tokens.next()
                    val v = next()
                    val ms = v?.let { parseDuration(it, defaultUnitMs = 1000L) }
                    if (ms == null || ms < 1 || ms > Script.MAX_TIME_LIMIT_MS) {
                        err(line, "max needs a time from 1 s to 24 h, e.g. max 30s"); return null
                    }
                    maxMs = ms
                }
                "else" -> {
                    tokens.next()
                    when (next()?.lowercase()) {
                        "continue" -> elseContinue = true
                        "stop" -> elseContinue = false
                        else -> { err(line, "else must be followed by continue or stop"); return null }
                    }
                }
                else -> break
            }
        }
        val branches = mutableListOf(Step.Branch(condition))
        if (!elseContinue) branches.add(Step.Branch(null, mutableListOf(Step.Stop())))
        return Step.Switch(maxMs, branches)
    }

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
        var lineStarted = false // something other than spaces already on this line
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') { line++; i++; lineStarted = false; continue }
            if (c.isWhitespace()) { i++; continue }
            val first = !lineStarted
            lineStarted = true
            when {
                c == '#' -> {
                    val start = i + 1
                    while (i < text.length && text[i] != '\n') i++
                    if (first) out.add(Token(Kind.COMMENT, text.substring(start, i).removePrefix(" ").trimEnd(), line))
                }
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
