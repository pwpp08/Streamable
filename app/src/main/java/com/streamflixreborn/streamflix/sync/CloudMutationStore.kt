package com.streamflixreborn.streamflix.sync

import android.content.Context
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

object CloudMutationStore {
    private const val PREFS = "cloud_sync_queue"
    private const val QUEUE = "pending_media_states"
    private const val DEFAULT_PROFILE_ID = "default"
    private const val MIGRATED = "profile_scope_migrated"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(RemoteMediaState.serializer())

    /**
     * When each item was last changed on this device. Clearing a movie's progress also clears the
     * timestamps that said the local copy was newer, so without this an older cloud copy that
     * arrives a moment later (realtime sync) would bring a removed item straight back.
     */
    private val lastLocalChange = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** True when this device changed the same item at or after the time [remote] was written. */
    fun changedLocallyAtOrAfter(context: Context, profileId: String, remote: RemoteMediaState): Boolean {
        val key = profileId + "|" + remote.queueKey
        if ((lastLocalChange[key] ?: Long.MIN_VALUE) >= remote.clientUpdatedAtMillis) return true
        // Changes made before the app was last closed and not uploaded yet.
        return pendingForUser(context, profileId, remote.userId)
            .any { it.queueKey == remote.queueKey && it.clientUpdatedAtMillis >= remote.clientUpdatedAtMillis }
    }

    private const val REMOVED = "removed_from_continue_watching"

    /** Remembers (across restarts) that the viewer removed [queueKey] from Continue Watching at [atMillis]. */
    @Synchronized
    fun recordRemoval(context: Context, profileId: String, queueKey: String, atMillis: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val map = runCatching { org.json.JSONObject(prefs.getString(REMOVED, null) ?: "{}") }.getOrDefault(org.json.JSONObject())
        map.put(profileId + "|" + queueKey, atMillis)
        // Keep the newest 500.
        if (map.length() > 500) {
            val keys = map.keys().asSequence().toList().sortedBy { map.optLong(it) }
            keys.take(map.length() - 500).forEach { map.remove(it) }
        }
        prefs.edit().putString(REMOVED, map.toString()).apply()
    }

    /** When the viewer removed this item from Continue Watching on this device, or null. */
    fun removedAt(context: Context, profileId: String, queueKey: String): Long? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(REMOVED, null) ?: return null
        return runCatching { org.json.JSONObject(raw).optLong(profileId + "|" + queueKey, 0L) }.getOrDefault(0L).takeIf { it > 0L }
    }

    @Synchronized
    fun enqueue(context: Context, profileId: String, state: RemoteMediaState) {
        lastLocalChange.merge(profileId + "|" + state.queueKey, state.clientUpdatedAtMillis, ::maxOf)
        migrateLegacy(context)
        val current = read(context, profileId).associateByTo(linkedMapOf()) { it.queueKey }
        current[state.queueKey] = state
        write(context, profileId, current.values.toList())
    }

    @Synchronized
    fun pendingForUser(context: Context, profileId: String, userId: String): List<RemoteMediaState> {
        migrateLegacy(context)
        return read(context, profileId).filter { it.userId == userId }
    }

    @Synchronized
    fun acknowledge(context: Context, profileId: String, uploaded: List<RemoteMediaState>) {
        if (uploaded.isEmpty()) return
        migrateLegacy(context)
        val uploadedVersions = uploaded.associate { it.queueKey to it.clientUpdatedAtMillis }
        val remaining = read(context, profileId).filter { state ->
            val uploadedVersion = uploadedVersions[state.queueKey]
            uploadedVersion == null || state.clientUpdatedAtMillis > uploadedVersion
        }
        write(context, profileId, remaining)
    }

    fun clearProfile(context: Context, profileId: String) {
        migrateLegacy(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(queueKey(profileId)).apply()
    }

    private fun queueKey(profileId: String) = if (profileId == DEFAULT_PROFILE_ID) {
        QUEUE
    } else {
        "${QUEUE}_$profileId"
    }

    private fun migrateLegacy(context: Context) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (preferences.getBoolean(MIGRATED, false)) return
        preferences.edit().apply {
            preferences.getString(QUEUE, null)?.let { putString(queueKey(DEFAULT_PROFILE_ID), it) }
            putBoolean(MIGRATED, true)
        }.apply()
    }

    private fun read(context: Context, profileId: String): List<RemoteMediaState> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(queueKey(profileId), null) ?: return emptyList()
        return runCatching { json.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
    }

    private fun write(context: Context, profileId: String, states: List<RemoteMediaState>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(queueKey(profileId), json.encodeToString(serializer, states))
            .apply()
    }
}
