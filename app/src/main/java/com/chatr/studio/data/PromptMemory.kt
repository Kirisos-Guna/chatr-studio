package com.chatr.studio.data

/**
 * Smart Prompt Memory.
 * Sends brand-new standalone scenes verbatim so prompts are never polluted,
 * but merges contextual follow-ups ("make it night", "same character in red dress")
 * with the previous scene's prompt so visual context survives session/IP resets.
 */
object PromptMemory {

    private val strongCues = listOf(
        "make it", "make her", "make him", "make the", "make them",
        "change", "same ", "again", "another one", "keep the", "keep her", "keep him",
        "add ", "remove ", "without ", "but make", "instead", "now make", "now turn", "now put",
        "turn it", "turn her", "turn him", "turn the", "give her", "give him",
        "different ", "zoom in", "zoom out", "redo", "retouch",
        "make background", "change background", "change outfit", "change dress",
        "change hair", "change color", "change colour", "same character", "same girl",
        "same guy", "same style", "same pose", "like before"
    )

    private val ambientCues = listOf(
        "at night", "in night", "brighter", "darker", "more vibrant", "less ", "more "
    )

    private val referenceWords = setOf(
        "it", "its", "this", "that", "her", "his", "him", "them", "their",
        "background", "outfit", "dress", "hair", "color", "colour", "pose",
        "lighting", "style", "scene", "look", "outfits", "expression"
    )

    fun buildSentPrompt(
        prompt: String,
        priorMessages: List<ChatMessage>,
        memoryEnabled: Boolean
    ): Pair<String, Boolean> {
        val cleanPrompt = prompt.trim()
        if (!memoryEnabled || cleanPrompt.isEmpty()) return cleanPrompt to false

        val priorAssistant = priorMessages
            .filter { it.role == "assistant" && it.sentPrompt.isNotBlank() && it.status != MsgStatus.CANCELLED }
            .sortedBy { it.createdAt }
            .lastOrNull()

        if (priorAssistant == null) return cleanPrompt to false

        val lower = cleanPrompt.lowercase().trimEnd('.', '!', '?')
        val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
        val wordCount = words.size

        val hasStrongCue = strongCues.any { cue ->
            lower.startsWith(cue.trimStart()) || lower.contains(" $cue")
        }
        val hasAmbientShortCue = wordCount <= 8 && ambientCues.any { cue -> lower.contains(cue) }
        val tokens = lower.split(Regex("[\\s,.;!?]+"))
        val hasPronounRef = wordCount <= 10 && tokens.any { it in referenceWords }
        val veryShortFragment = wordCount <= 3

        val isFollowUp = hasStrongCue || hasAmbientShortCue || hasPronounRef || veryShortFragment
        if (!isFollowUp) return cleanPrompt to false

        val base = priorAssistant.sentPrompt.trim().trimEnd('.', ',', ';')
        if (base.isEmpty()) return cleanPrompt to false

        // Avoid doubling an identical prompt.
        if (base.equals(cleanPrompt.trimEnd('.', ' '), ignoreCase = true)) return cleanPrompt to false

        val merged = if (wordCount <= 6 && !hasStrongCue) {
            // Short fragment like "at the beach" or "red dress": append as scene modifier.
            "$base, $lower"
        } else {
            "$base. $cleanPrompt"
        }
        return merged.take(3500) to true
    }
}
