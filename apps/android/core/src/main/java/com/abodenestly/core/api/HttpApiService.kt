package com.abodenestly.core.api

import com.abodenestly.contract.infrastructure.Serializer
import com.abodenestly.contract.models.Household
import com.abodenestly.contract.models.Invite
import com.abodenestly.contract.models.Member
import com.abodenestly.contract.models.Product
import com.abodenestly.core.auth.AuthService
import com.abodenestly.shared.AppConfig
import com.abodenestly.sync.SyncFailure
import com.abodenestly.sync.SyncJson
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import kotlinx.serialization.KSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * OkHttp client for the Vercel API. Attaches the user's JWT and, on a 401, refreshes the session once and
 * retries (kotlin-android skill, Networking). Lives in `:core` because `:contract` is generated-only; port of
 * iOS `HttpApiService`.
 */
class HttpApiService(
    private val config: AppConfig,
    private val auth: AuthService,
    // Tests pass a client with a stub Interceptor; the app uses the default.
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build(),
) : ApiService, SyncTransport {

    override suspend fun createHousehold(name: String): ApiResult<Household> = guarded {
        // `CreateHouseholdRequest` is not in the generated models (the generator emits only schemas that
        // responses use), so the one-field body is built by hand.
        val body = Json.encodeToString(CreateBody.serializer(), CreateBody(name))
        val reply = post(url { addPathSegment("households") }, body)
        when {
            reply.status == 201 -> runCatching {
                Serializer.kotlinxSerializationJson.decodeFromString(Household.serializer(), reply.body)
            }.fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
            errorCode(reply.body) == "validation" || reply.status == 400 -> ApiResult.Failure(ApiFailure.Validation)
            else -> ApiResult.Failure(ApiFailure.Unknown)
        }
    }

    override suspend fun acceptInvite(code: String): ApiResult<UUID> = guarded {
        // A code is user-typed text; addPathSegment percent-encodes `/` and `?` so they cannot change the route.
        val url = url { addPathSegment("invites"); addPathSegment(code); addPathSegment("accept") }
        val reply = post(url, "{}")
        if (reply.status !in 200..299) return@guarded ApiResult.Failure(acceptFailure(reply.status, errorCode(reply.body)))
        runCatching { Serializer.kotlinxSerializationJson.decodeFromString(Accepted.serializer(), reply.body).householdId }
            .fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun createInvite(householdId: UUID): ApiResult<Invite> = guarded {
        val url = url { addPathSegment("households"); addPathSegment(householdId.toString()); addPathSegment("invites") }
        val reply = post(url, "{}")
        if (reply.status != 201) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        runCatching { Serializer.kotlinxSerializationJson.decodeFromString(Invite.serializer(), reply.body) }
            .fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun fetchLiveInvite(householdId: UUID): ApiResult<Invite?> = guarded {
        val url = restUrl(
            "invite",
            "household_id" to "eq.$householdId",
            "deleted_at" to "is.null",
            "expires_at" to "gt.${timestamp()}",
            "order" to "created_at.desc",
        )
        val reply = perform(url, "GET", restHeaders())
        if (reply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        runCatching {
            Serializer.kotlinxSerializationJson.decodeFromString(ListSerializer(Invite.serializer()), reply.body)
        }.fold(
            // PostgREST cannot compare two columns, so `uses < max_uses` is filtered here.
            { invites -> ApiResult.Success(invites.firstOrNull { it.uses < it.maxUses }) },
            { ApiResult.Failure(ApiFailure.Unknown) },
        )
    }

    override suspend fun retireInvite(id: UUID): ApiResult<Unit> = guarded {
        val body = buildJsonObject { put("deleted_at", timestamp()) }.toString()
        val headers = restHeaders() + ("Prefer" to "return=representation")
        val reply = perform(restUrl("invite", "id" to "eq.$id"), "PATCH", headers, body)
        // RLS hides rows silently, so an empty array means nothing was retired.
        val retired = reply.status in 200..299 &&
            (runCatching { lenient.parseToJsonElement(reply.body) }.getOrNull() as? JsonArray)?.isNotEmpty() == true
        if (retired) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun deleteAttachment(id: UUID): ApiResult<Unit> = guarded {
        val body = buildJsonObject { put("deleted_at", timestamp()) }.toString()
        val headers = restHeaders() + ("Prefer" to "return=representation")
        val reply = perform(restUrl("attachment", "id" to "eq.$id"), "PATCH", headers, body)
        // RLS hides rows silently, so an empty array means nothing was deleted.
        val deleted = reply.status in 200..299 &&
            (runCatching { lenient.parseToJsonElement(reply.body) }.getOrNull() as? JsonArray)?.isNotEmpty() == true
        if (deleted) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun upsertStoreItemOrder(householdId: UUID, storeId: UUID, nameKey: String, meanPosition: Double, samples: Int): ApiResult<Unit> = guarded {
        val body = buildJsonObject {
            put("household_id", householdId.toString())
            put("store_id", storeId.toString())
            put("name_key", nameKey)
            put("mean_position", meanPosition)
            put("samples", samples)
        }.toString()
        val headers = restHeaders() + ("Prefer" to "resolution=merge-duplicates,return=minimal")
        val reply = perform(restUrl("store_item_order", "on_conflict" to "store_id,name_key"), "POST", headers, body)
        if (reply.status in 200..299) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun deleteStoreItemOrders(storeId: UUID): ApiResult<Unit> = guarded {
        val headers = restHeaders() + ("Prefer" to "return=minimal")
        val reply = perform(restUrl("store_item_order", "store_id" to "eq.$storeId"), "DELETE", headers)
        if (reply.status in 200..299) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun upsertUnitConversion(householdId: UUID, fromUnit: String, toUnit: String, factor: Double): ApiResult<Unit> = guarded {
        val body = buildJsonObject {
            put("household_id", householdId.toString())
            put("from_unit", fromUnit)
            put("to_unit", toUnit)
            put("factor", factor)
        }.toString()
        // Upsert on the key, so a pair that exists changes its factor; the reply carries nothing we read.
        val headers = restHeaders() + ("Prefer" to "resolution=merge-duplicates,return=minimal")
        val reply = perform(restUrl("unit_conversion", "on_conflict" to "household_id,from_unit,to_unit"), "POST", headers, body)
        if (reply.status in 200..299) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun fetchMembers(householdId: UUID): ApiResult<List<MemberRow>> = guarded {
        val json = Serializer.kotlinxSerializationJson
        val membersReply = perform(
            restUrl("member", "household_id" to "eq.$householdId", "left_at" to "is.null", "select" to "*"),
            "GET", restHeaders(),
        )
        if (membersReply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        val members = runCatching { json.decodeFromString(ListSerializer(Member.serializer()), membersReply.body) }
            .getOrNull() ?: return@guarded ApiResult.Failure(ApiFailure.Unknown)
        if (members.isEmpty()) return@guarded ApiResult.Success(emptyList())
        // No FK embed from member to profile, so the profiles are a second read.
        val ids = members.joinToString(",") { it.userId.toString() }
        val profilesReply = perform(
            restUrl("profile", "id" to "in.($ids)", "select" to "id,display_name,avatar_path"),
            "GET", restHeaders(),
        )
        if (profilesReply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        val profiles = runCatching { json.decodeFromString(ListSerializer(MemberProfile.serializer()), profilesReply.body) }
            .getOrNull() ?: return@guarded ApiResult.Failure(ApiFailure.Unknown)
        val byId = profiles.associateBy { it.id }
        ApiResult.Success(members.map { MemberRow(it, byId[it.userId]) })
    }

    override suspend fun removeMember(householdId: UUID, userId: UUID): ApiResult<Unit> = guarded {
        val url = url {
            addPathSegment("households"); addPathSegment(householdId.toString())
            addPathSegment("members"); addPathSegment(userId.toString())
        }
        val reply = perform(url, "DELETE", emptyMap())
        if (reply.status == 204) ApiResult.Success(Unit)
        else ApiResult.Failure(removeFailure(reply.status, errorCode(reply.body)))
    }

    override suspend fun makeOwner(householdId: UUID, userId: UUID): ApiResult<Unit> = guarded {
        val body = buildJsonObject { put("role", "owner") }.toString()
        val headers = restHeaders() + ("Prefer" to "return=representation")
        val url = restUrl("member", "household_id" to "eq.$householdId", "user_id" to "eq.$userId")
        val reply = perform(url, "PATCH", headers, body)
        // RLS hides rows silently, so an empty array means nobody was promoted.
        val promoted = reply.status in 200..299 &&
            (runCatching { lenient.parseToJsonElement(reply.body) }.getOrNull() as? JsonArray)?.isNotEmpty() == true
        if (promoted) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun fetchHousehold(householdId: UUID, userId: UUID): ApiResult<HouseholdWithRole?> = guarded {
        val url = restUrl(
            "member",
            "select" to "role,household:household!inner(*)",
            "household_id" to "eq.$householdId",
            "user_id" to "eq.$userId",
            "left_at" to "is.null",
            "household.deleted_at" to "is.null",
        )
        val reply = perform(url, "GET", restHeaders())
        if (reply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        runCatching {
            Serializer.kotlinxSerializationJson.decodeFromString(ListSerializer(HouseholdWithRole.serializer()), reply.body)
        }.fold({ ApiResult.Success(it.firstOrNull()) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun fetchMyHouseholds(userId: UUID): ApiResult<List<HouseholdWithRole>> = guarded {
        val url = restUrl(
            "member",
            "select" to "role,household:household!inner(*)",
            "user_id" to "eq.$userId",
            "left_at" to "is.null",
            "household.deleted_at" to "is.null",
        )
        val reply = perform(url, "GET", restHeaders())
        if (reply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        runCatching {
            Serializer.kotlinxSerializationJson.decodeFromString(ListSerializer(HouseholdWithRole.serializer()), reply.body)
        }.fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun updateModules(
        householdId: UUID, shopping: Boolean?, pantry: Boolean?, maintenance: Boolean?,
    ): ApiResult<Household> = guarded {
        // No generated request model (as for createHousehold); `explicitNulls = false` sends only the flags given.
        val body = sparse.encodeToString(ModulesBody.serializer(), ModulesBody(shopping, pantry, maintenance))
        val url = url {
            addPathSegment("households"); addPathSegment(householdId.toString()); addPathSegment("modules")
        }
        val reply = perform(url, "PATCH", emptyMap(), body)
        if (reply.status == 200) decodeHousehold(reply.body) else ApiResult.Failure(modulesFailure(reply.status, errorCode(reply.body)))
    }

    override suspend fun updateHousehold(householdId: UUID, name: String?, currency: String?): ApiResult<Household> = guarded {
        val body = sparse.encodeToString(HouseholdBody.serializer(), HouseholdBody(name, currency))
        val headers = restHeaders() + ("Prefer" to "return=representation")
        val reply = perform(restUrl("household", "id" to "eq.$householdId"), "PATCH", headers, body)
        if (reply.status !in 200..299) return@guarded ApiResult.Failure(updateHouseholdFailure(reply.status, sqlState(reply.body)))
        // RLS hides rows silently, so an empty array means nothing changed.
        runCatching {
            Serializer.kotlinxSerializationJson.decodeFromString(ListSerializer(Household.serializer()), reply.body).first()
        }.fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun signAttachment(
        householdId: UUID, entity: String, entityId: UUID, filename: String, mime: String, size: Int,
    ): ApiResult<SignedUpload> = guarded {
        // `SignAttachmentRequest` / `SignAttachmentResponse` are not in the generated models (the generator emits only the
        // entities), so the bodies are hand-built like createHousehold's.
        val body = signRequestBody(householdId, entity, entityId, filename, mime, size)
        val reply = post(url { addPathSegment("attachments"); addPathSegment("sign") }, body)
        if (reply.status !in 200..299) return@guarded ApiResult.Failure(signFailure(reply.status, errorCode(reply.body)))
        parseSignResponse(reply.body)
    }

    override suspend fun uploadToSignedUrl(url: String, bytes: ByteArray, mime: String): ApiResult<Unit> = guarded {
        val target = runCatching { url.toHttpUrl() }.getOrNull() ?: return@guarded ApiResult.Failure(ApiFailure.Unknown)
        val request = Request.Builder().url(target)
            .put(bytes.toRequestBody(mime.toMediaType()))
            .header("x-upsert", "false")
            .build()
        val ok = withContext(Dispatchers.IO) { http.newCall(request).execute().use { it.isSuccessful } }
        if (ok) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun product(barcode: String): ProductLookupResult = try {
        // The code is typed text, so addPathSegment percent-encodes anything that could change the route.
        val reply = perform(url { addPathSegment("products"); addPathSegment(barcode) }, "GET", emptyMap())
        productResult(reply.status, errorCode(reply.body), reply.body)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        ProductLookupResult.Offline
    } catch (e: Exception) {
        ProductLookupResult.Failed
    }

    override suspend fun shareList(listId: UUID): ApiResult<String> = guarded {
        val reply = post(url { addPathSegment("lists"); addPathSegment(listId.toString()); addPathSegment("share") }, "{}")
        if (reply.status != 200) return@guarded ApiResult.Failure(ApiFailure.Unknown)
        runCatching { lenient.decodeFromString(ShareLinkBody.serializer(), reply.body).url }
            .fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })
    }

    override suspend fun registerDevice(platform: String, token: String): ApiResult<Unit> = guarded {
        val body = buildJsonObject { put("platform", platform); put("token", token) }.toString()
        val reply = post(url { addPathSegment("devices") }, body)
        if (reply.status in 200..299) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    override suspend fun doneTask(taskId: String, body: JsonObject): ApiResult<DoneTaskResult> = guarded {
        // The task id is typed into a path: addPathSegment percent-encodes anything that could change the route.
        val reply = post(url { addPathSegment("tasks"); addPathSegment(taskId); addPathSegment("done") }, body.toString())
        if (reply.status !in 200..299) return@guarded ApiResult.Failure(doneFailure(reply.status, errorCode(reply.body)))
        parseDoneResponse(reply.body)
    }

    override suspend fun stopSharing(listId: UUID): ApiResult<Unit> = guarded {
        val reply = perform(url { addPathSegment("lists"); addPathSegment(listId.toString()); addPathSegment("share") }, "DELETE", emptyMap())
        if (reply.status == 204) ApiResult.Success(Unit) else ApiResult.Failure(ApiFailure.Unknown)
    }

    // MARK: /sync (SHOP-08)

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> = syncGuarded {
        val reply = perform(url { addPathSegment("sync") }, "POST", emptyMap(), SyncJson.encodeToString(SyncPushBody.serializer(), body))
        decodeSync(reply, SyncPushResult.serializer())
    }

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> = syncGuarded {
        val url = url {
            addPathSegment("sync")
            addQueryParameter("household_id", householdId)
            addQueryParameter("since", since.toString())
            addQueryParameter("limit", limit.toString())
        }
        decodeSync(perform(url, "GET", emptyMap()), SyncPullPage.serializer())
    }

    override suspend fun refreshSession() {
        try {
            auth.accessToken(refresh = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next push reports the failure; a refresh that cannot run is not worse than none.
        }
    }

    private fun <T> decodeSync(reply: Reply, serializer: KSerializer<T>): SyncResult<T> = when {
        reply.status in 200..299 -> runCatching { SyncJson.decodeFromString(serializer, reply.body) }
            .fold({ SyncResult.Success(it) }, { SyncResult.Failure(SyncFailure.Other) })
        // The server's advisory lock may deadlock (SPEC §6.3); the same push is safe to send again.
        reply.status == 503 && errorCode(reply.body) == "retryable" -> SyncResult.Failure(SyncFailure.Retryable)
        else -> SyncResult.Failure(SyncFailure.Other)
    }

    private suspend fun <T> syncGuarded(block: suspend () -> SyncResult<T>): SyncResult<T> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        SyncResult.Failure(SyncFailure.Network)
    } catch (e: Exception) {
        SyncResult.Failure(SyncFailure.Other)
    }

    private fun decodeHousehold(body: String): ApiResult<Household> =
        runCatching { Serializer.kotlinxSerializationJson.decodeFromString(Household.serializer(), body) }
            .fold({ ApiResult.Success(it) }, { ApiResult.Failure(ApiFailure.Unknown) })

    // MARK: Transport

    private class Reply(val status: Int, val body: String)

    private fun url(build: HttpUrl.Builder.() -> Unit): HttpUrl = config.apiBaseUrl.toHttpUrl().newBuilder().apply(build).build()

    /** `<supabaseUrl>/rest/v1/<table>?…`; query values are percent-encoded by OkHttp. */
    private fun restUrl(table: String, vararg query: Pair<String, String>): HttpUrl =
        config.supabaseUrl.trimEnd('/').plus("/rest/v1/$table").toHttpUrl().newBuilder()
            .apply { query.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()

    private fun restHeaders(): Map<String, String> = mapOf("apikey" to config.supabaseAnonKey)

    private suspend fun post(url: HttpUrl, body: String): Reply = perform(url, "POST", emptyMap(), body)

    /** Sends with the user's JWT; on a 401 refreshes the session once and retries. */
    private suspend fun perform(url: HttpUrl, method: String, headers: Map<String, String>, body: String? = null): Reply {
        val first = send(url, method, headers, body, auth.accessToken(refresh = false))
        if (first.status != 401) return first
        return send(url, method, headers, body, auth.accessToken(refresh = true))
    }

    private suspend fun send(
        url: HttpUrl, method: String, headers: Map<String, String>, body: String?, token: String?,
    ): Reply = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .method(method, body?.toRequestBody(JSON))
            .header("Accept", "application/json")
            .apply {
                headers.forEach { (name, value) -> header(name, value) }
                if (token != null) header("Authorization", "Bearer $token")
            }
            .build()
        http.newCall(request).execute().use { Reply(it.code, it.body?.string().orEmpty()) }
    }

    private suspend fun <T> guarded(block: suspend () -> ApiResult<T>): ApiResult<T> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        ApiResult.Failure(ApiFailure.Network)
    } catch (e: Exception) {
        ApiResult.Failure(ApiFailure.Unknown)
    }

    // MARK: Bodies

    @Serializable
    private data class CreateBody(val name: String)

    @Serializable
    private data class ModulesBody(val shopping: Boolean? = null, val pantry: Boolean? = null, val maintenance: Boolean? = null)

    @Serializable
    private data class HouseholdBody(val name: String? = null, val currency: String? = null)

    /** PostgREST error bodies carry the SQLSTATE as `{ "code": "42501", … }`. */
    @Serializable
    private data class PostgrestError(val code: String? = null)

    @Serializable
    private data class SignBody(
        @Contextual @SerialName("household_id") val householdId: UUID,
        val entity: String,
        @Contextual @SerialName("entity_id") val entityId: UUID,
        val filename: String,
        val mime: String,
        val size: Int,
    )

    @Serializable
    private data class SignResponse(
        @Contextual @SerialName("attachment_id") val attachmentId: UUID,
        @SerialName("upload_url") val uploadUrl: String,
        @SerialName("storage_path") val storagePath: String,
    )

    /** `POST /lists/{id}/share` response (`ShareLinkResponse`, which the generated `:contract` does not have). */
    @Serializable
    private data class ShareLinkBody(val url: String)

    @Serializable
    private data class Accepted(@Contextual @SerialName("household_id") val householdId: UUID)

    /** `{ "error": { "code": … } }`, the contract's `ApiError` shape. */
    @Serializable
    private data class ErrorBody(val error: Inner? = null) {
        @Serializable
        data class Inner(val code: String? = null)
    }

    companion object {
        private const val TIMEOUT_SECONDS = 15L
        private val JSON = "application/json".toMediaType()
        private val lenient = Json { ignoreUnknownKeys = true }
        // A product without a brand or image may omit those keys; `explicitNulls = false` reads them as null.
        private val productJson = Json { ignoreUnknownKeys = true; explicitNulls = false }
        private val sparse = Json { explicitNulls = false }

        /** The API's own error code wins; with no parseable body the status decides. Only a 502 can pass by itself. */
        internal fun productResult(status: Int, code: String?, body: String): ProductLookupResult {
            if (status == 200) {
                return runCatching { productJson.decodeFromString(Product.serializer(), body) }
                    .fold({ ProductLookupResult.Found(it) }, { ProductLookupResult.Failed })
            }
            return when {
                code == "not_found" || status == 404 -> ProductLookupResult.NotFound
                code == "invalid_barcode" || status == 400 -> ProductLookupResult.NotFound
                code == "upstream_unavailable" || status == 502 -> ProductLookupResult.Offline
                else -> ProductLookupResult.Failed
            }
        }

        private fun sqlState(body: String): String? =
            runCatching { lenient.decodeFromString(PostgrestError.serializer(), body).code }.getOrNull()

        internal fun modulesFailure(status: Int, code: String?): ApiFailure = when {
            code == "forbidden" || status == 403 -> ApiFailure.Forbidden
            code == "not_found" || status == 404 -> ApiFailure.NotFound
            code == "validation" || status == 400 -> ApiFailure.Validation
            else -> ApiFailure.Unknown
        }

        // The ids are `@Contextual`, and only the generated `Serializer` Json has the UUID adapter, so the sign bodies use it.
        internal fun signRequestBody(householdId: UUID, entity: String, entityId: UUID, filename: String, mime: String, size: Int): String =
            Serializer.kotlinxSerializationJson.encodeToString(SignBody.serializer(), SignBody(householdId, entity, entityId, filename, mime, size))

        internal fun parseSignResponse(body: String): ApiResult<SignedUpload> =
            runCatching { Serializer.kotlinxSerializationJson.decodeFromString(SignResponse.serializer(), body) }
                .fold(
                    { ApiResult.Success(SignedUpload(it.attachmentId, it.uploadUrl, it.storagePath)) },
                    { ApiResult.Failure(ApiFailure.Unknown) },
                )

        internal fun parseDoneResponse(body: String): ApiResult<DoneTaskResult> {
            val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            val log = root?.get("log") as? JsonObject
            val task = root?.get("task") as? JsonObject
            return if (log != null && task != null) ApiResult.Success(DoneTaskResult(log, task)) else ApiResult.Failure(ApiFailure.Unknown)
        }

        /** `POST /tasks/{id}/done` errors: 400 validation, 404 not_found, 403 module_disabled (or a plain forbidden). */
        internal fun doneFailure(status: Int, code: String?): ApiFailure = when {
            code == "module_disabled" -> ApiFailure.ModuleDisabled
            code == "validation" || status == 400 -> ApiFailure.Validation
            code == "not_found" || status == 404 -> ApiFailure.NotFound
            code == "forbidden" || status == 403 -> ApiFailure.Forbidden
            else -> ApiFailure.Unknown
        }

        /** The API's own error code wins; with no parseable body the status decides. */
        internal fun signFailure(status: Int, code: String?): ApiFailure = when (code) {
            "module_disabled" -> ApiFailure.ModuleDisabled
            "forbidden" -> ApiFailure.Forbidden
            "validation" -> ApiFailure.Validation
            null -> when (status) {
                403 -> ApiFailure.Forbidden
                400 -> ApiFailure.Validation
                else -> ApiFailure.Unknown
            }
            else -> ApiFailure.Unknown
        }

        /** SQLSTATE 42501 (insufficient privilege) is what RLS raises for a non-owner. */
        internal fun updateHouseholdFailure(status: Int, sqlState: String?): ApiFailure =
            if (sqlState == "42501" || status == 403) ApiFailure.Forbidden else ApiFailure.Unknown

        /** ISO 8601 UTC with an explicit offset, which PostgREST accepts in `gt.` filters and `timestamptz` bodies. */
        private fun timestamp(now: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)): String =
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(now)

        private fun errorCode(body: String): String? =
            runCatching { lenient.decodeFromString(ErrorBody.serializer(), body).error?.code }.getOrNull()

        // CORE-03-api has not fixed its error code yet; the SQL raises `invalid_invite`. `not_found` and `gone`
        // are accepted so the pre-CORE-03 missing route (404 `not_found`) reads as an invalid code, like web.
        // Any other code, `validation` included, stays `Unknown`.
        internal fun acceptFailure(status: Int, code: String?): ApiFailure {
            if (code != null) return if (code in INVALID_CODES) ApiFailure.InvalidCode else ApiFailure.Unknown
            // No parseable error body (e.g. a bare proxy 404): fall back to the status.
            return if (status == 404 || status == 410) ApiFailure.InvalidCode else ApiFailure.Unknown
        }

        /** The API's own error code wins; with no parseable body (a bare proxy response) the status decides. */
        internal fun removeFailure(status: Int, code: String?): ApiFailure = when (code) {
            "last_owner" -> ApiFailure.LastOwner
            "forbidden" -> ApiFailure.Forbidden
            "not_found" -> ApiFailure.NotFound
            null -> when (status) {
                409 -> ApiFailure.LastOwner
                403 -> ApiFailure.Forbidden
                404 -> ApiFailure.NotFound
                else -> ApiFailure.Unknown
            }
            else -> ApiFailure.Unknown
        }

        private val INVALID_CODES = setOf("invalid_invite", "not_found", "gone")
    }
}
