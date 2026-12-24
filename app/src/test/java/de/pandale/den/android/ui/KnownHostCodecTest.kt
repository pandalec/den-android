package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnownHostCodecTest {
    private val entry = KnownHost(
        host = "10.10.10.12",
        port = 2222,
        username = "panda",
        authMethod = ConnectAuthMethod.PASSWORD,
        hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMuE/9Eu5hFyPfJKfZmcV2TdbgDvDcKrw9HkVEFRwZ8h",
    )

    @Test
    fun roundTripsEveryField() {
        assertEquals(entry, KnownHostCodec.decode(KnownHostCodec.encode(entry)))
    }

    @Test
    fun roundTripsPrivateKeyAuthWithoutHostKey() {
        val keyless = entry.copy(authMethod = ConnectAuthMethod.PRIVATE_KEY, hostKey = "")
        assertEquals(keyless, KnownHostCodec.decode(KnownHostCodec.encode(keyless)))
    }

    @Test
    fun rejectsCorruptEntries() {
        val corrupt = listOf(
            "",
            "not json",
            "[]",
            "{}",
            """{"host":"","port":22,"username":"panda","auth":"PASSWORD","hostKey":""}""",
            """{"host":"10.0.0.1","port":0,"username":"panda","auth":"PASSWORD","hostKey":""}""",
            """{"host":"10.0.0.1","port":70000,"username":"panda","auth":"PASSWORD","hostKey":""}""",
            """{"host":"10.0.0.1","port":"abc","username":"panda","auth":"PASSWORD","hostKey":""}""",
            """{"host":"10.0.0.1","port":22,"username":"","auth":"PASSWORD","hostKey":""}""",
            """{"host":"10.0.0.1","port":22,"username":"panda","auth":"CERTIFICATE","hostKey":""}""",
            """{"host":"10.0.0.1","port":22,"username":"panda","auth":"PASSWORD","hostKey":"bogus"}""",
            """{"host":{"nested":true},"port":22,"username":"panda","auth":"PASSWORD","hostKey":""}""",
        )

        for (text in corrupt) {
            assertNull("entry should be rejected: $text", KnownHostCodec.decode(text))
        }
    }
}

class InMemoryKnownHostStoreTest {
    @Test
    fun savesUpdatesRemovesAndSorts() {
        val store = InMemoryKnownHostStore()
        val beta = KnownHost("10.0.0.2", 22, "panda", ConnectAuthMethod.PASSWORD, "")
        val alpha = KnownHost("10.0.0.1", 22, "panda", ConnectAuthMethod.PRIVATE_KEY, "ssh-ed25519 AQID")
        val alphaAltPort = KnownHost("10.0.0.1", 2222, "root", ConnectAuthMethod.PASSWORD, "")

        store.save(beta)
        store.save(alpha)
        store.save(alphaAltPort)

        assertEquals(listOf(alpha, alphaAltPort, beta), store.loadAll())

        store.save(alpha.copy(username = "renamed"))
        assertEquals("renamed", store.loadAll().first { it.port == 22 && it.host == "10.0.0.1" }.username)
        assertEquals(3, store.loadAll().size)

        store.remove("10.0.0.1", 22)
        assertEquals(listOf(alphaAltPort, beta), store.loadAll())

        store.remove("10.0.0.1", 22)
        assertEquals(listOf(alphaAltPort, beta), store.loadAll())
    }
}
