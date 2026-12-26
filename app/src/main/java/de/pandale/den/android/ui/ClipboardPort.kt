package de.pandale.den.android.ui

sealed interface ClipboardContent {
    data class Text(val text: String) : ClipboardContent
    data class Image(val mime: String, val data: String) : ClipboardContent
}

interface ClipboardPort {
    fun read(): ClipboardContent?
    fun hasImage(): Boolean
    fun copyText(text: String)
    fun copyImage(mime: String, data: String)

    companion object {
        val NO_OP: ClipboardPort = object : ClipboardPort {
            override fun read(): ClipboardContent? = null
            override fun hasImage(): Boolean = false
            override fun copyText(text: String) = Unit
            override fun copyImage(mime: String, data: String) = Unit
        }
    }
}
