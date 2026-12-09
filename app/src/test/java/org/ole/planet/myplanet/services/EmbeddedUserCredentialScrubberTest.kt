package org.ole.planet.myplanet.services

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.di.NetworkModule
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.Rating
import org.ole.planet.myplanet.model.Submission

@RunWith(AndroidJUnit4::class)
class EmbeddedUserCredentialScrubberTest {
    private lateinit var database: AppDatabase
    private lateinit var sharedPrefManager: SharedPrefManager
    private lateinit var scrubber: EmbeddedUserCredentialScrubber

    private val leakyUser =
        """{"_id":"org.couchdb.user:saksham2","name":"saksham2","gender":"male","derived_key":"dk","salt":"s","password_scheme":"pbkdf2","iterations":10}"""
    private val cleanUser = """{"_id":"org.couchdb.user:clean","name":"clean"}"""

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        sharedPrefManager = SharedPrefManager(ApplicationProvider.getApplicationContext(), NetworkModule.provideGson())
        sharedPrefManager.setEmbeddedUserScrubDone(false)
        scrubber = EmbeddedUserCredentialScrubber(
            database.newsDao(), database.ratingDao(), database.submissionDao(), sharedPrefManager
        )
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun scrubOnce_stripsCredentialsFromStoredRows_andKeepsProfileFields() = runBlocking {
        database.newsDao().upsert(News().apply { id = "n1"; message = "hi"; user = leakyUser })
        database.newsDao().upsert(News().apply { id = "n2"; message = "ok"; user = cleanUser })
        database.ratingDao().upsert(Rating().apply { id = "r1"; user = leakyUser })
        database.submissionDao().upsertAll(listOf(Submission(id = "s1", user = leakyUser)))

        scrubber.scrubOnce()

        val news = JsonParser.parseString(database.newsDao().getById("n1")?.user).asJsonObject
        assertFalse(news.has("derived_key"))
        assertFalse(news.has("salt"))
        assertFalse(news.has("password_scheme"))
        assertFalse(news.has("iterations"))
        assertEquals("saksham2", news.get("name").asString)
        assertEquals("male", news.get("gender").asString)
        assertEquals(cleanUser, database.newsDao().getById("n2")?.user)
        assertTrue(database.newsDao().getRowsWithEmbeddedCredentials().isEmpty())
        assertTrue(database.ratingDao().getRowsWithEmbeddedCredentials().isEmpty())
        assertTrue(database.submissionDao().getRowsWithEmbeddedCredentials().isEmpty())
        assertTrue(sharedPrefManager.isEmbeddedUserScrubDone())
    }

    @Test
    fun scrubOnce_doesNothingOnceDone() = runBlocking {
        sharedPrefManager.setEmbeddedUserScrubDone(true)
        database.newsDao().upsert(News().apply { id = "n1"; message = "hi"; user = leakyUser })

        scrubber.scrubOnce()

        assertEquals(1, database.newsDao().getRowsWithEmbeddedCredentials().size)
    }
}
