package ai.salamander.app.core

import ai.salamander.app.R

/** What the recognizer says about one language's speech model. */
enum class ModelState(private val labelId: Int) {
    INSTALLED(R.string.model_installed),
    DOWNLOADING(R.string.model_downloading),
    DOWNLOADABLE(R.string.model_downloadable),
    NOT_OFFERED(R.string.model_not_offered),
    CHECK_FAILED(R.string.model_check_failed),
    ;

    val label: String get() = Words.of(labelId)
}

/** The speech models the test wants: the state of each, and which still have to be downloaded. */
object Models {
    val WANTED = listOf("ko-KR", "en-US")

    private val NAMES = mapOf("ko-KR" to R.string.language_korean, "en-US" to R.string.language_english)

    fun states(
        installed: List<String>,
        pending: List<String>,
        supported: List<String>,
        wanted: List<String> = WANTED,
    ): Map<String, ModelState> {
        fun List<String>.has(tag: String) = any { normalize(it) == normalize(tag) }
        return wanted.associateWith { tag ->
            when {
                installed.has(tag) -> ModelState.INSTALLED
                pending.has(tag) -> ModelState.DOWNLOADING
                supported.has(tag) -> ModelState.DOWNLOADABLE
                else -> ModelState.NOT_OFFERED
            }
        }
    }

    fun failed(wanted: List<String> = WANTED): Map<String, ModelState> = wanted.associateWith { ModelState.CHECK_FAILED }

    /** The languages to ask for, those not yet being fetched first: one whose download never answers must not keep the others waiting. */
    fun toRequest(states: Map<String, ModelState>): List<String> =
        listOf(ModelState.DOWNLOADABLE, ModelState.DOWNLOADING).flatMap { wanted -> states.filterValues { it == wanted }.keys }

    /** For the log: one `tag label` pair for each language, comma separated. */
    fun logLine(states: Map<String, ModelState>): String = states.entries.joinToString { "${it.key} ${it.value.label}" }

    /** For the screen: one language to a line, by its name. */
    fun screenText(states: Map<String, ModelState>): String =
        states.entries.joinToString("\n") { "${NAMES[it.key]?.let(Words::of) ?: it.key}: ${it.value.label}" }

    private fun normalize(tag: String) = tag.replace('_', '-').lowercase()
}
