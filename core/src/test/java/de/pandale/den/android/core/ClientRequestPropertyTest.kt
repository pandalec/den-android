package de.pandale.den.android.core

import java.util.Base64
import kotlin.random.Random
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientRequestPropertyTest {
    @Test
    fun encodedRequestsRoundtrip() {
        repeat(200) { index ->
            val session = "workspace-one:tab-$index"
            val requests = listOf(
                ClientRequest.OpenWorkspace(
                    "workspace-one",
                    listOf("workspace-one", session),
                    if (index % 2 == 0) null else "ssh-newworkspace-1",
                ),
                ClientRequest.EnsureTab("workspace-one", session),
                ClientRequest.FocusTab(session),
                ClientRequest.Close("workspace-one"),
                ClientRequest.Status(session, "busy"),
                ClientRequest.Clipboard(
                    "image/png",
                    Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, index.toByte())),
                ),
                ClientRequest.OpenUrl("https://example.com/$index"),
                ClientRequest.Notify(session, "hello"),
            )

            for (request in requests) {
                assertEquals(
                    request,
                    ClientRequestParser.parse(ClientRequestParser.encode(request).toString()),
                )
            }
        }
    }

    @Test
    fun randomTruncationsFailClosed() {
        val random = Random(0xc0ffeeL)
        val valid = ClientRequestParser.encode(
            ClientRequest.Close("workspace-one"),
        ).toString()

        repeat(250) {
            val input = valid.substring(0, random.nextInt(valid.length))
            assertThrows(SerializationException::class.java) {
                ClientRequestParser.parse(input)
            }
        }
    }

    @Test
    fun arbitraryBase64IsAcceptedOnlyWhenStrictlyValid() {
        val random = Random(0xba5e64L)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=!_- \n"
        repeat(500) {
            val data = buildString {
                repeat(random.nextInt(0, 129)) {
                    append(alphabet[random.nextInt(alphabet.length)])
                }
            }
            val root = buildJsonObject {
                put("op", "clipboard")
                put("mime", "image/png")
                put("data", data)
            }

            try {
                val request = ClientRequestParser.parse(root) as ClientRequest.Clipboard
                assertEquals(data, request.data)
                assertTrue(ClientRequestParser.decodeImageData(data).isNotEmpty())
            } catch (_: SerializationException) {
            }
        }
    }

    @Test
    fun oversizedInputsAreBoundedOrRejected() {
        assertEquals(
            ClientRequestParser.MAX_STATUS_CHARS,
            ClientRequestParser.cleanStatus("x".repeat(10_000)).length,
        )
        assertEquals(
            ClientRequestParser.MAX_NOTIFICATION_CHARS,
            ClientRequestParser.cleanNotification("x".repeat(10_000)).length,
        )
        val oversized = "A".repeat((ClientRequestParser.MAX_IMAGE_BYTES / 3 + 1) * 4)
        assertThrows(SerializationException::class.java) {
            ClientRequestParser.decodeImageData(oversized)
        }
    }
}
