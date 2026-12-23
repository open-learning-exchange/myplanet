package org.ole.planet.myplanet.model

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MyTeamTest {
    @Test
    fun testSerializeStripsNulls() {
        val team = MyTeam()
        // Team with null name and docType
        team.name = null
        team.docType = null
        team._id = "test_id"
        team._rev = "test_rev"

        val serialized = MyTeam.serialize(team)

        // Assert that null fields are stripped from the resulting JsonObject
        assertFalse("Null name should be stripped", serialized.has("name"))
        assertFalse("Null docType should be stripped", serialized.has("docType"))
        assertTrue("Non-null _id should be present", serialized.has("_id"))
    }

    @Test
    fun serialize_omitsNonPositiveLimit() {
        val team = MyTeam().apply { _id = "t1"; docType = "team"; limit = 0 }
        assertFalse(MyTeam.serialize(team).has("limit"))

        team.limit = 12
        assertTrue(MyTeam.serialize(team).has("limit"))
    }

    @Test
    fun serialize_includesCreatedDateOnRequests() {
        val request = MyTeam().apply { _id = "r1"; docType = "request"; createdDate = 1000L }
        val serialized = MyTeam.serialize(request)

        assertTrue(serialized.has("createdDate"))
        assertFalse(serialized.has("description"))

        request.createdDate = 0L
        assertFalse(MyTeam.serialize(request).has("createdDate"))
    }

    @Test
    fun serialize_keepsReplicationFieldsOnDeletions() {
        val membership = MyTeam().apply {
            _id = "m1"; _rev = "2-a"; isDeletePending = true; docType = "membership"
            teamId = "team1"; userId = "user1"; teamPlanetCode = "planet"; teamType = "sync"; name = "ignored"
        }
        val serialized = MyTeam.serialize(membership)

        assertTrue(serialized.get("_deleted").asBoolean)
        assertTrue(serialized.has("teamPlanetCode"))
        assertTrue(serialized.has("teamType"))
        assertTrue(serialized.has("teamId"))
        assertFalse(serialized.has("name"))
        assertFalse("Null userPlanetCode should be stripped", serialized.has("userPlanetCode"))
    }

    @Test
    fun serialize_writesCoverFileNameOnTeamsOnly() {
        val team = MyTeam().apply { _id = "t1"; type = "team"; imageName = "cover.webp" }
        assertEquals("cover.webp", MyTeam.serialize(team).get("coverFileName").asString)

        val transaction = MyTeam().apply { _id = "x1"; type = "credit"; docType = "transaction"; imageName = "receipt.png" }
        assertFalse(MyTeam.serialize(transaction).has("coverFileName"))
    }

    @Test
    fun populate_prefersCoverFileNameOverFirstAttachment() {
        val doc = JsonParser.parseString(
            """{"_id":"t1","type":"team","coverFileName":"b.webp","_attachments":{"a.png":{"stub":true},"b.webp":{"stub":true}}}"""
        ).asJsonObject
        val team = MyTeam().apply { _id = "t1" }

        MyTeam.populateTeamFields(doc, team)

        assertEquals("b.webp", team.imageName)
    }

    @Test
    fun populate_keepsLocallyPickedCoverUntilUploaded() {
        val doc = JsonParser.parseString(
            """{"_id":"t1","type":"team","coverFileName":"server.webp","_attachments":{"server.webp":{"stub":true}}}"""
        ).asJsonObject
        val team = MyTeam().apply { _id = "t1"; updated = true; imageName = "picked.jpg" }

        MyTeam.populateTeamFields(doc, team)

        assertEquals("picked.jpg", team.imageName)
    }

    @Test
    fun populate_readsEveryReceiptAndClearsThoseGoneFromTheServer() {
        val transaction = MyTeam().apply { _id = "x1"; docType = "transaction" }

        MyTeam.populateTeamFields(
            JsonParser.parseString("""{"_id":"x1","docType":"transaction","_attachments":{"a.png":{"stub":true},"b.webp":{"stub":true}}}""").asJsonObject,
            transaction
        )
        assertEquals(listOf("a.png", "b.webp"), transaction.receiptNames())

        MyTeam.populateTeamFields(JsonParser.parseString("""{"_id":"x1","docType":"transaction"}""").asJsonObject, transaction)
        assertEquals(emptyList<String>(), transaction.receiptNames())
    }
}
