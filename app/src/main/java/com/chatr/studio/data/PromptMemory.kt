package com.chatr.studio.data

/**
 * Smart Prompt Memory & Edit-Follow-Up detection.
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

    private val editPrefixes = listOf(
        "change", "edit", "make it", "make the", "make her", "make him", "make them",
        "replace", "put ", "add ", "remove ", "take out", "turn it", "turn her", "turn him",
        "turn the", "swap", "adjust", "give her", "give him", "now make", "now turn", "now put",
        "keep ", "make background", "make her look", "make him look", "change background"
    )

    private val editDomainWords = setOf(
        "background", "backgrounds", "outfit", "dress", "hair", "color", "colour", "skin",
        "face", "smile", "eyes", "lips", "lighting", "pose", "angle", "style", "filter",
        "brightness", "contrast", "sharp", "sharper", "blurry", "clothes", "shirt", "pants",
        "skirt", "top", "jacket", "suit", "saree", "shoes", "hat", "glasses", "makeup",
        "expression", "night", "daylight", "sunset", "sunrise", "bright", "brighter", "darker"
    )

    private val newScenePrefixes = listOf(
        "generate ", "create ", "draw ", "paint ", "make an image", "make a photo", "make a picture",
        "a photo of", "an image of", "a picture of", "an illustration of", "illustration of",
        "photo of", "image of", "cinematic ", "epic ", "ultra realistic photo", "realistic photo of",
        "portrait of", "a portrait of"
    )

    /**
     * Pure text-to-image follow-up detection (used when no reference image chain applies).
     */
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
        if (base.equals(cleanPrompt.trimEnd('.', ' '), ignoreCase = true)) return cleanPrompt to false

        val merged = if (wordCount <= 6 && !hasStrongCue) "$base, $lower" else "$base. $cleanPrompt"
        return merged.take(3500) to true
    }

    /**
     * Detects whether a text prompt without newly attached files is a modification request
     * that should edit the latest image in the thread (image_edit chain) rather than create
     * a brand-new txt2img scene.
     */
    fun isFollowUpEdit(prompt: String): Boolean {
        val clean = prompt.trim().lowercase().trimEnd('.', '!', '?', ',')
        if (clean.isEmpty()) return false

        // Explicit new-image requests never auto-chain into editing the last image.
        if (newScenePrefixes.any { clean.startsWith(it) }) return false

        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        val wordCount = words.size

        // Explicit edit verbs / instruction prefixes are always follow-up edits (up to generous length).
        if (editPrefixes.any { cue -> clean.startsWith(cue) || clean.contains(" $cue") }) {
            return wordCount <= 80
        }

        val tokens = clean.split(Regex("[\\s,.;!?-]+")).filter { it.isNotEmpty() }
        val domainHits = tokens.count { it in editDomainWords }

        // Short modifier like "red dress", "blonde hair", "blue background", "warmer lighting"
        if (wordCount <= 8 && domainHits >= 1) return true

        // Prepositional modifier like "at night", "in a beach setting" (short, no new subject article at start)
        val startsWithArticle = clean.startsWith("a ") || clean.startsWith("an ")
        if (!startsWithArticle && wordCount <= 4 && !clean.startsWith("the ")) return true

        // Short non-article phrase like "the background darker", "the sky brighter"
        if (clean.startsWith("the ") && wordCount <= 6 && domainHits >= 1) return true

        return false
    }
}
