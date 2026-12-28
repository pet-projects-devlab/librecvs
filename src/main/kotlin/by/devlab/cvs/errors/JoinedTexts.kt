package by.devlab.cvs.errors

/** Texts put into one line: only the last one keeps the period it ends with, so no `.;` or `..` appears. */
object JoinedTexts {

    /** [texts] separated by `; `. */
    fun join(texts: List<String>): String =
        texts.mapIndexed { index, text -> if (index < texts.lastIndex) withoutPeriod(text) else text }.joinToString("; ")

    /** [text] as it stands before a separator or a sentence of the plugin. */
    fun withoutPeriod(text: String): String = text.trimEnd('.', ' ')
}
