package com.deepassist.agent

/** What the agent is doing, in a few words for whoever is watching the screen ([AgentOverlay]). */
object StepCaption {

    const val START = "Telefonu kullanıyorum"

    /** null for actions that say nothing new (asking, finishing). */
    fun of(action: String, target: String = "", direction: ScrollDirection = ScrollDirection.DOWN): String? {
        val name = short(target)
        return when (action) {
            "open_app" -> if (name.isEmpty()) "Uygulamayı açıyorum" else "$name uygulamasını açıyorum"
            "tap" -> if (name.isEmpty()) "Dokunuyorum" else "“$name” öğesine dokunuyorum"
            "type" -> "Yazıyorum"
            "submit" -> "Klavyeden onaylıyorum"
            "scroll" -> direction.spoken.replaceFirstChar { it.uppercase() } + " kaydırıyorum"
            "slide" -> if (name.isEmpty()) "Ayarlıyorum" else "“$name” ayarını değiştiriyorum"
            "back" -> "Geri dönüyorum"
            "home" -> "Ana ekrana dönüyorum"
            "notifications" -> "Bildirimleri açıyorum"
            "look" -> "Ekrana bakıyorum"
            "wait" -> "Bekliyorum"
            else -> null
        }
    }

    /** A row's label can hold everything written in it; its first part is its name. */
    private fun short(label: String): String {
        val name = label.substringBefore(" – ").trim()
        return if (name.length <= MAX_NAME) name else name.take(MAX_NAME).trimEnd() + "…"
    }

    private const val MAX_NAME = 32
}
