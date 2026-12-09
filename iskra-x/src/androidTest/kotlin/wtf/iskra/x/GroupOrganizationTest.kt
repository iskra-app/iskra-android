package wtf.iskra.x

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupOrganizationChange
import wtf.iskra.x.account.GroupRefused
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.applyOrganization
import wtf.iskra.x.account.enableOrganization
import wtf.iskra.x.account.organization
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class GroupOrganizationTest {
    @Test
    fun nativeOrganizationSurvivesRestartAndRejectsOtherRoots() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val phase = InstrumentationRegistry.getArguments().getString("iskraXOrganizationPhase")
        assumeTrue("Run on an isolated emulator across process restart", phase in setOf("seed", "reopen", "ui"))
        val context = instrumentation.targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val groups = NativeGroups(context)
        val fixture = File(context.noBackupFilesDir, "iskra-x-organization-test.json")
        when (phase) {
            "seed" -> {
                assertNull(groups.activeAccount())
                register(context, "Synthetic organization")
                val local = checkNotNull(groups.activeAccount())
                val older = groups.create(local, "Organization older chat")
                val newer = groups.create(local, "Organization newer chat")
                val settings = groups.create(local, "Organization settings fixture")
                assertTrue(groups.roomList(local).canOrganize)
                assertFalse(checkNotNull(groups.organization(local)).shared)
                assertTrue(runCatching {
                    groups.applyOrganization(local, GroupOrganizationChange.Pin(older.id, true), groups.newNonce())
                }.exceptionOrNull() is GroupRefused)
                groups.send(local, older.id, "Synthetic ordinary chat history", groups.newNonce())
                assertTrue(runCatching { groups.enableOrganization(local, older.id) }.exceptionOrNull() is GroupRefused)
                val enabled = groups.enableOrganization(local, settings.id)
                assertTrue(enabled.shared)
                assertEquals(enabled, groups.enableOrganization(local, settings.id))
                assertTrue(runCatching { groups.enableOrganization(local, newer.id) }.exceptionOrNull() is GroupRefused)
                assertEquals(listOf(newer.id, older.id), groups.rooms(local).map { it.id })

                val pin = GroupOrganizationChange.Pin(older.id, true)
                val nonce = groups.newNonce()
                val pinned = groups.applyOrganization(local, pin, nonce)
                assertEquals(listOf(older.id), pinned.pinnedRooms)
                assertEquals(listOf(older.id, newer.id), pinned.visibleRooms(groups.rooms(local), archived = false).map { it.id })
                assertEquals(pinned, groups.applyOrganization(local, pin, nonce))
                assertTrue(runCatching { groups.applyOrganization(local, pin.copy(pinned = false), nonce) }.exceptionOrNull() is GroupRefused)

                val archived = groups.applyOrganization(local, GroupOrganizationChange.Archive(older.id, true), groups.newNonce())
                assertEquals(listOf(older.id), archived.pinnedRooms)
                assertEquals(listOf(newer.id), archived.visibleRooms(groups.rooms(local), archived = false).map { it.id })
                assertEquals(listOf(older.id), archived.visibleRooms(groups.rooms(local), archived = true).map { it.id })
                assertEquals("Synthetic ordinary chat history", groups.timeline(local, older.id).lines.single().text)
                assertTrue(runCatching {
                    groups.applyOrganization(local, GroupOrganizationChange.Archive(settings.id, true), groups.newNonce())
                }.exceptionOrNull() is GroupRefused)

                fixture.writeText(JSONObject().put("root", local.root).put("device", local.device)
                    .put("older", older.id).put("newer", newer.id).put("settings", settings.id).toString())
            }
            "reopen" -> {
                val previous = JSONObject(fixture.readText())
                val local = checkNotNull(groups.activeAccount())
                assertEquals(previous.getString("root"), local.root)
                assertEquals(previous.getString("device"), local.device)
                val older = previous.getString("older")
                val newer = previous.getString("newer")
                val settings = previous.getString("settings")
                val persisted = checkNotNull(groups.organization(local))
                assertTrue(persisted.shared)
                assertEquals(listOf(older), persisted.pinnedRooms)
                assertEquals(setOf(older), persisted.archivedRooms)
                assertEquals(listOf(older), persisted.visibleRooms(groups.rooms(local), archived = true).map { it.id })

                register(context, "Another synthetic Root")
                val foreign = checkNotNull(groups.activeAccount())
                assertNotEquals(local.root, foreign.root)
                assertTrue(runCatching { groups.organization(local) }.exceptionOrNull() is GroupScopeChanged)
                assertFalse(checkNotNull(groups.organization(foreign)).shared)
                assertTrue(runCatching { groups.enableOrganization(foreign, settings) }.exceptionOrNull() is GroupRefused)
                val otherSettings = groups.create(foreign, "Another settings group")
                assertTrue(groups.enableOrganization(foreign, otherSettings.id).shared)
                assertTrue(runCatching {
                    groups.applyOrganization(foreign, GroupOrganizationChange.Archive(older, false), groups.newNonce())
                }.exceptionOrNull() is GroupRefused)
                assertTrue(checkNotNull(groups.organization(foreign)).archivedRooms.isEmpty())
                select(context, local)
                assertEquals(persisted, groups.organization(local))

                val restored = groups.applyOrganization(local, GroupOrganizationChange.Archive(older, false), groups.newNonce())
                assertTrue(restored.archivedRooms.isEmpty())
                assertEquals(listOf(older, newer), restored.visibleRooms(groups.rooms(local), archived = false).map { it.id })
                val unpinned = groups.applyOrganization(local, GroupOrganizationChange.Pin(older, false), groups.newNonce())
                assertEquals(listOf(newer, older), unpinned.visibleRooms(groups.rooms(local), archived = false).map { it.id })
            }
            "ui" -> {
                register(context, "Synthetic UI organization")
                val local = checkNotNull(groups.activeAccount())
                val older = groups.create(local, "UI older chat")
                groups.send(local, older.id, "Verified chat before enabling organization", groups.newNonce())
                groups.create(local, "UI newer chat")
                groups.create(local, "UI settings empty")
                assertFalse(checkNotNull(groups.organization(local)).shared)
            }
        }
        Unit
    }

    private fun register(context: Context, name: String) {
        AndroidAccountStorage(context).open(LIBRARY).use { session ->
            val password = "Synthetic organization fixture password"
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

    private fun account(session: AccountSession, json: JSONObject): JSONObject =
        JSONObject(session.request(json.toString().encodeToByteArray()).decodeToString()).getJSONObject("data")

    private companion object {
        const val LIBRARY = "iskra_x_sdk"
    }
}
