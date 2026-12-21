// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.addons

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.edit
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs

object UniversalListEngine {
    private const val TAG = "UniversalListEngine"

    const val PREF_SMART_ENTER_ENABLED = "addons_smart_enter_enabled"
    private const val INDENT_SPACES = "    "
    private const val INDENT_WIDTH = 4
    private const val LINE_WINDOW = 512
    private const val MAX_SELECTION_TRANSFORM = 4096

    // Apps that already auto-continue Markdown lists on Enter (avoid double `- - `)
    private val NATIVE_MARKDOWN_PACKAGES = setOf(
        "md.obsidian",
        "notion.id",
        "com.logseq.app"
    )

    private val CHECKBOX_REGEX = Regex("^([ \\t]*)(- \\[[ xX]\\])([ \\t]+)(.*)$")
    private val BULLET_REGEX = Regex("^([ \\t]*)([-*+•])([ \\t]+)(.*)$")
    private val NUMBER_REGEX = Regex("^([ \\t]*)(\\d+)([.)])([ \\t]+)(.*)$")
    private val INDENT_ONLY_REGEX = Regex("^([ \\t]+)(.*)$")
    private val DOT_SHORTCUT_REGEX = Regex("^([ \\t]*)\\.$")

    enum class ActiveListType {
        NONE, BULLET, NUMBERED
    }

    @JvmStatic
    fun isSmartEnterEnabled(context: Context): Boolean {
        return runCatching {
            context.prefs().getBoolean(PREF_SMART_ENTER_ENABLED, true)
        }.getOrDefault(true)
    }

