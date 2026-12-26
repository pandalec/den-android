package de.pandale.den.android.core

import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientRequestTest {
    private val json = Json { }

    private fun obj(vararg fields: Pair<String, JsonElement>): JsonObject {
        return JsonObject(linkedMapOf(*fields))
    }

    private fun str(value: String): JsonPrimitive {
        return JsonPrimitive(value)
    }

    private fun reject(text: String) {
        assertThrows("input: $text", SerializationException::class.java) {
            ClientRequestParser.parse(text)
        }
    }

    private fun reject(root: JsonObject) {
        assertThrows(SerializationException::class.java) {
            ClientRequestParser.parse(root)
        }
    }

    private fun clipboard(mime: String, data: String): JsonObject {
        return obj("op" to str("clipboard"), "mime" to str(mime), "data" to str(data))
    }

    @Test
    fun openWorkspaceParsesWithoutFrom() {
        val request = ClientRequestParser.parse(
            """{"op":"open-workspace","workspace":"abcd1234-den","members":["abcd1234-den:nvim"]}""",
        )
        assertEquals(
            ClientRequest.OpenWorkspace("abcd1234-den", listOf("abcd1234-den:nvim"), null),
            request,
        )
    }

    @Test
    fun openWorkspaceParsesWithFrom() {
        val request = ClientRequestParser.parse(
            """{"op":"open-workspace","workspace":"abcd1234-den","members":["abcd1234-den:nvim"],"from":"ssh-desktop"}""",
        )
        assertEquals(
            ClientRequest.OpenWorkspace("abcd1234-den", listOf("abcd1234-den:nvim"), "ssh-desktop"),
            request,
        )
    }

    @Test
    fun openWorkspaceTreatsNullFromAsAbsent() {
        val request = ClientRequestParser.parse(
            """{"op":"open-workspace","workspace":"w","members":["w"],"from":null}""",
        )
        assertEquals(ClientRequest.OpenWorkspace("w", listOf("w"), null), request)
    }

    @Test
    fun openWorkspaceRoundTripsAndOmitsAbsentFrom() {
        val without = ClientRequest.OpenWorkspace("w", listOf("w", "w:t"), null)
        val encodedWithout = ClientRequestParser.encode(without)
        assertFalse(encodedWithout.containsKey("from"))
        assertEquals(
            json.parseToJsonElement("""{"op":"open-workspace","workspace":"w","members":["w","w:t"]}"""),
            encodedWithout,
        )
        assertEquals(without, ClientRequestParser.parse(encodedWithout))

        val with = ClientRequest.OpenWorkspace("w", listOf("w:t"), "ssh-desktop")
        val encodedWith = ClientRequestParser.encode(with)
        assertEquals("ssh-desktop", (encodedWith["from"] as JsonPrimitive).content)
        assertEquals(with, ClientRequestParser.parse(encodedWith))
    }

    @Test
    fun ensureTabParsesAndRoundTrips() {
        val request = ClientRequestParser.parse("""{"op":"ensure-tab","workspace":"w","session":"w:t"}""")
        assertEquals(ClientRequest.EnsureTab("w", "w:t"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun ensureTabAcceptsSessionNamedAsWorkspace() {
        val request = ClientRequestParser.parse("""{"op":"ensure-tab","workspace":"w","session":"w"}""")
        assertEquals(ClientRequest.EnsureTab("w", "w"), request)
    }

    @Test
    fun focusTabParsesAndRoundTrips() {
        val request = ClientRequestParser.parse("""{"op":"focus-tab","session":"w:t"}""")
        assertEquals(ClientRequest.FocusTab("w:t"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun closeParsesAndRoundTrips() {
        val request = ClientRequestParser.parse("""{"op":"close","workspace":"w"}""")
        assertEquals(ClientRequest.Close("w"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun statusParsesAndRoundTrips() {
        val request = ClientRequestParser.parse(
            """{"op":"status","session":"w:t","status":"building"}""",
        )
        assertEquals(ClientRequest.Status("w:t", "building"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun clipboardParsesAndRoundTrips() {
        val request = ClientRequestParser.parse(
            """{"op":"clipboard","mime":"image/png","data":"iVBORw0KGgo="}""",
        )
        assertEquals(ClientRequest.Clipboard("image/png", "iVBORw0KGgo="), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
        val bytes = ClientRequestParser.decodeImageData("iVBORw0KGgo=")
        assertEquals(8, bytes.size)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals(0x50.toByte(), bytes[1])
        assertEquals(0x4e.toByte(), bytes[2])
        assertEquals(0x47.toByte(), bytes[3])
        assertEquals(0x0d.toByte(), bytes[4])
        assertEquals(0x0a.toByte(), bytes[5])
        assertEquals(0x1a.toByte(), bytes[6])
        assertEquals(0x0a.toByte(), bytes[7])
    }

    @Test
    fun notifyParsesAndRoundTrips() {
        val request = ClientRequestParser.parse(
            """{"op":"notify","session":"w:t","body":"build failed"}""",
        )
        assertEquals(ClientRequest.Notify("w:t", "build failed"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun openUrlParsesAndRoundTrips() {
        val request = ClientRequestParser.parse(
            """{"op":"open-url","url":"https://github.com/pandalec/den"}""",
        )
        assertEquals(ClientRequest.OpenUrl("https://github.com/pandalec/den"), request)
        assertEquals(request, ClientRequestParser.parse(ClientRequestParser.encode(request)))
    }

    @Test
    fun openUrlRejectsInvalidUrls() {
        reject("""{"op":"open-url","url":"javascript:alert(1)"}""")
        reject("""{"op":"open-url","url":"file:///etc/passwd"}""")
        reject("""{"op":"open-url","url":"ftp://example.com/x"}""")
        reject("""{"op":"open-url","url":"github.com/pandalec/den"}""")
        reject("""{"op":"open-url","url":""}""")
        reject("""{"op":"open-url","url":"https://example.com/${"a".repeat(2029)}"}""")
        reject("""{"op":"open-url"}""")
        reject("""{"op":"open-url","url":42}""")
        reject(obj("op" to str("open-url"), "url" to str("https://example.com/" + '\u0007' + "bell")))
    }

    @Test
    fun openUrlValidatorMatchesTheDenRule() {
        assertTrue(OpenUrlValidator.isValid("http://example.com"))
        assertTrue(OpenUrlValidator.isValid("https://example.com/path?q=1"))
        assertTrue(OpenUrlValidator.isValid("HTTPS://EXAMPLE.COM"))
        assertTrue(OpenUrlValidator.isValid("mailto:panda@example.com"))
        assertTrue(OpenUrlValidator.isValid("https://example.com/${"a".repeat(2028)}"))
        assertFalse(OpenUrlValidator.isValid(" https://example.com"))
        assertFalse(OpenUrlValidator.isValid("http://example.com\n"))
        assertFalse(OpenUrlValidator.isValid("vscode://file/x"))
        assertFalse(OpenUrlValidator.isValid("https://example.com/${"a".repeat(2029)}"))
        assertFalse(OpenUrlValidator.isValid("example.com"))
    }

    @Test
    fun encodeProducesDenWireShapeForEveryOp() {
        val cases = listOf(
            ClientRequest.OpenWorkspace("w", listOf("w:t"), "s") to
                """{"op":"open-workspace","workspace":"w","members":["w:t"],"from":"s"}""",
            ClientRequest.OpenWorkspace("w", listOf("w:t"), null) to
                """{"op":"open-workspace","workspace":"w","members":["w:t"]}""",
            ClientRequest.EnsureTab("w", "w:t") to
                """{"op":"ensure-tab","workspace":"w","session":"w:t"}""",
            ClientRequest.FocusTab("w:t") to
                """{"op":"focus-tab","session":"w:t"}""",
            ClientRequest.Close("w") to
                """{"op":"close","workspace":"w"}""",
            ClientRequest.Status("w:t", "building") to
                """{"op":"status","session":"w:t","status":"building"}""",
            ClientRequest.Clipboard("image/png", "QQ==") to
                """{"op":"clipboard","mime":"image/png","data":"QQ=="}""",
            ClientRequest.OpenUrl("https://example.com/x") to
                """{"op":"open-url","url":"https://example.com/x"}""",
            ClientRequest.Notify("w:t", "body") to
                """{"op":"notify","session":"w:t","body":"body"}""",
        )
        for ((request, text) in cases) {
            assertEquals(text, ClientRequestParser.encode(request).toString())
            assertEquals(json.parseToJsonElement(text), ClientRequestParser.encode(request))
            assertEquals(request, ClientRequestParser.parse(text))
        }
    }

    @Test
    fun extraFieldsAreIgnoredForEveryOp() {
        val cases = listOf(
            """{"op":"open-workspace","workspace":"w","members":["w:t"],"from":"s","future":1,"wm":{"x":[]}}""" to
                ClientRequest.OpenWorkspace("w", listOf("w:t"), "s"),
            """{"op":"ensure-tab","workspace":"w","session":"w:t","project":"w","extra":[1,2]}""" to
                ClientRequest.EnsureTab("w", "w:t"),
            """{"op":"focus-tab","session":"w:t","screen":"x"}""" to
                ClientRequest.FocusTab("w:t"),
            """{"op":"close","workspace":"w","project":"w"}""" to
                ClientRequest.Close("w"),
            """{"op":"status","session":"w:t","status":"s","host":"h"}""" to
                ClientRequest.Status("w:t", "s"),
            """{"op":"clipboard","mime":"image/png","data":"QQ==","bytes":1}""" to
                ClientRequest.Clipboard("image/png", "QQ=="),
            """{"op":"open-url","url":"https://example.com","future":true}""" to
                ClientRequest.OpenUrl("https://example.com"),
            """{"op":"notify","session":"w:t","body":"b","urgent":true}""" to
                ClientRequest.Notify("w:t", "b"),
        )
        for ((text, expected) in cases) {
            assertEquals("input: $text", expected, ClientRequestParser.parse(text))
        }
    }

    @Test
    fun unknownAndRetiredOpsAreRejected() {
        val ops = listOf(
            "open-project",
            "attach",
            "open",
            "OpenWorkspace",
            "open_workspace",
            "openworkspace",
            "ensure_tab",
            "focus",
            "notify-send",
            "",
            " status",
            "status ",
        )
        for (op in ops) {
            reject(
                """{"op":"$op","workspace":"w","session":"w:t","members":["w"],"mime":"image/png","data":"QQ==","status":"s","body":"b"}""",
            )
        }
    }

    @Test
    fun retiredProjectFieldIsNotAnAlias() {
        reject("""{"op":"open-project","project":"w","members":["w"]}""")
        reject("""{"op":"ensure-tab","project":"w","session":"w:t"}""")
        reject("""{"op":"close","project":"w"}""")
        val ignored = ClientRequestParser.parse("""{"op":"close","workspace":"w","project":"other"}""")
        assertEquals(ClientRequest.Close("w"), ignored)
    }

    @Test
    fun missingAndWrongTypedOpAreRejected() {
        reject("""{"workspace":"w"}""")
        reject("""{"op":null,"workspace":"w"}""")
        reject("""{"op":123,"workspace":"w"}""")
        reject("""{"op":true,"workspace":"w"}""")
        reject("""{"op":["close"],"workspace":"w"}""")
        reject("""{"op":{"name":"close"},"workspace":"w"}""")
    }

    @Test
    fun missingRequiredFieldsAreRejected() {
        val inputs = listOf(
            """{"op":"open-workspace","members":["w"]}""",
            """{"op":"open-workspace","workspace":"w"}""",
            """{"op":"ensure-tab","workspace":"w"}""",
            """{"op":"ensure-tab","session":"w:t"}""",
            """{"op":"focus-tab"}""",
            """{"op":"close"}""",
            """{"op":"status","session":"w:t"}""",
            """{"op":"status","status":"s"}""",
            """{"op":"clipboard","mime":"image/png"}""",
            """{"op":"clipboard","data":"QQ=="}""",
            """{"op":"notify","session":"w:t"}""",
            """{"op":"notify","body":"b"}""",
        )
        for (text in inputs) {
            reject(text)
        }
    }

    @Test
    fun wrongTypedRequiredFieldsAreRejected() {
        val inputs = listOf(
            """{"op":"open-workspace","workspace":1,"members":["w"]}""",
            """{"op":"open-workspace","workspace":"w","members":"w"}""",
            """{"op":"open-workspace","workspace":"w","members":null}""",
            """{"op":"open-workspace","workspace":"w","members":[1]}""",
            """{"op":"open-workspace","workspace":"w","members":[null]}""",
            """{"op":"open-workspace","workspace":"w","members":[["w"]]}""",
            """{"op":"open-workspace","workspace":"w","members":["w"],"from":1}""",
            """{"op":"open-workspace","workspace":"w","members":["w"],"from":["s"]}""",
            """{"op":"ensure-tab","workspace":"w","session":false}""",
            """{"op":"ensure-tab","workspace":null,"session":"w:t"}""",
            """{"op":"focus-tab","session":1}""",
            """{"op":"close","workspace":["w"]}""",
            """{"op":"status","session":"w:t","status":1}""",
            """{"op":"status","session":null,"status":"s"}""",
            """{"op":"clipboard","mime":true,"data":"QQ=="}""",
            """{"op":"clipboard","mime":"image/png","data":1}""",
            """{"op":"notify","session":"w:t","body":null}""",
            """{"op":"notify","session":1,"body":"b"}""",
        )
        for (text in inputs) {
            reject(text)
        }
    }

    @Test
    fun invalidSessionNamesAreRejected() {
        val badNames = listOf(
            "",
            ".",
            "..",
            "-tab",
            "a/b",
            "a b",
            "a\\b",
            "\u00e9",
            "a".repeat(201),
            "tab\u0000x",
        )
        for (bad in badNames) {
            reject(obj("op" to str("focus-tab"), "session" to str(bad)))
            reject(obj("op" to str("close"), "workspace" to str(bad)))
            reject(obj("op" to str("status"), "session" to str(bad), "status" to str("s")))
            reject(obj("op" to str("notify"), "session" to str(bad), "body" to str("b")))
            reject(obj("op" to str("ensure-tab"), "workspace" to str(bad), "session" to str("w:t")))
            reject(obj("op" to str("ensure-tab"), "workspace" to str("w"), "session" to str(bad)))
            reject(
                obj(
                    "op" to str("open-workspace"),
                    "workspace" to str(bad),
                    "members" to JsonArray(listOf(str("w"))),
                ),
            )
            reject(
                obj(
                    "op" to str("open-workspace"),
                    "workspace" to str("w"),
                    "members" to JsonArray(listOf(str("w"))),
                    "from" to str(bad),
                ),
            )
        }
        val badMembers = listOf(
            "w:a b",
            "w:\u00e9",
            "w:" + "a".repeat(199),
            "w:../x",
        )
        for (bad in badMembers) {
            reject(
                obj(
                    "op" to str("open-workspace"),
                    "workspace" to str("w"),
                    "members" to JsonArray(listOf(str(bad))),
                ),
            )
        }
    }

    @Test
    fun sessionNameBoundariesMatchDen() {
        val longest = "a".repeat(200)
        assertEquals(
            ClientRequest.FocusTab(longest),
            ClientRequestParser.parse(obj("op" to str("focus-tab"), "session" to str(longest))),
        )
        val allChars = "aZ0_.-:x"
        assertEquals(
            ClientRequest.FocusTab(allChars),
            ClientRequestParser.parse(obj("op" to str("focus-tab"), "session" to str(allChars))),
        )
        reject(obj("op" to str("focus-tab"), "session" to str("a".repeat(201))))
    }

    @Test
    fun openWorkspaceRejectsColonInWorkspace() {
        reject("""{"op":"open-workspace","workspace":"a:b","members":["a:b"]}""")
        assertEquals(
            ClientRequest.FocusTab("a:b"),
            ClientRequestParser.parse("""{"op":"focus-tab","session":"a:b"}"""),
        )
        assertEquals(
            ClientRequest.Close("a:b"),
            ClientRequestParser.parse("""{"op":"close","workspace":"a:b"}"""),
        )
    }

    @Test
    fun memberRelationshipsAreEnforced() {
        assertTrue(ClientRequestParser.isMemberName("w", "w"))
        assertTrue(ClientRequestParser.isMemberName("w:t", "w"))
        assertTrue(ClientRequestParser.isMemberName("w:a:b", "w"))
        assertFalse(ClientRequestParser.isMemberName("w:", "w"))
        assertFalse(ClientRequestParser.isMemberName("wx", "w"))
        assertFalse(ClientRequestParser.isMemberName("wx:t", "w"))
        assertFalse(ClientRequestParser.isMemberName("x", "w"))
        assertFalse(ClientRequestParser.isMemberName("x:w", "w"))

        reject("""{"op":"open-workspace","workspace":"w","members":["x"]}""")
        reject("""{"op":"open-workspace","workspace":"w","members":["wx"]}""")
        reject("""{"op":"open-workspace","workspace":"w","members":["w:"]}""")
        reject("""{"op":"open-workspace","workspace":"w","members":["w:t","x"]}""")
        reject("""{"op":"open-workspace","workspace":"w","members":["x:w"]}""")
        reject("""{"op":"ensure-tab","workspace":"w","session":"x"}""")
        reject("""{"op":"ensure-tab","workspace":"w","session":"w:"}""")
        reject("""{"op":"ensure-tab","workspace":"w","session":"wx:t"}""")

        val accepted = listOf(
            """{"op":"open-workspace","workspace":"w","members":["w"]}""" to
                ClientRequest.OpenWorkspace("w", listOf("w"), null),
            """{"op":"open-workspace","workspace":"w","members":["w:t"]}""" to
                ClientRequest.OpenWorkspace("w", listOf("w:t"), null),
            """{"op":"open-workspace","workspace":"w","members":["w:a:b"]}""" to
                ClientRequest.OpenWorkspace("w", listOf("w:a:b"), null),
            """{"op":"open-workspace","workspace":"w","members":["w","w:t"]}""" to
                ClientRequest.OpenWorkspace("w", listOf("w", "w:t"), null),
            """{"op":"ensure-tab","workspace":"w","session":"w"}""" to
                ClientRequest.EnsureTab("w", "w"),
            """{"op":"ensure-tab","workspace":"w","session":"w:t"}""" to
                ClientRequest.EnsureTab("w", "w:t"),
            """{"op":"ensure-tab","workspace":"w","session":"w:a:b"}""" to
                ClientRequest.EnsureTab("w", "w:a:b"),
            """{"op":"ensure-tab","workspace":"a:b","session":"a:b:c"}""" to
                ClientRequest.EnsureTab("a:b", "a:b:c"),
        )
        for ((text, expected) in accepted) {
            assertEquals("input: $text", expected, ClientRequestParser.parse(text))
        }
    }

    @Test
    fun memberListSizeBoundsMatchDen() {
        assertEquals(32, ClientRequestParser.MAX_MEMBERS)
        reject("""{"op":"open-workspace","workspace":"w","members":[]}""")

        val one = ClientRequestParser.parse("""{"op":"open-workspace","workspace":"w","members":["w:t1"]}""")
        assertEquals(listOf("w:t1"), (one as ClientRequest.OpenWorkspace).members)

        val atMax = (1..ClientRequestParser.MAX_MEMBERS).map { index -> "w:t$index" }
        val parsedMax = ClientRequestParser.parse(
            obj(
                "op" to str("open-workspace"),
                "workspace" to str("w"),
                "members" to JsonArray(atMax.map { member -> str(member) }),
            ),
        )
        assertEquals(atMax, (parsedMax as ClientRequest.OpenWorkspace).members)

        val overMax = (1..(ClientRequestParser.MAX_MEMBERS + 1)).map { index -> "w:t$index" }
        reject(
            obj(
                "op" to str("open-workspace"),
                "workspace" to str("w"),
                "members" to JsonArray(overMax.map { member -> str(member) }),
            ),
        )
    }

    @Test
    fun statusIsCleanedAndCutTo64Chars() {
        assertEquals(64, ClientRequestParser.MAX_STATUS_CHARS)
        assertEquals(
            ClientRequest.Status("w:t", "building"),
            ClientRequestParser.parse(
                """{"op":"status","session":"w:t","status":"bu\u0007ild\u007fing"}""",
            ),
        )
        val exact = "a".repeat(64)
        assertEquals(
            ClientRequest.Status("w:t", exact),
            ClientRequestParser.parse(
                obj("op" to str("status"), "session" to str("w:t"), "status" to str(exact)),
            ),
        )
        assertEquals(
            ClientRequest.Status("w:t", exact),
            ClientRequestParser.parse(
                obj("op" to str("status"), "session" to str("w:t"), "status" to str("a".repeat(65))),
            ),
        )
        assertEquals(
            ClientRequest.Status("w:t", "a".repeat(63) + "b"),
            ClientRequestParser.parse(
                obj(
                    "op" to str("status"),
                    "session" to str("w:t"),
                    "status" to str("a".repeat(63) + "\u0007" + "b"),
                ),
            ),
        )
        val emoji = "\uD83D\uDE00"
        assertEquals(
            ClientRequest.Status("w:t", "a".repeat(63) + emoji),
            ClientRequestParser.parse(
                obj(
                    "op" to str("status"),
                    "session" to str("w:t"),
                    "status" to str("a".repeat(63) + emoji + "b"),
                ),
            ),
        )
        assertEquals(
            ClientRequest.Status("w:t", ""),
            ClientRequestParser.parse(
                obj("op" to str("status"), "session" to str("w:t"), "status" to str("\u0007\u0008")),
            ),
        )
        assertEquals(
            ClientRequest.Status("w:t", "  kept  "),
            ClientRequestParser.parse(
                obj("op" to str("status"), "session" to str("w:t"), "status" to str("  kept  ")),
            ),
        )
    }

    @Test
    fun notifyIsCleanedCutTo256CharsAndTrimmed() {
        assertEquals(256, ClientRequestParser.MAX_NOTIFICATION_CHARS)
        assertEquals(
            ClientRequest.Notify("w:t", "hello"),
            ClientRequestParser.parse(
                obj("op" to str("notify"), "session" to str("w:t"), "body" to str("  he\u0007llo  ")),
            ),
        )
        val exact = "a".repeat(256)
        assertEquals(
            ClientRequest.Notify("w:t", exact),
            ClientRequestParser.parse(
                obj("op" to str("notify"), "session" to str("w:t"), "body" to str(exact)),
            ),
        )
        assertEquals(
            ClientRequest.Notify("w:t", exact),
            ClientRequestParser.parse(
                obj("op" to str("notify"), "session" to str("w:t"), "body" to str("a".repeat(257))),
            ),
        )
        assertEquals(
            ClientRequest.Notify("w:t", "a".repeat(255)),
            ClientRequestParser.parse(
                obj("op" to str("notify"), "session" to str("w:t"), "body" to str(" " + "a".repeat(256))),
            ),
        )
        val emoji = "\uD83D\uDE00"
        assertEquals(
            ClientRequest.Notify("w:t", "a".repeat(255) + emoji),
            ClientRequestParser.parse(
                obj(
                    "op" to str("notify"),
                    "session" to str("w:t"),
                    "body" to str("a".repeat(255) + emoji + "b"),
                ),
            ),
        )
        assertEquals(
            ClientRequest.Notify("w:t", "x"),
            ClientRequestParser.parse(
                obj(
                    "op" to str("notify"),
                    "session" to str("w:t"),
                    "body" to str("\u0007".repeat(300) + "x"),
                ),
            ),
        )
    }

    @Test
    fun notifyWithEmptyCleanedBodyIsRejected() {
        for (body in listOf("", "   ", "\u0007\u0008", " \u0007 ")) {
            reject(obj("op" to str("notify"), "session" to str("w:t"), "body" to str(body)))
        }
    }

    @Test
    fun clipboardImageTypesMatchDen() {
        val good = listOf(
            "image/png",
            "image/jpeg",
            "image/svg+xml",
            "image/x-icon",
            "image/PNG",
            "image/" + "x".repeat(64),
        )
        for (mime in good) {
            assertEquals(
                ClientRequest.Clipboard(mime, "QQ=="),
                ClientRequestParser.parse(clipboard(mime, "QQ==")),
            )
            assertTrue(ClientRequestParser.isImageType(mime))
        }
        val bad = listOf(
            "",
            "text/plain",
            "image/",
            "image/png ",
            "image/png;charset=x",
            "../image/png",
            "image/../etc",
            "-image/png",
            "image/" + "x".repeat(65),
            "Image/png",
            "image",
            "/png",
            "image//png",
            "image/png/extra",
        )
        for (mime in bad) {
            reject(clipboard(mime, "QQ=="))
            assertFalse(ClientRequestParser.isImageType(mime))
        }
    }

    @Test
    fun clipboardBase64MatchesDen() {
        val good = listOf("QQ==", "QUJD", "QUI=", "AA==", "iVBORw0KGgo=")
        for (data in good) {
            assertEquals(
                ClientRequest.Clipboard("image/png", data),
                ClientRequestParser.parse(clipboard("image/png", data)),
            )
        }
        val bad = listOf(
            "ZGVu!",
            "ZGVuZ",
            "Z=Vu",
            "ZGVu ZGVu",
            "\u0000",
            "QQ",
            "QQ=",
            "QR==",
            "QUJ=",
            "====",
            "QQ==QQ==",
            "QQ==\n",
        )
        for (data in bad) {
            reject(clipboard("image/png", data))
        }
    }

    @Test
    fun clipboardBase64CrossChecksReferenceCodec() {
        val encoder = Base64.getEncoder()
        val decoder = Base64.getDecoder()
        val samples = listOf(
            byteArrayOf(1),
            byteArrayOf(1, 2),
            byteArrayOf(1, 2, 3),
            byteArrayOf(0, 0, 0),
            ByteArray(255) { index -> index.toByte() },
            ByteArray(1000) { index -> (index * 7 + 3).toByte() },
        )
        for (sample in samples) {
            val encoded = encoder.encodeToString(sample)
            val request = ClientRequestParser.parse(clipboard("image/png", encoded))
            assertEquals(ClientRequest.Clipboard("image/png", encoded), request)
            val decoded = ClientRequestParser.decodeImageData(encoded)
            assertTrue(decoded.contentEquals(sample))
            assertTrue(decoded.contentEquals(decoder.decode(encoded)))
        }
    }

    @Test
    fun clipboardEmptyDataIsRejected() {
        reject(clipboard("image/png", ""))
        assertThrows(SerializationException::class.java) {
            ClientRequestParser.decodeImageData("")
        }
    }

    @Test
    fun clipboardSizeBoundsMatchDen() {
        assertEquals(16 * 1024 * 1024, ClientRequestParser.MAX_IMAGE_BYTES)
        val canonicalMaxLength = 4 * ((ClientRequestParser.MAX_IMAGE_BYTES + 2) / 3)
        assertEquals(22369624, canonicalMaxLength)

        val largestAccepted = "A".repeat(canonicalMaxLength - 4)
        val accepted = ClientRequestParser.parse(clipboard("image/png", largestAccepted))
        assertEquals(ClientRequest.Clipboard("image/png", largestAccepted), accepted)
        assertEquals(
            ClientRequestParser.MAX_IMAGE_BYTES - 1,
            ClientRequestParser.decodeImageData(largestAccepted).size,
        )
    }

    @Test
    fun clipboardEstimatePreCheckRefusesExactSixteenMiB() {
        val canonical = Base64.getEncoder().encodeToString(ByteArray(ClientRequestParser.MAX_IMAGE_BYTES))
        assertEquals(22369624, canonical.length)
        val handBuilt = "A".repeat(22369622) + "=="
        assertEquals(canonical, handBuilt)
        reject(clipboard("image/png", canonical))
        reject(clipboard("image/png", handBuilt))
        reject(clipboard("image/png", "A".repeat(22369624)))
    }

    @Test
    fun errorMessagesDoNotReflectUnboundedInput() {
        val huge = "x".repeat(1024 * 1024)
        val unknown = assertThrows(SerializationException::class.java) {
            ClientRequestParser.parse(obj("op" to str(huge)))
        }
        val mime = assertThrows(SerializationException::class.java) {
            ClientRequestParser.parse(clipboard(huge, "AA=="))
        }

        assertTrue(unknown.message.orEmpty().length < 128)
        assertTrue(mime.message.orEmpty().length < 128)
    }

    @Test
    fun nonObjectAndMalformedTextAreRejected() {
        for (text in listOf("[]", "\"close\"", "123", "null", "true", "[{\"op\":\"close\"}]", "")) {
            reject(text)
        }
        reject("{\"op\":\"close\"")
        reject("""{"op":"close",}""")
        reject("not json at all")
    }
}
