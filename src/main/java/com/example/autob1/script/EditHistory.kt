package com.example.autob1.script

/**
 * Undo / redo for the text script editor (pure Kotlin, unit-tested). Typing is grouped: a new
 * step starts after a pause of [GROUP_MS], at a new line, or when [record] is forced (a button
 * edit). At most [MAX] steps are kept.
 */
class EditHistory(initial: Snapshot) {

    data class Snapshot(val text: String, val selStart: Int, val selEnd: Int)

    private val undo = ArrayDeque<Snapshot>().apply { add(initial) }
    private val redo = ArrayDeque<Snapshot>()
    /** When the last typing was recorded; null after a forced step, an undo or a redo. */
    private var lastMs: Long? = null

    /** The state now (the last one recorded). */
    val current: Snapshot get() = undo.last()

    val canUndo get() = undo.size > 1
    val canRedo get() = redo.isNotEmpty()

    /** Records the text after a change. [force]: always its own step (e.g. a button edit). */
    fun record(s: Snapshot, nowMs: Long, force: Boolean = false) {
        if (s.text == current.text) { undo[undo.lastIndex] = s; return }
        val prev = current.text
        val newLine = s.text.length > prev.length && s.text.count { it == '\n' } > prev.count { it == '\n' }
        val group = !force && !newLine && undo.size > 1 && lastMs?.let { nowMs - it < GROUP_MS } == true
        if (group) undo[undo.lastIndex] = s else {
            undo.addLast(s)
            while (undo.size > MAX) undo.removeFirst()
        }
        lastMs = if (force) null else nowMs
        redo.clear()
    }

    /** Goes back one step; returns the state to show, or null when there is nothing to undo. */
    fun undo(): Snapshot? {
        if (!canUndo) return null
        redo.addLast(undo.removeLast())
        lastMs = null
        return current
    }

    fun redo(): Snapshot? {
        val s = redo.removeLastOrNull() ?: return null
        undo.addLast(s)
        lastMs = null
        return s
    }

    companion object {
        const val GROUP_MS = 1000L
        const val MAX = 100
    }
}