    @JvmStatic
    fun setSmartEnterEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.prefs().edit { putBoolean(PREF_SMART_ENTER_ENABLED, enabled) }
        }
    }

    @JvmStatic
    fun detectActiveListType(ic: InputConnection?): ActiveListType {
        if (ic == null) return ActiveListType.NONE
        val before = runCatching { ic.getTextBeforeCursor(256, 0)?.toString() }.getOrNull()
            ?: return ActiveListType.NONE
        val lineBefore = before.substringAfterLast('\n', before)
        return when {
            CHECKBOX_REGEX.matches(lineBefore) || BULLET_REGEX.matches(lineBefore) -> ActiveListType.BULLET
            NUMBER_REGEX.matches(lineBefore) -> ActiveListType.NUMBERED
            else -> ActiveListType.NONE
        }
    }

    @JvmStatic
    fun toggleBullet(ic: InputConnection?, useDot: Boolean = false): Boolean {
        if (ic == null) return false
        val marker = if (useDot) "• " else "- "

        if (tryTransformSelectedLines(ic) { lines ->
                val nonEmpty = lines.filter { it.isNotBlank() }
                val allBulleted = nonEmpty.isNotEmpty() && nonEmpty.all {
                    BULLET_REGEX.matches(it) || CHECKBOX_REGEX.matches(it)
                }
                lines.map { line ->
                    if (line.isBlank()) line
                    else if (allBulleted) stripListMarker(line)
                    else applyPrefix(line, marker)
                }
            }) return true

        return transformCurrentLinePrefix(ic) { fullLine, _ ->
            when {
                CHECKBOX_REGEX.matches(fullLine) -> {
                    val m = CHECKBOX_REGEX.matchEntire(fullLine)!!
                    val oldPrefixLen = m.groupValues[1].length + m.groupValues[2].length + m.groupValues[3].length
                    oldPrefixLen to m.groupValues[1]
                }
                BULLET_REGEX.matches(fullLine) -> {
                    val m = BULLET_REGEX.matchEntire(fullLine)!!
                    val indent = m.groupValues[1]
                    val currentBullet = m.groupValues[2]
                    val oldPrefixLen = indent.length + currentBullet.length + m.groupValues[3].length
                    val desiredChar = if (useDot) "•" else "-"
                    // Toggle off if same bullet style; swap style if switching between `-` and `•`
                    if (currentBullet == desiredChar || (!useDot && currentBullet in listOf("-", "*", "+"))) {
                        oldPrefixLen to indent
                    } else {
                        oldPrefixLen to (indent + marker)
                    }
                }
                NUMBER_REGEX.matches(fullLine) -> {
                    val m = NUMBER_REGEX.matchEntire(fullLine)!!
                    val indent = m.groupValues[1]
                    val oldPrefixLen = indent.length + m.groupValues[2].length +
                        m.groupValues[3].length + m.groupValues[4].length
                    oldPrefixLen to (indent + marker)
                }
                else -> {
                    val indent = leadingIndent(fullLine)
                    indent.length to (indent + marker)
                }
            }
        }
    }

    @JvmStatic
    fun toggleNumbered(ic: InputConnection?): Boolean {
        if (ic == null) return false

        if (tryTransformSelectedLines(ic) { lines ->
                val nonEmpty = lines.filter { it.isNotBlank() }
                val allNumbered = nonEmpty.isNotEmpty() && nonEmpty.all { NUMBER_REGEX.matches(it) }
                var counter = 1
                lines.map { line ->
                    if (line.isBlank()) line
                    else if (allNumbered) stripListMarker(line)
                    else applyPrefix(line, "${counter++}. ")
                }
            }) return true

        return transformCurrentLinePrefix(ic) { fullLine, prevText ->
            when {
                NUMBER_REGEX.matches(fullLine) -> {
                    val m = NUMBER_REGEX.matchEntire(fullLine)!!
                    val indent = m.groupValues[1]
                    val oldPrefixLen = indent.length + m.groupValues[2].length +
                        m.groupValues[3].length + m.groupValues[4].length
                    oldPrefixLen to indent
                }
                CHECKBOX_REGEX.matches(fullLine) -> {
                    val m = CHECKBOX_REGEX.matchEntire(fullLine)!!
                    val indent = m.groupValues[1]
                    val oldPrefixLen = indent.length + m.groupValues[2].length + m.groupValues[3].length
                    val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(indent))
                    oldPrefixLen to "$indent$nextNum. "
                }
                BULLET_REGEX.matches(fullLine) -> {
                    val m = BULLET_REGEX.matchEntire(fullLine)!!
                    val indent = m.groupValues[1]
                    val oldPrefixLen = indent.length + m.groupValues[2].length + m.groupValues[3].length
                    val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(indent))
                    oldPrefixLen to "$indent$nextNum. "
                }
                else -> {
                    val indent = leadingIndent(fullLine)
                    val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(indent))
                    indent.length to "$indent$nextNum. "
                }
            }
        }
    }

    @JvmStatic
    fun indent(ic: InputConnection?): Boolean {
        if (ic == null) return false

        if (tryTransformSelectedLines(ic) { lines ->
                lines.map { line -> if (line.isEmpty()) line else INDENT_SPACES + line }
            }) return true

        return transformCurrentLinePrefix(ic) { fullLine, prevText ->
            val numMatch = NUMBER_REGEX.matchEntire(fullLine)
            if (numMatch != null) {
                val oldIndent = numMatch.groupValues[1]
                val delim = numMatch.groupValues[3]
                val oldPrefixLen = oldIndent.length + numMatch.groupValues[2].length +
                    delim.length + numMatch.groupValues[4].length
                val newIndent = INDENT_SPACES + oldIndent
                val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(newIndent))
                oldPrefixLen to "$newIndent$nextNum$delim "
            } else {
                0 to INDENT_SPACES
            }
        }
    }

    @JvmStatic
    fun outdent(ic: InputConnection?): Boolean {
        if (ic == null) return false

        if (tryTransformSelectedLines(ic) { lines ->
                lines.map { line -> removeOneIndentLevel(line) }
            }) return true

        return transformCurrentLinePrefix(ic) { fullLine, prevText ->
            val removed = countRemovableIndentChars(fullLine)
            if (removed == 0) return@transformCurrentLinePrefix null

            val numMatch = NUMBER_REGEX.matchEntire(fullLine)
            if (numMatch != null) {
                val oldIndent = numMatch.groupValues[1]
                val delim = numMatch.groupValues[3]
                val oldPrefixLen = oldIndent.length + numMatch.groupValues[2].length +
                    delim.length + numMatch.groupValues[4].length
                val newIndent = oldIndent.substring(removed)
                val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(newIndent))
                oldPrefixLen to "$newIndent$nextNum$delim "
            } else {
                removed to ""
            }
        }
    }

    /**
     * Handles Enter press when Smart Enter is enabled.
     * Returns true if consumed, false to let HeliBoard perform normal Enter.
     */
    @JvmStatic
    fun handleSmartEnter(context: Context, ic: InputConnection?, editorInfo: EditorInfo?): Boolean {
        if (ic == null || editorInfo == null) return false
        if (!isSmartEnterEnabled(context)) return false
        if (editorInfo.packageName in NATIVE_MARKDOWN_PACKAGES) return false

        val inputType = editorInfo.inputType
        if (InputTypeUtils.isPasswordInputType(inputType)) return false
        if ((inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0) return false

        // Respect messenger "Send by Enter" / Search / Done actions
        val action = editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            return false
        }

        // If user has an active selection, let normal Enter replace it
        val selected = runCatching { ic.getSelectedText(0) }.getOrNull()
        if (!selected.isNullOrEmpty()) return false

        val before = runCatching { ic.getTextBeforeCursor(LINE_WINDOW, 0)?.toString() }.getOrNull()
            ?: return false
        if (before.length >= LINE_WINDOW && !before.contains('\n')) return false

        val lastNl = before.lastIndexOf('\n')
        val prevText = if (lastNl >= 0) before.substring(0, lastNl) else ""
        val lineBefore = if (lastNl >= 0) before.substring(lastNl + 1) else before

        val after = runCatching { ic.getTextAfterCursor(64, 0)?.toString() }.getOrNull().orEmpty()
        val lineAfter = after.substringBefore('\n')
        val isAtEmptyLineEnd = lineAfter.isEmpty()

        // 1. Checkbox item
        CHECKBOX_REGEX.matchEntire(lineBefore)?.let { m ->
            val indent = m.groupValues[1]
            val content = m.groupValues[4]
            return applyListEnter(ic, lineBefore, indent, "- [ ] ", content.isEmpty() && isAtEmptyLineEnd) { newIndent ->
                "$newIndent- [ ] "
            }
        }

        // 2. Bullet item (`- `, `• `, `* `, `+ `)
        BULLET_REGEX.matchEntire(lineBefore)?.let { m ->
            val indent = m.groupValues[1]
            val bullet = m.groupValues[2]
            val content = m.groupValues[4]
            return applyListEnter(ic, lineBefore, indent, "$bullet ", content.isEmpty() && isAtEmptyLineEnd) { newIndent ->
                "$newIndent$bullet "
            }
        }

        // 3. Numbered item (`1. `, `2) `)
        NUMBER_REGEX.matchEntire(lineBefore)?.let { m ->
            val indent = m.groupValues[1]
            val num = m.groupValues[2].toIntOrNull() ?: 1
            val delim = m.groupValues[3]
            val content = m.groupValues[5]
            return applyListEnter(ic, lineBefore, indent, "${num + 1}$delim ", content.isEmpty() && isAtEmptyLineEnd) { newIndent ->
                val nextNum = nextNumberFromPreviousLines(prevText, indentWidth(newIndent))
                "$newIndent$nextNum$delim "
            }
        }

        // 4. Quick-indent shortcut: bare `.` + Enter -> indents next line by 4 spaces
        DOT_SHORTCUT_REGEX.matchEntire(lineBefore)?.let { m ->
            if (isAtEmptyLineEnd) {
                val indent = m.groupValues[1]
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    ic.deleteSurroundingText(1, 0) // remove the `.`
                    ic.commitText("\n$indent$INDENT_SPACES", 1)
                } finally {
                    ic.endBatchEdit()
                }
                return true
            }
        }

        // 5. Plain indented block (4+ spaces or tab)
        INDENT_ONLY_REGEX.matchEntire(lineBefore)?.let { m ->
            val indent = m.groupValues[1]
            val content = m.groupValues[2]
            if (indentWidth(indent) >= INDENT_WIDTH) {
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    if (content.isEmpty() && isAtEmptyLineEnd) {
                        // Empty indented line -> step back 1 indent level (4 spaces)
                        val removed = countRemovableIndentChars(indent)
                        ic.deleteSurroundingText(removed, 0)
                    } else {
                        ic.commitText("\n$indent", 1)
                    }
                } finally {
                    ic.endBatchEdit()
                }
                return true
            }
        }

        return false
    }

    private fun applyListEnter(
        ic: InputConnection,
        lineBefore: String,
        indent: String,
        nextMarker: String,
        isEmptyItem: Boolean,
        outdentedLineBuilder: (String) -> String
    ): Boolean {
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            if (isEmptyItem) {
                val removed = countRemovableIndentChars(indent)
                if (removed > 0) {
                    val newIndent = indent.substring(removed)
                    ic.deleteSurroundingText(lineBefore.length, 0)
                    ic.commitText(outdentedLineBuilder(newIndent), 1)
                } else {
                    // Root empty list item -> exit list cleanly
                    ic.deleteSurroundingText(lineBefore.length, 0)
                }
            } else {
                ic.commitText("\n$indent$nextMarker", 1)
            }
        } finally {
            ic.endBatchEdit()
        }
        return true
    }

    private fun tryTransformSelectedLines(
        ic: InputConnection,
        transform: (List<String>) -> List<String>
    ): Boolean {
        val selected = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
        if (selected.isNullOrEmpty() || !selected.contains('\n')) return false
        if (selected.length > MAX_SELECTION_TRANSFORM) return false

        val lines = selected.split("\n")
        val updated = transform(lines).joinToString("\n")
        if (updated == selected) return true

        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            ic.commitText(updated, 1)
        } finally {
            ic.endBatchEdit()
        }
        return true
    }

    /**
     * Replaces only the prefix of the current line (0..oldPrefixLen) with newPrefix,
     * keeping cursor offset relative to the line content and never relying on setSelection.
     */
    private fun transformCurrentLinePrefix(
        ic: InputConnection,
        compute: (fullLine: String, prevText: String) -> Pair<Int, String>?
    ): Boolean {
        return try {
            val before = ic.getTextBeforeCursor(LINE_WINDOW, 0)?.toString() ?: ""
            if (before.length >= LINE_WINDOW && !before.contains('\n')) return false
            val after = ic.getTextAfterCursor(LINE_WINDOW, 0)?.toString() ?: ""

            val lastNl = before.lastIndexOf('\n')
            val prevText = if (lastNl >= 0) before.substring(0, lastNl) else ""
            val lineBefore = if (lastNl >= 0) before.substring(lastNl + 1) else before
            val lineAfter = after.substringBefore('\n')
            val fullLine = lineBefore + lineAfter

            val result = compute(fullLine, prevText) ?: return false
            val (oldPrefixLen, newPrefix) = result
            val safeOldLen = oldPrefixLen.coerceIn(0, fullLine.length)

            ic.beginBatchEdit()
            try {
                ic.finishComposingText()
                if (lineBefore.length >= safeOldLen) {
                    val newLineBefore = newPrefix + lineBefore.substring(safeOldLen)
                    ic.deleteSurroundingText(lineBefore.length, 0)
                    ic.commitText(newLineBefore, 1)
                } else {
                    val charsAfterInPrefix = safeOldLen - lineBefore.length
                    ic.deleteSurroundingText(lineBefore.length, charsAfterInPrefix)
                    ic.commitText(newPrefix, 1)
                }
            } finally {
                ic.endBatchEdit()
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "transformCurrentLinePrefix failed", t)
            false
        }
    }

    private fun leadingIndent(line: String): String {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        return line.substring(0, i)
    }

    private fun indentWidth(indent: String): Int {
        var width = 0
        for (ch in indent) {
            width += if (ch == '\t') INDENT_WIDTH else 1
        }
        return width
    }

    private fun countRemovableIndentChars(line: String): Int {
        if (line.isEmpty()) return 0
        if (line[0] == '\t') return 1
        var spaces = 0
        while (spaces < INDENT_WIDTH && spaces < line.length && line[spaces] == ' ') {
            spaces++
        }
        return spaces
    }

    private fun removeOneIndentLevel(line: String): String {
        val removed = countRemovableIndentChars(line)
        return if (removed > 0) line.substring(removed) else line
    }

    private fun stripListMarker(line: String): String {
        CHECKBOX_REGEX.matchEntire(line)?.let { return it.groupValues[1] + it.groupValues[4] }
        BULLET_REGEX.matchEntire(line)?.let { return it.groupValues[1] + it.groupValues[4] }
        NUMBER_REGEX.matchEntire(line)?.let { return it.groupValues[1] + it.groupValues[5] }
        return line
    }

    private fun applyPrefix(line: String, marker: String): String {
        val stripped = stripListMarker(line)
        val indent = leadingIndent(stripped)
        return indent + marker + stripped.substring(indent.length)
    }

    private fun nextNumberFromPreviousLines(prevText: String, targetIndentWidth: Int): Int {
        if (prevText.isEmpty()) return 1
        val lines = prevText.split("\n")
        for (i in lines.lastIndex downTo 0) {
            val line = lines[i]
            if (line.isBlank()) continue
            val w = indentWidth(leadingIndent(line))
            if (w > targetIndentWidth) {
                // Child item belonging to an earlier parent — keep scanning upward
                continue
            }
            if (w < targetIndentWidth) {
                // Reached a shallower parent level -> start fresh at 1
                return 1
            }
            val numMatch = NUMBER_REGEX.matchEntire(line)
            if (numMatch != null) {
                return (numMatch.groupValues[2].toIntOrNull() ?: 0) + 1
            }
            return 1
        }
        return 1
    }
}
