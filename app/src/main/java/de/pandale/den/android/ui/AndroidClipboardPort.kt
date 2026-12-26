package de.pandale.den.android.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.util.Base64
import androidx.core.content.FileProvider
import de.pandale.den.android.core.ClientRequestParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

class AndroidClipboardPort(context: Context) : ClipboardPort {
    private val context = context.applicationContext
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    override fun read(): ClipboardContent? {
        val clip = clipboard.primaryClip
        if (clip == null || clip.itemCount == 0) {
            return null
        }
        val item = clip.getItemAt(0)
        val uri = item.uri
        if (uri != null) {
            val mime = clip.description.getMimeType(0) ?: context.contentResolver.getType(uri)
            if (mime != null && ClientRequestParser.isImageType(mime)) {
                val bytes = context.contentResolver.openInputStream(uri)?.use(::readBounded)
                    ?: throw IllegalStateException("Could not open clipboard image")
                return ClipboardContent.Image(
                    mime,
                    Base64.encodeToString(bytes, Base64.NO_WRAP),
                )
            }
        }
        val text = item.coerceToText(context)?.toString()
        return if (text.isNullOrEmpty()) null else ClipboardContent.Text(text)
    }

    override fun hasImage(): Boolean {
        val clip = clipboard.primaryClip
        if (clip == null || clip.itemCount == 0) {
            return false
        }
        val description = clip.description
        if (description != null) {
            for (index in 0 until description.mimeTypeCount) {
                val mime = description.getMimeType(index)
                if (mime != null && ClientRequestParser.isImageType(mime)) {
                    return true
                }
            }
        }
        val uri = clip.getItemAt(0).uri ?: return false
        val mime = context.contentResolver.getType(uri) ?: return false
        return ClientRequestParser.isImageType(mime)
    }

    override fun copyText(text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText("Den text", text))
    }

    override fun copyImage(mime: String, data: String) {
        require(ClientRequestParser.isImageType(mime)) { "Unsupported clipboard image type" }
        val bytes = ClientRequestParser.decodeImageData(data)
        val directory = File(context.cacheDir, "clipboard")
        check(directory.isDirectory || directory.mkdirs()) { "Could not create clipboard directory" }
        val extension = mime.substringAfter('/').substringBefore('+')
        val file = File(directory, "image-${UUID.randomUUID()}.$extension")
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.clipboard", file)
        val clip = ClipData(
            ClipDescription("Den image", arrayOf(mime)),
            ClipData.Item(uri),
        )
        clipboard.setPrimaryClip(clip)
        directory.listFiles()?.forEach { old ->
            if (old != file) {
                old.delete()
            }
        }
    }

    private fun readBounded(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) {
                break
            }
            if (output.size() + count > ClientRequestParser.MAX_IMAGE_BYTES) {
                throw IllegalStateException("Clipboard image is too large")
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
