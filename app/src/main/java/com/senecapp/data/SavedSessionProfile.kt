package com.senecapp.data

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal interface SessionProfileCache {
    suspend fun read(uid: String): UserProfile?
    suspend fun save(uid: String, profile: UserProfile)
    suspend fun clear(uid: String)
}

// One previously validated profile, in app-private storage excluded from Android backup.
internal class SavedSessionProfile(file: File) : SessionProfileCache {
    private val storage = AtomicFile(file)

    override suspend fun read(uid: String): UserProfile? = withContext(Dispatchers.IO) {
        lock.withLock { readRecord()?.let { decodeSessionProfile(it, uid) } }
    }

    override suspend fun save(uid: String, profile: UserProfile) = withContext(Dispatchers.IO) {
        lock.withLock {
            val bytes = encodeSessionProfile(uid, profile).toString().toByteArray(Charsets.UTF_8)
            val output = storage.startWrite()
            try {
                output.write(bytes)
                storage.finishWrite(output)
            } catch (failure: Exception) {
                storage.failWrite(output)
                throw failure
            }
        }
    }

    override suspend fun clear(uid: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (readRecord()?.optString("uid") == uid) storage.delete()
        }
    }

    private fun readRecord(): JSONObject? = try {
        JSONObject(storage.readFully().toString(Charsets.UTF_8))
    } catch (_: FileNotFoundException) {
        null
    }

    private companion object { val lock = Mutex() }
}

internal fun encodeSessionProfile(uid: String, profile: UserProfile): JSONObject = JSONObject()
    .put("uid", uid)
    .put("profile", JSONObject()
        .put("id", profile.id)
        .put("email", profile.email)
        .put("full_name", profile.fullName)
        .put("program", profile.program)
        .put("semester", profile.semester)
        .put("interests", JSONArray(profile.interests.map { JSONObject().put("name", it) }))
        .put("location_opt_in", profile.locationOptIn)
        .put("notifications_opt_in", profile.notificationsOptIn))

internal fun decodeSessionProfile(record: JSONObject, uid: String): UserProfile? =
    if (record.getString("uid") == uid) parseProfile(record.getJSONObject("profile")) else null
