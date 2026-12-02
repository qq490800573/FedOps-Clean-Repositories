package com.example.llamacppondevice.federated.account

import android.content.Context

/**
 * Stores only non-secret UI/session metadata.
 *
 * The actual authenticated Web session is represented by the HTTP Cookie.
 * Passwords and Cookie values are never written here.
 *
 * For P1.5-A:
 * - this store is used as a hint for UI restoration;
 * - /api/auth/check remains the source of truth.
 */
class FedOpsSessionStore(
    context: Context
) {

    private val prefs =
        context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

    fun saveUser(
        user: FedOpsUser
    ) {
        prefs.edit()
            .putString(KEY_USER_ID, user.userId)
            .putString(KEY_USERNAME, user.username)
            .putString(KEY_DISPLAY_NAME, user.displayName)
            .putString(KEY_EMAIL, user.email)
            .putBoolean(KEY_HAD_SESSION, true)
            .apply()
    }

    fun readCachedUser(): FedOpsUser? {
        if (!prefs.getBoolean(KEY_HAD_SESSION, false)) {
            return null
        }

        val userId =
            prefs.getString(KEY_USER_ID, null)
                ?.takeIf { it.isNotBlank() }
                ?: return null

        val username =
            prefs.getString(KEY_USERNAME, null)
                ?.takeIf { it.isNotBlank() }
                ?: return null

        return FedOpsUser(
            userId = userId,
            username = username,
            displayName =
                prefs.getString(
                    KEY_DISPLAY_NAME,
                    null
                ),
            email =
                prefs.getString(
                    KEY_EMAIL,
                    null
                )
        )
    }

    fun saveSelectedRegistryTaskId(
        taskId: String?
    ) {
        prefs.edit().apply {
            if (taskId.isNullOrBlank()) {
                remove(KEY_SELECTED_TASK_ID)
            } else {
                putString(
                    KEY_SELECTED_TASK_ID,
                    taskId
                )
            }
        }.apply()
    }

    fun readSelectedRegistryTaskId():
            String? {
        return prefs.getString(
            KEY_SELECTED_TASK_ID,
            null
        )
    }

    fun clear() {
        prefs.edit()
            .clear()
            .apply()
    }

    companion object {
        private const val PREFS_NAME =
            "fedops_authenticated_device_client"

        private const val KEY_USER_ID =
            "user_id"

        private const val KEY_USERNAME =
            "username"

        private const val KEY_DISPLAY_NAME =
            "display_name"

        private const val KEY_EMAIL =
            "email"

        private const val KEY_HAD_SESSION =
            "had_session"

        private const val KEY_SELECTED_TASK_ID =
            "selected_registry_task_id"
    }
}
