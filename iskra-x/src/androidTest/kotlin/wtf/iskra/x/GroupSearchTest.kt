package wtf.iskra.x

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import javax.crypto.Mac
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupRefused
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.openSearchHit
import wtf.iskra.x.account.searchMessages
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class GroupSearchTest {
    @Test
    fun nativeSearchMigratesCiphertextAndRejectsStaleHits() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val phase = InstrumentationRegistry.getArguments().getString("iskraXGroupSearchPhase")
        assumeTrue("Run on an isolated emulator across replacement of the v15 SDK", phase in setOf("seed", "verify", "reopen"))
        val context = instrumentation.targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val groups = NativeGroups(context)
        val fixture = File(context.noBackupFilesDir, "iskra-x-native-search-test.json")
        if (phase == "reopen") {
            val saved = JSONObject(fixture.readText())
            val chosen = checkNotNull(groups.activeAccount())
            assertEquals(saved.getString("root"), chosen.root)
            assertEquals(saved.getString("device"), chosen.device)
            assertTrue(groups.searchMessages(chosen, "achill").isEmpty())
            assertTrue(groups.searchMessages(chosen, "magnol").isEmpty())
            val anchor = groups.searchMessages(chosen, "laven").single()
            assertEquals(saved.getString("anchor"), anchor.message)
            val deleted = groups.timeline(chosen, anchor.room.id).lines.single { it.id == saved.getString("original") }
            assertTrue(deleted.deleted)
            return@runBlocking
        }
        if (phase == "seed") {
            assertNull(groups.activeAccount())
            register(context, "Search fixture account")
            val chosen = checkNotNull(groups.activeAccount())
            assertFalse(groups.roomList(chosen).canSearch)
            assertTrue(runCatching { groups.searchMessages(chosen, "achill") }.exceptionOrNull() is GroupRefused)
            val room = groups.create(chosen, ROOM_NAME)
            val original = groups.send(chosen, room.id, ORIGINAL, groups.newNonce()).lines.single()
            val anchor = groups.send(chosen, room.id, ANCHOR, groups.newNonce()).lines.single { it.text == ANCHOR }
            repeat(17) { index -> groups.send(chosen, room.id, "Synthetic filler message $index", groups.newNonce()) }
            fixture.writeText(JSONObject().put("root", chosen.root).put("device", chosen.device)
                .put("room", room.id).put("original", original.id).put("anchor", anchor.id).toString())
        } else {
            val previous = JSONObject(fixture.readText())
            val chosen = checkNotNull(groups.activeAccount())
            assertEquals(previous.getString("root"), chosen.root)
            assertEquals(previous.getString("device"), chosen.device)
            assertTrue(groups.roomList(chosen).canSearch)
            val original = groups.searchMessages(chosen, "ACHILL").single()
            assertEquals(previous.getString("original"), original.message)
            assertEquals(previous.getString("room"), original.room.id)
            assertEquals(ORIGINAL, original.text)
            assertEquals(ORIGINAL, NativeGroups(context).openSearchHit(chosen, original)?.lines?.single { it.id == original.message }?.text)
            assertTrue(groups.searchMessages(chosen, "nothing OR achill").isEmpty())
            assertTrue(runCatching { groups.searchMessages(chosen, "я".repeat(257)) }.exceptionOrNull() is GroupRefused)

            mutate(context, groups, chosen, original.room.id, original.message, JSONObject().put("kind", "edit").put("text", EDITED))
            assertTrue(groups.searchMessages(chosen, "achill").isEmpty())
            assertNull(groups.openSearchHit(chosen, original))
            val edited = NativeGroups(context).searchMessages(chosen, "magnol").single()
            assertEquals(EDITED, edited.text)
            assertEquals(original.message, edited.message)
            assertEquals(EDITED, groups.openSearchHit(chosen, edited)?.lines?.single { it.id == edited.message }?.text)

            mutate(context, groups, chosen, edited.room.id, edited.message, JSONObject().put("kind", "delete"))
            assertTrue(NativeGroups(context).searchMessages(chosen, "magnol").isEmpty())
            assertNull(groups.openSearchHit(chosen, edited))
            assertTrue(groups.timeline(chosen, edited.room.id).lines.single { it.id == edited.message }.deleted)

            // Два активных аккаунта содержат один и тот же поисковый префикс в независимых базах.
            register(context, "Second search fixture account")
            val other = checkNotNull(groups.activeAccount())
            val otherRoom = groups.create(other, "Other account room")
            groups.send(other, otherRoom.id, "Lavender inside the second account only", groups.newNonce())
            assertTrue(runCatching { groups.searchMessages(chosen, "laven") }.exceptionOrNull() is GroupScopeChanged)
            assertEquals(otherRoom.id, groups.searchMessages(other, "laven").single().room.id)
            select(context, chosen)
            val anchor = NativeGroups(context).searchMessages(chosen, "laven").single()
            assertEquals(previous.getString("anchor"), anchor.message)
            assertEquals(ANCHOR, anchor.text)
            assertEquals(ROOM_NAME, anchor.room.name)
            assertTrue(groups.openSearchHit(chosen, anchor)?.lines?.any { it.id == anchor.message } == true)
            val header = groupDatabase(context, chosen).inputStream().use { input ->
                ByteArray(16).also { assertEquals(it.size, input.read(it)) }
            }
            assertFalse(header.decodeToString().startsWith("SQLite format"))
        }
        Unit
    }

    private fun register(context: Context, name: String) {
        AndroidAccountStorage(context).open(LIBRARY).use { session ->
            val password = "Synthetic Android native search password"
            val exported = account(session, JSONObject().put("command", "register").put("name", name)
                .put("device", "Temporary emulator").put("password", password))
            account(session, JSONObject().put("command", "confirm_export").put("file", exported.getString("file"))
                .put("recovery_key", exported.getString("recovery_key")).put("password", password))
        }
    }

    private fun select(context: Context, chosen: GroupAccount) {
        AndroidAccountStorage(context).open(LIBRARY).use { session ->
            account(session, JSONObject().put("command", "select").put("id", chosen.root))
        }
    }

    private fun mutate(context: Context, groups: NativeGroups, chosen: GroupAccount, room: String, message: String, change: JSONObject) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        // Тот же Root + Device и домен Android открывают реальную базу для синтетического C-вызова.
        val mac = Mac.getInstance("HmacSHA256").apply { init(store.getKey("wtf.iskra.x.native-group-storage.v1", null)) }
        mac.update("Iskra X Android MLS group storage v1\u0000".encodeToByteArray())
        mac.update(chosen.root.hexToByteArray())
        mac.update(chosen.device.hexToByteArray())
        mac.update(1.toByte())
        val key = mac.doFinal()
        try {
            AndroidAccountStorage(context).open(LIBRARY).use { session ->
                session.openGroupWorkspace(groupDatabase(context, chosen).absolutePath, key).use { workspace ->
                    val json = JSONObject().put("command", "change_message").put("room", room).put("event_id", message)
                        .put("nonce", groups.newNonce()).put("change", change)
                    val reply = JSONObject(workspace.request(json.toString().encodeToByteArray()).decodeToString())
                    assertEquals(1, reply.getInt("version"))
                    assertTrue(reply.isNull("error"))
                }
            }
        } finally { key.fill(0) }
    }

    private fun groupDatabase(context: Context, chosen: GroupAccount) = File(context.noBackupFilesDir,
        "iskra-x-native-groups/${chosen.root}-${chosen.device}.sqlite3")

    private fun account(session: AccountSession, json: JSONObject): JSONObject =
        JSONObject(session.request(json.toString().encodeToByteArray()).decodeToString()).getJSONObject("data")

    private companion object {
        const val ROOM_NAME = "Search migration room"
        const val ORIGINAL = "Searchable synthetic achillea"
        const val EDITED = "Searchable synthetic magnolia"
        const val ANCHOR = "Searchable synthetic lavender"
        const val LIBRARY = "iskra_x_sdk"
    }
}
