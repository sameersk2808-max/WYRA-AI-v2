
package com.wyra.ai

import android.content.Context

object SessionLockStore {

    const val PREFS_WAKE_STATE = "wyra_wake_session_lock"

    private const val KEY_ACTIVE = "session_active"
    private const val KEY_OWNER_ID = "session_owner_id"
    private const val KEY_REQUEST_ID = "session_request_id"
    private const val KEY_HEARTBEAT_AT = "session_heartbeat_at"

    data class Snapshot(
        val active: Boolean,
        val ownerId: String?,
        val heartbeatAtMs: Long,
        val requestId: String? = null
    )

    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(
            PREFS_WAKE_STATE,
            Context.MODE_PRIVATE
        )

    fun read(context: Context): Snapshot = synchronized(lock) {
        val p = prefs(context)

        val active = p.getBoolean(KEY_ACTIVE, false)
        val owner = p.getString(KEY_OWNER_ID, null)
        val request = p.getString(KEY_REQUEST_ID, null)
        val heartbeat = p.getLong(KEY_HEARTBEAT_AT, 0L)

        Snapshot(
            active = active,
            ownerId = owner,
            heartbeatAtMs = heartbeat,
            requestId = request
        )
    }

    fun isActive(context: Context): Boolean =
        read(context).active

    fun acquire(
        context: Context,
        ownerId: String,
        requestId: String
    ): Boolean = synchronized(lock) {
        if (ownerId.isBlank() || requestId.isBlank()) {
            return@synchronized false
        }

        val p = prefs(context)

        if (p.getBoolean(KEY_ACTIVE, false)) {
            return@synchronized false
        }

        val now = System.currentTimeMillis()

        p.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_OWNER_ID, ownerId)
            .putString(KEY_REQUEST_ID, requestId)
            .putLong(KEY_HEARTBEAT_AT, now)
            .commit()
    }

    fun touchHeartbeat(
        context: Context,
        ownerId: String
    ): Boolean = synchronized(lock) {
        if (ownerId.isBlank()) {
            return@synchronized false
        }

        val p = prefs(context)

        if (!p.getBoolean(KEY_ACTIVE, false)) {
            return@synchronized false
        }

        if (p.getString(KEY_OWNER_ID, null) != ownerId) {
            return@synchronized false
        }

        p.edit()
            .putLong(KEY_HEARTBEAT_AT, System.currentTimeMillis())
            .commit()
    }

    fun clearIfOwnerMatches(
        context: Context,
        ownerId: String
    ): Boolean = synchronized(lock) {
        if (ownerId.isBlank()) {
            return@synchronized false
        }

        val p = prefs(context)

        if (!p.getBoolean(KEY_ACTIVE, false)) {
            return@synchronized false
        }

        if (p.getString(KEY_OWNER_ID, null) != ownerId) {
            return@synchronized false
        }

        val cleared = p.edit()
            .putBoolean(KEY_ACTIVE, false)
            .remove(KEY_OWNER_ID)
            .remove(KEY_REQUEST_ID)
            .putLong(KEY_HEARTBEAT_AT, 0L)
            .commit()

        if (!cleared) {
            return@synchronized false
        }

        !p.getBoolean(KEY_ACTIVE, true) &&
            p.getString(KEY_OWNER_ID, null) == null
    }
}
