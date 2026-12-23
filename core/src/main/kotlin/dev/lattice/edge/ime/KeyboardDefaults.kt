package dev.lattice.edge.ime

/** The languages the Translate screen offers by default (artboard 3). */
val DEFAULT_LANGUAGES: List<String> =
    listOf("English", "Spanish", "French", "German", "Italian", "Portuguese", "Japanese")

/** The Translate instruction, as drawn (artboard 3). */
const val DEFAULT_TRANSLATE_INSTRUCTION: String =
    "Translate the text into {language}. Keep names, numbers and formatting."

/** The keyboard-only prompt's system prompt for the 12-key macro pad (artboard 4). */
const val DEFAULT_PROMPT_SYSTEM: String =
    "You are a writing helper inside a 12-key macro pad. Answer in plain text, briefly. Do not add greetings or sign-offs."
