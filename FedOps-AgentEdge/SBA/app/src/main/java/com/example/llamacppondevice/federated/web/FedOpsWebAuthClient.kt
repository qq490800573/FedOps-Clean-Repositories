package com.example.llamacppondevice.federated.web

import com.example.llamacppondevice.federated.account.FedOpsUser
import org.json.JSONObject


/**
 * FedOps Web account authentication.
 *
 * P1.5 authentication flow:
 *
 * POST /fedops/api/auth/login
 *        ↓
 * Cookie Session
 *        ↓
 * GET /fedops/api/auth/check
 *        ↓
 * GET /fedops/api/tasks
 *
 * The authenticated Web session is intentionally separate from
 * the existing Server Manager / Flower training connection.
 */
class FedOpsWebAuthClient(

    private val apiClient:
    FedOpsWebApiClient =
        FedOpsWebClientProvider.apiClient,
    private val diagnostic: (String) -> Unit = {
        java.util.logging.Logger.getLogger("FedOpsAuth").info(it)
    }
) {


    // =========================================================
    // Login
    // =========================================================

    suspend fun login(
        username: String,
        password: String
    ): FedOpsUser {



        require(
            username.isNotBlank()
        ) {
            "FedOps username is required."
        }


        require(
            password.isNotBlank()
        ) {
            "FedOps password is required."
        }


        // -----------------------------------------------------
        // Request body
        // -----------------------------------------------------

        val body =
            JSONObject()
                .put(
                    "username",
                    username.trim()
                )
                .put(
                    "password",
                    password
                )
                .toString()


        // -----------------------------------------------------
        // POST /fedops/api/auth/login
        // -----------------------------------------------------

        val sessionMarker = apiClient.beginAuthentication()
        var authStage = "LOGIN"
        try {
            val response =
                apiClient.postSessionJson(

                    path =
                        FedOpsWebConfig.apiPath(
                            "/auth/login"
                        ),

                    body =
                        body,
                    marker = sessionMarker
                )


            diagnostic("stage=LOGIN method=POST path=/fedops/api/auth/login httpStatus=${response.code}")
            ensureSuccess(
                authStage = "LOGIN",
                response =
                    response,

                defaultMessage =
                    "FedOps login failed."
            )


            // The login response alone does not establish a valid session.
            apiClient.requireSession(sessionMarker)
            authStage = "SESSION_CHECK"
            return checkSession(sessionMarker)
        } catch (error: Throwable) {
            diagnostic("stage=$authStage errorType=${error.javaClass.simpleName} httpStatus=${(error as? FedOpsApiException)?.statusCode ?: "unavailable"}")
            apiClient.clearSessionCookies(sessionMarker)
            throw error
        }
    }


    // =========================================================
    // Check Session
    // =========================================================

    suspend fun checkSession(marker: Any = apiClient.sessionMarker()):
            FedOpsUser {


        val response =
            apiClient.getSession(FedOpsWebConfig.apiPath("/auth/check"), marker)


        diagnostic("stage=SESSION_CHECK method=GET path=/fedops/api/auth/check httpStatus=${response.code}")
        /*
         * Verified local behavior:
         *
         * no Cookie
         *     ↓
         * HTTP 401 Unauthorized
         */
        if (
            response.code ==
            401
        ) {

            throw FedOpsApiException(

                statusCode =
                    401,

                message =
                    "FedOps session expired or is not authenticated.",
                authStage = "SESSION_CHECK"
            )
        }


        ensureSuccess(

            response =
                response,

            defaultMessage =
                "Unable to verify FedOps session.",
            authStage = "SESSION_CHECK"
        )


        val user = parseUser(

            raw =
                response.body,

            fallbackUsername =
                null
        )
        apiClient.requireSession(marker)
        return user
    }


    // =========================================================
    // Logout
    // =========================================================

    suspend fun logout() {
        val response = apiClient.logoutSession()
        if (response.code != 401) ensureSuccess(response, "FedOps logout failed.")
    }


    // =========================================================
    // Local Session Cleanup
    // =========================================================

    fun clearLocalCookies() {

        apiClient
            .clearSessionCookies()
    }


    // =========================================================
    // HTTP validation
    // =========================================================

    private fun ensureSuccess(

        response:
        FedOpsWebApiClient.Response,

        defaultMessage:
        String,
        authStage: String? = null
    ) {


        if (
            response.isSuccessful
        ) {

            return
        }


        throw FedOpsApiException(

            statusCode =
                response.code,

            message =
                "$defaultMessage HTTP ${response.code}",
            authStage = authStage
        )
    }


    // =========================================================
    // User parsing
    // =========================================================

    private fun parseUser(
        raw: String,
        fallbackUsername: String?
    ): FedOpsUser {


        val root =
            raw
                .takeIf {
                    it.isNotBlank()
                }
                ?.let {
                    JSONObject(it)
                }
                ?: JSONObject()


        /*
         * Support several common response layouts.
         */
        val user =
            root.optJSONObject(
                "user"
            )
                ?: root.optJSONObject(
                    "data"
                )
                ?: root


        val userId =
            firstNonBlank(

                user.optString(
                    "_id"
                ),

                user.optString(
                    "id"
                ),

                user.optString(
                    "userId"
                ),

                root.optString(
                    "userId"
                )
            )
                ?: fallbackUsername
                ?: throw IllegalStateException(
                    "FedOps authentication succeeded, but no user identity was returned."
                )


        val username =
            firstNonBlank(

                user.optString(
                    "username"
                ),

                user.optString(
                    "email"
                ),

                root.optString(
                    "username"
                ),

                fallbackUsername
            )
                ?: userId


        return FedOpsUser(

            userId =
                userId,

            username =
                username,

            displayName =
                firstNonBlank(

                    user.optString(
                        "displayName"
                    ),

                    user.optString(
                        "name"
                    )
                ),

            email =
                firstNonBlank(

                    user.optString(
                        "email"
                    )
                )
        )
    }


    // =========================================================
    // Error parsing
    // =========================================================

    private fun parseMessage(
        raw: String
    ): String? {


        if (
            raw.isBlank()
        ) {

            return null
        }


        return try {

            val json =
                JSONObject(
                    raw
                )


            firstNonBlank(

                json.optString(
                    "message"
                ),

                json.optString(
                    "error"
                ),

                json.optString(
                    "detail"
                )
            )

        } catch (
            _:
            Throwable
        ) {

            raw.take(
                300
            )
        }
    }


    private fun firstNonBlank(
        vararg values: String?
    ): String? {


        return values
            .firstOrNull {

                !it.isNullOrBlank() &&
                        it !=
                        "null"
            }
    }
}