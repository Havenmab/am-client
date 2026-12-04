package com.ljyh.mei.source.script

import android.content.Context
import com.google.common.util.concurrent.ListenableFuture
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.ljyh.mei.BuildConfig
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceResponseSizeException
import com.ljyh.mei.source.api.SourceRuntimeUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

data class ScriptInvocation(val result: JsonElement, val storage: Map<String, String>? = null)

/** No app objects or JavaScript interfaces are bound into the isolated QuickJS process. */
@Singleton
class ScriptRuntime @Inject constructor(@ApplicationContext private val context: Context) {
    internal val catalogCache = SourceCatalogCache()
    // The packaged engine runs independent bounded contexts in one isolated service.
    val supported: Boolean get() = QuickJsSandbox.isSupported()
    internal val concurrentExecutionSupported: Boolean get() = true
    internal val independentIsolateTerminationSupported: Boolean get() = true
    private val keepWarmState = MutableStateFlow(false)
    private val compatibilityRuntime by lazy { compatibilityAsset("runtime.js") + compatibilityAsset("crypto.js") }
    private val lxRuntime by lazy { compatibilityRuntime + compatibilityAsset("lx.js") }
    private val musicFreeRuntime by lazy {
        compatibilityRuntime + compatibilityAsset("musicfree-modules.js") + compatibilityAsset("musicfree.js")
    }

    init {
        sandboxScope.launch {
            keepWarmState.collectLatest { active ->
                sandboxes.setKeepWarm(
                    enabled = active,
                    create = if (supported) ({ QuickJsSandbox.createConnectedInstanceAsync(context.applicationContext) }) else null,
                    isClosed = { it.isClosed },
                )
            }
        }
    }

    /** Retains the isolated engine binding across active playback so background track preloads need not cold-bind. */
    fun setPlaybackKeepWarm(active: Boolean) {
        keepWarmState.value = active
    }

    suspend fun invoke(
        script: String,
        manifest: PluginManifest,
        operation: String,
        params: JsonObject,
        configuration: Map<String, String>,
        storage: Map<String, String>,
        network: ScriptNetworkPolicy,
        ensureCurrent: () -> Unit = {},
    ): ScriptInvocation = invoke(script, manifest, operation, params, configuration, storage,
        request = { network.request(it, ensureCurrent) }, ensureCurrent = ensureCurrent)

    internal suspend fun invoke(
        script: String, manifest: PluginManifest, operation: String, params: JsonObject,
        configuration: Map<String, String>, storage: Map<String, String>, network: ScriptNetworkPolicy,
        verifiedUserId: String?, readOnlyStorage: Boolean = false,
        phoneBindingCookies: NeteasePhoneBindingCookies? = null, ensureCurrent: () -> Unit = {},
    ): ScriptInvocation = invoke(script, manifest, operation, params, configuration, storage,
        request = { network.request(it, ensureCurrent, phoneBindingCookies) }, verifiedUserId = verifiedUserId,
        ensureCurrent = ensureCurrent, readOnlyStorage = readOnlyStorage)

    internal suspend fun invoke(
        script: String,
        manifest: PluginManifest,
        operation: String,
        params: JsonObject,
        configuration: Map<String, String>,
        storage: Map<String, String>,
        request: suspend (JsonObject) -> JsonObject,
        verifiedUserId: String? = null,
        readOnlyStorage: Boolean = false,
        ensureCurrent: () -> Unit = {},
    ): ScriptInvocation {
        ensureCurrent()
        if (!supported) throw SourceException(SourceErrorCode.UNSUPPORTED, "Source engine is unavailable")
        val resultLimit = scriptResultLimit(manifest, operation, params)
        var phase = ScriptRuntimePhase.CONNECTION
        var requestSent = false
        val traceLibrary = manifest.id == BundledSourceProvisioner.NETEASE_ID && operation in libraryTraceOperations
        val traceLogin = manifest.id == BundledSourceProvisioner.NETEASE_ID && operation == "feature.invoke" &&
            params.get("feature") == JsonPrimitive("login") && params.get("action") == JsonPrimitive("loginWithMobileSms")
        val phoneBindingAction = phoneBindingTraceAction(manifest.id, operation, params)
        val traceAccount = traceLogin || phoneBindingAction != null
        val traceRequests = traceLibrary || traceAccount
        val libraryVersion = manifest.version.takeIf { traceLibrary && libraryTraceVersion.matches(it) } ?: "unknown"
        val attempts = mutableListOf<String>()
        var requestLabel: String? = null
        var requestStage: String? = null
        var phoneBindingRequestSeen = false
        var response: JsonObject? = null
        var diagnostic: JsonElement? = null
        var pluginError = false
        fun sessionLabel(): String = when ((storage["sessionType"] ?: configuration["sessionType"])?.lowercase()) {
            "mobile" -> "mobile"
            "web" -> "web"
            else -> "unknown"
        }
        fun summarizeRequest(label: String): String = when {
            phoneBindingAction != null -> phoneBindingResponseSummary(label, response, requestStage)
            traceLogin -> loginResponseSummary(label, response, diagnostic)
            else -> libraryResponseSummary(label, response, diagnostic)
        }
        fun logRequestFailure(code: SourceErrorCode, kind: String, resultStage: String = "-") {
            if (!traceRequests) return
            requestLabel?.let { attempts += summarizeRequest(it) }
            if (attempts.isEmpty() && (traceAccount || diagnostic != null)) attempts += summarizeRequest("no-request")
            if (phoneBindingAction != null) {
                Timber.tag("ScriptRuntime").w(
                    "NetEase phone binding failure action=%s session=%s code=%s phase=%s kind=%s stage=%s attempts=[%s]",
                    phoneBindingAction, sessionLabel(), code, phase, kind, resultStage, attempts.joinToString(" -> "),
                )
                return
            }
            if (traceLogin) {
                Timber.tag("ScriptRuntime").w(
                    "NetEase SMS login failure code=%s phase=%s kind=%s attempts=[%s]",
                    code, phase, kind, attempts.joinToString(" -> "),
                )
                return
            }
            Timber.tag("ScriptRuntime").w(
                "NetEase library failure version=%s operation=%s session=%s code=%s phase=%s kind=%s attempts=[%s]",
                libraryVersion, operation, sessionLabel(), code, phase, kind, attempts.joinToString(" -> "),
            )
        }
        val memoryLimited = java.util.concurrent.atomic.AtomicBoolean(false)
        val terminated = CompletableDeferred<Unit>()
        return try {
            withTimeout(20_000) {
                invocationSlots.withPermit {
                    sandboxes.withSandbox(
                        create = { QuickJsSandbox.createConnectedInstanceAsync(context.applicationContext) },
                        isClosed = { it.isClosed },
                    ) { sandbox, shared ->
                        val invocationJob = currentCoroutineContext()[Job]
                        val guard = {
                            invocationJob?.ensureActive()
                            ensureCurrent()
                            if (terminated.isCompleted || shared.retired.isCompleted == true) {
                                throw SourceRuntimeUnavailableException(outcomeUnknown = requestSent)
                            }
                        }
                        guard()
                        phase = ScriptRuntimePhase.INITIALIZATION
                        val settings = QuickJsIsolateParameters().apply {
                            maxHeapSizeBytes = MAX_HEAP_BYTES
                            maxStackSizeBytes = MAX_STACK_BYTES
                            maxEvaluationReturnSizeBytes = resultLimit
                        }
                        sandbox.createIsolate(settings).use { isolate ->
                            isolate.addOnTerminatedCallback(java.util.concurrent.Executor { it.run() }) {
                                if (it.status == QuickJsTerminationInfo.STATUS_MEMORY_LIMIT_EXCEEDED) memoryLimited.set(true)
                                terminated.complete(Unit)
                                if (it.status == QuickJsTerminationInfo.STATUS_SANDBOX_DEAD) sandboxes.invalidate(shared)
                            }
                            guard()
                            phase = ScriptRuntimePhase.SCRIPT
                            withTimeout(3_000) { isolate.evaluateJavaScriptAsync(script + "\n;'loaded';").await() }
                            val gson = Gson()
                            val entropy = SecureRandom()
                            var state: JsonElement? = null
                            repeat(5) { hop ->
                                guard()
                                val pluginContext = newContext(manifest, configuration, storage, entropy, verifiedUserId, readOnlyStorage).apply {
                                    add("device", JsonObject().apply {
                                        addProperty("installationId", ScriptPlatformSdk.installationDeviceId(context, "script:${manifest.id}:default"))
                                        addProperty("resolution", context.resources.displayMetrics.let { "${it.widthPixels}x${it.heightPixels}" })
                                        addProperty("osVersion", android.os.Build.VERSION.RELEASE)
                                        addProperty("model", android.os.Build.MODEL)
                                        addProperty("brand", android.os.Build.BRAND)
                                        addProperty("processName", context.applicationInfo.processName ?: context.packageName)
                                        addProperty("pid", android.os.Process.myPid())
                                        addProperty("processEpoch", processEpoch)
                                        addProperty("buildId", android.os.Build.ID)
                                    })
                                }
                                val expression = if (response == null) {
                                    "__p[${gson.toJson(operation)}](${params},${pluginContext})"
                                } else {
                                    "__p.onResponse(${gson.toJson(operation)},${response},${state ?: "null"},${pluginContext})"
                                }
                                val invocation = """(function(){
                                    "use strict";
                                    const __p = typeof sourcePlugin !== "undefined" ? sourcePlugin : globalThis.sourcePlugin;
                                    if (!__p) throw new Error("Missing sourcePlugin");
                                    const __r = $expression;
                                    if (__r && typeof __r.then === "function") throw new Error("Use the host request protocol");
                                    return JSON.stringify(__r === undefined ? null : __r);
                                })()""".trimIndent()
                                guard()
                                phase = ScriptRuntimePhase.OPERATION
                                val raw = withTimeout(3_000) { isolate.evaluateJavaScriptAsync(invocation).await() }
                                guard()
                                phase = ScriptRuntimePhase.RESULT
                                val result = parseScriptResult(raw, resultLimit)
                                val envelope = result.takeIf(JsonElement::isJsonObject)?.asJsonObject
                                if (traceRequests) {
                                    diagnostic = envelope?.get("diagnostic")
                                    requestLabel?.let { attempts += summarizeRequest(it) }
                                    requestLabel = null
                                }
                                if (envelope?.has("request") == true) {
                                    if (hop == 4) throw SourceException(SourceErrorCode.PLUGIN, "Source request limit exceeded")
                                    guard()
                                    val frame = envelope.getAsJsonObject("request")
                                    val recovery = frame.get("errorResponse")?.let {
                                        if (!it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                                        it.asBoolean
                                    } ?: false
                                    phase = ScriptRuntimePhase.REQUEST
                                    requestSent = true
                                    if (traceRequests) {
                                        requestLabel = when {
                                            phoneBindingAction != null -> phoneBindingRequestLabel(frame)
                                            traceLogin -> loginRequestLabel(frame)
                                            else -> libraryRequestLabel(frame)
                                        }
                                        if (phoneBindingAction != null) {
                                            requestStage = phoneBindingRequestStage(requestLabel, envelope.get("state"))
                                            phoneBindingRequestSeen = phoneBindingRequestSeen || requestLabel != "other-route"
                                        }
                                        response = null
                                        diagnostic = null
                                    }
                                    response = try {
                                        requestWhileAlive(shared, terminated) { request(frame) }
                                    }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (error: SourceException) {
                                        val recovered = scriptErrorResponse(error, recovery) ?: throw error
                                        guard()
                                        recovered
                                    }
                                    guard()
                                    state = envelope.get("state")
                                } else {
                                    if (envelope?.has("error") == true) {
                                        val code = runCatching { SourceErrorCode.valueOf(envelope.get("error").asString) }.getOrDefault(SourceErrorCode.PLUGIN)
                                        pluginError = true
                                        if (!traceLibrary && phoneBindingAction == null && code == SourceErrorCode.INVALID_RESPONSE) {
                                            val action = params.get("action")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                                                ?.asString?.takeIf { candidate ->
                                                    operation == "feature.invoke" && manifest.features.values.any { candidate in it }
                                                }
                                            val status = response?.get("status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
                                            Timber.tag("ScriptRuntime").w(
                                                "Invalid source response plugin=%s version=%s operation=%s action=%s requests=%d httpStatus=%s",
                                                manifest.id, manifest.version, operation, action, hop, status,
                                            )
                                        }
                                        throw SourceException(code)
                                    }
                                    val updated = envelope?.getAsJsonObject("storage")?.let { values ->
                                        if (!manifest.permissions.storage) throw SourceException(SourceErrorCode.PLUGIN)
                                        if (values.size() > 64 || values.toString().toByteArray().size > 64 * 1024) {
                                            throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Source storage limit exceeded")
                                        }
                                        values.entrySet().associate { it.key to it.value.asString }
                                    }
                                    guard()
                                    if (traceLibrary && diagnostic != null) {
                                        val continuation = envelope?.get("result")?.takeIf(JsonElement::isJsonObject)?.asJsonObject
                                        if (continuation?.get("hostEffect")?.isJsonObject == true) {
                                            Timber.tag("ScriptRuntime").w(
                                                "NetEase library retry version=%s operation=%s attempts=[%s]",
                                                libraryVersion, operation, attempts.joinToString(" -> "),
                                            )
                                        }
                                    }
                                    val value = envelope?.get("result") ?: result
                                    if (traceAccount && value.isJsonObject) {
                                        val accountResult = value.asJsonObject
                                        if (accountResult.get("status") == JsonPrimitive("failed")) {
                                            val code = SourceErrorCode.entries.firstOrNull { accountResult.get("code") == JsonPrimitive(it.name) }
                                                ?: SourceErrorCode.UNAVAILABLE
                                            logRequestFailure(code, "failed-result")
                                        } else if (phoneBindingAction != null) {
                                            val stage = phoneBindingResultStage(accountResult)
                                            when {
                                                stage == "rejected" ->
                                                    logRequestFailure(SourceErrorCode.UNAVAILABLE, "business-rejection", stage)
                                                stage != null && (stage != "continue" || phoneBindingRequestSeen) ->
                                                    Timber.tag("ScriptRuntime").i(
                                                        "NetEase phone binding result action=%s session=%s stage=%s attempts=[%s]",
                                                        phoneBindingAction, sessionLabel(), stage, attempts.ifEmpty { listOf("no-request") }.joinToString(" -> "),
                                                    )
                                            }
                                        }
                                    }
                                    return@withSandbox ScriptInvocation(value, updated)
                                }
                            }
                            throw SourceException(SourceErrorCode.PLUGIN)
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            ensureCurrent()
            logRequestFailure(SourceErrorCode.TIMEOUT, "deadline")
            throw SourceException(SourceErrorCode.TIMEOUT)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: SourceException) {
            ensureCurrent()
            if (memoryLimited.get()) {
                logRequestFailure(SourceErrorCode.PLUGIN, "heap-limit")
                throw SourceException(SourceErrorCode.PLUGIN, outcomeUnknown = requestSent)
            }
            val kind = when {
                pluginError -> "plugin-error"
                error is SourceResponseSizeException -> "response-size-limit"
                else -> error.javaClass.simpleName
            }
            logRequestFailure(error.code, kind)
            if (!traceLibrary && error is SourceRuntimeUnavailableException) {
                Timber.tag("ScriptRuntime").w(
                    "Sandbox failure plugin=%s operation=%s code=%s phase=%s requestSent=%s kind=%s",
                    manifest.id, operation, error.code, phase, requestSent, error.javaClass.simpleName,
                )
            }
            throw error
        } catch (error: Exception) {
            ensureCurrent()
            var cause: Throwable = error
            repeat(8) { (cause as? java.util.concurrent.ExecutionException)?.cause?.let { cause = it } }
            if (resultLimit == MAX_CATALOG_RESULT_BYTES && cause is QuickJsEvaluationResultSizeLimitExceededException) {
                logRequestFailure(SourceErrorCode.INVALID_RESPONSE, "script-result-size-limit")
                throw SourceResponseSizeException()
            }
            val failure = scriptRuntimeFailure(error, phase, memoryLimited.get(), requestSent)
            logRequestFailure(failure.code, cause.javaClass.simpleName)
            if (!traceLibrary && failure.code in setOf(SourceErrorCode.UNAVAILABLE, SourceErrorCode.PLUGIN, SourceErrorCode.INVALID_RESPONSE)) {
                // Engine exception messages may contain script data. Record fixed metadata only.
                val kind = (error as? java.util.concurrent.ExecutionException)?.cause?.javaClass?.simpleName ?: error.javaClass.simpleName
                Timber.tag("ScriptRuntime").w(
                    "Sandbox failure plugin=%s operation=%s code=%s phase=%s requestSent=%s kind=%s",
                    manifest.id, operation, failure.code, phase, requestSent, kind,
                )
            }
            throw failure
        }
    }

    private suspend fun requestWhileAlive(
        lease: ScriptSandboxPool.Lease<QuickJsSandbox>,
        terminated: Deferred<Unit>,
        request: suspend () -> JsonObject,
    ): JsonObject = coroutineScope {
        val pending = async { request() }
        try {
            select {
                terminated.onAwait { throw SourceRuntimeUnavailableException(outcomeUnknown = true) }
                lease.retired.onAwait { throw SourceRuntimeUnavailableException(outcomeUnknown = true) }
                pending.onAwait { it }
            }
        } finally { pending.cancel() }
    }

    /** Uses the same isolated worker and transport boundary as a native source operation. */
    internal suspend fun invokeCompatibility(
        script: String,
        format: String,
        operation: String,
        params: JsonObject,
        configuration: Map<String, String>,
        request: (suspend (JsonObject) -> JsonObject)? = null,
        ensureCurrent: () -> Unit = {},
    ): JsonElement {
        ensureCurrent()
        if (!supported || operation !in compatibilityOperations) throw SourceException(SourceErrorCode.UNSUPPORTED)
        val inspection = operation == "inspect"
        val resultLimit = if (operation == "catalog.search") MAX_CATALOG_RESULT_BYTES else MAX_RESULT_BYTES
        val memoryLimited = java.util.concurrent.atomic.AtomicBoolean(false)
        val terminated = CompletableDeferred<Unit>()
        var phase = ScriptRuntimePhase.INITIALIZATION
        var requestSent = false
        return try {
            withTimeout(if (inspection) 6_000L else 20_000L) {
                val bootstrap = withContext(Dispatchers.IO) {
                    when (format) {
                        "lx" -> lxRuntime
                        "musicfree" -> musicFreeRuntime
                        else -> throw SourceException(SourceErrorCode.UNSUPPORTED)
                    }
                }
                val input = JsonObject().apply {
                    addProperty("source", script)
                    addProperty("operation", operation)
                    add("params", params)
                    add("configuration", Gson().toJsonTree(configuration))
                    params.get("scriptName")?.let { add("scriptName", it) }
                    addProperty("appVersion", BuildConfig.VERSION_NAME)
                    addProperty("entropy", Base64.getEncoder().encodeToString(
                        ByteArray(4_096).also(SecureRandom()::nextBytes)))
                }
                invocationSlots.withPermit {
                    phase = ScriptRuntimePhase.CONNECTION
                    sandboxes.withSandbox(
                        create = { QuickJsSandbox.createConnectedInstanceAsync(context.applicationContext) },
                        isClosed = { it.isClosed },
                    ) { sandbox, lease ->
                        val job = currentCoroutineContext()[Job]
                        val guard = {
                            job?.ensureActive()
                            ensureCurrent()
                            if (terminated.isCompleted || lease.retired.isCompleted == true) {
                                throw SourceRuntimeUnavailableException(outcomeUnknown = requestSent)
                            }
                        }
                        guard()
                        phase = ScriptRuntimePhase.INITIALIZATION
                        val settings = QuickJsIsolateParameters().apply {
                            maxHeapSizeBytes = MAX_HEAP_BYTES
                            maxStackSizeBytes = MAX_STACK_BYTES
                            maxEvaluationReturnSizeBytes = resultLimit
                        }
                        sandbox.createIsolate(settings).use { isolate ->
                            isolate.addOnTerminatedCallback(java.util.concurrent.Executor { it.run() }) {
                                if (it.status == QuickJsTerminationInfo.STATUS_MEMORY_LIMIT_EXCEEDED) memoryLimited.set(true)
                                terminated.complete(Unit)
                                if (it.status == QuickJsTerminationInfo.STATUS_SANDBOX_DEAD) sandboxes.invalidate(lease)
                            }
                            suspend fun evaluate(code: String): String {
                                guard()
                                return withTimeout(3_000) { isolate.evaluateJavaScriptAsync(code).await() }.also { guard() }
                            }
                            phase = ScriptRuntimePhase.SCRIPT
                            evaluate(bootstrap + "\n;'loaded';")
                            var turnId = 0
                            suspend fun turn(expression: String): String {
                                if (format != "lx") return evaluate(expression)
                                val call = "globalThis.__meiloxCompat.turn(${++turnId}"
                                return try {
                                    evaluate("$call, () => ($expression))")
                                } catch (_: QuickJsEvaluationFailedException) {
                                    // QuickJS-KT reports detached promise rejections after the command returns.
                                    // Recover its recorded result without replaying any requests or callbacks.
                                    evaluate("$call)")
                                }
                            }
                            phase = ScriptRuntimePhase.OPERATION
                            turn("globalThis.__meiloxCompat.start(${compatibilityJsonString(input)}), 'started'")
                            phase = ScriptRuntimePhase.RESULT
                            pumpCompatibility(lease, terminated, ::turn, request.takeUnless { inspection }, resultLimit) {
                                requestSent = true
                            }
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            ensureCurrent()
            throw SourceException(SourceErrorCode.TIMEOUT, "Compatibility source timed out during $format $operation $phase")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            ensureCurrent()
            if (memoryLimited.get()) throw SourceException(SourceErrorCode.PLUGIN, outcomeUnknown = requestSent)
            throw scriptRuntimeFailure(error, phase, requestSent = requestSent)
        }
    }

    private fun compatibilityAsset(name: String): String =
        context.assets.open("source-compatibility/$name").bufferedReader().use { "\n" + it.readText() + "\n" }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun pumpCompatibility(
        lease: ScriptSandboxPool.Lease<QuickJsSandbox>,
        terminated: Deferred<Unit>,
        evaluate: suspend (String) -> String,
        request: (suspend (JsonObject) -> JsonObject)?,
        resultLimit: Int,
        onRequest: () -> Unit,
    ): JsonElement = coroutineScope {
        val pending = mutableMapOf<Int, Deferred<Result<JsonObject>>>()
        var requests = 0
        var permissionFailure: SourceException? = null
        try {
            repeat(96) {
                val call = parseScriptResult(evaluate("globalThis.__meiloxCompat.step()"), resultLimit)
                    .takeIf(JsonElement::isJsonObject)?.asJsonObject ?: invalidCompatibilityResult()
                call.get("result")?.let { result ->
                    if (result.isJsonNull) permissionFailure?.let { throw it }
                    return@coroutineScope boundedCompatibilityResult(result)
                }
                call.get("error")?.let { raw ->
                    val code = runCatching { SourceErrorCode.valueOf(raw.asString) }.getOrDefault(SourceErrorCode.PLUGIN)
                    throw permissionFailure ?: SourceException(code)
                }

                val cancelled = call.getAsJsonArray("cancelled") ?: invalidCompatibilityResult()
                val network = call.getAsJsonArray("network") ?: invalidCompatibilityResult()
                if (network.size() > 4 || cancelled.size() > 4) invalidCompatibilityResult()
                cancelled.forEach { id -> pending.remove(id.asInt)?.cancel() }
                if (network.size() > 0 && request == null) throw SourceException(SourceErrorCode.PERMISSION_DENIED)
                network.forEach { task ->
                    if (++requests > 16 || pending.size >= 4) throw SourceException(SourceErrorCode.PLUGIN)
                    val item = task.asJsonObject
                    val id = item.get("id").asInt
                    if (id <= 0 || id in pending) invalidCompatibilityResult()
                    val options = item.getAsJsonObject("options") ?: invalidCompatibilityResult()
                    val timeout = options.get("timeout")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.asLong?.takeIf { it > 0 }?.coerceAtMost(15_000) ?: 15_000L
                    val frame = compatibilityRequest(options)
                    onRequest()
                    pending[id] = async {
                        try {
                            Result.success(withTimeoutOrNull(timeout) { checkNotNull(request).invoke(frame) }
                                ?: JsonObject().apply { addProperty("error", SourceErrorCode.TIMEOUT.name) })
                        } catch (error: SourceException) {
                            if (error.code == SourceErrorCode.PERMISSION_DENIED) Result.failure(error)
                            else Result.success(scriptErrorResponse(error, allowed = true) ?: throw error)
                        }
                    }
                }

                val delay = call.get("delay")?.takeUnless { it.isJsonNull }?.asLong?.coerceIn(0, 20_000)
                if (delay == null && pending.isEmpty()) throw SourceException(SourceErrorCode.PLUGIN)
                val next = select<Pair<Int, Result<JsonObject>>?> {
                    terminated.onAwait { throw SourceRuntimeUnavailableException(outcomeUnknown = requests > 0) }
                    lease.retired.onAwait { throw SourceRuntimeUnavailableException(outcomeUnknown = requests > 0) }
                    if (delay != null) onTimeout(delay) { null }
                    pending.forEach { (id, job) -> job.onAwait { id to it } }
                }
                if (next != null) {
                    val (id, outcome) = next
                    pending.remove(id)
                    val response = outcome.getOrElse { error ->
                        val denial = error as SourceException
                        permissionFailure = ScriptNetworkPolicy.preferredCompatibilityFailure(permissionFailure, denial)
                        JsonObject().apply { addProperty("error", denial.code.name) }
                    }
                    evaluate("globalThis.__meiloxCompat.resume($id,${compatibilityJsonString(response)}), 'resumed'")
                } else evaluate("globalThis.__meiloxCompat.tick(), 'elapsed'")
            }
            throw SourceException(SourceErrorCode.PLUGIN)
        } finally { pending.values.forEach { it.cancel() } }
    }

    companion object {
        const val MAX_HEAP_BYTES = 32L * 1024 * 1024
        internal const val MAX_STACK_BYTES = 1024L * 1024
        const val MAX_CATALOG_RESULT_BYTES = 2 * 1024 * 1024
        const val MAX_RESULT_BYTES = 256 * 1024
        const val SECURE_RANDOM_BYTES = 256
        internal const val MAX_CONCURRENT_INVOCATIONS = 4
        private val invocationSlots = Semaphore(MAX_CONCURRENT_INVOCATIONS)
        private val connections = ScriptConnectionGate()
        private val sandboxScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val sandboxes = ScriptSandboxPool<QuickJsSandbox>(connections, sandboxScope)
        private val processEpoch = java.util.UUID.randomUUID().toString()

        internal fun newContext(
            manifest: PluginManifest,
            configuration: Map<String, String>,
            storage: Map<String, String>,
            entropy: SecureRandom = SecureRandom(),
            verifiedUserId: String? = null,
            readOnlyStorage: Boolean = false,
        ): JsonObject = JsonObject().apply {
            val gson = Gson()
            add("account", JsonObject().apply { verifiedUserId?.let { addProperty("userId", it) } })
            addProperty("apiVersion", manifest.apiVersion)
            if (readOnlyStorage) addProperty("readOnlyStorage", true)
            add("config", gson.toJsonTree(configuration))
            add("storage", gson.toJsonTree(storage.takeIf { manifest.permissions.storage }.orEmpty()))
            addProperty("secureRandomBase64", Base64.getEncoder().encodeToString(
                ByteArray(SECURE_RANDOM_BYTES).also(entropy::nextBytes)))
        }
    }
}

private val compatibilityOperations = setOf("inspect", "catalog.search", "catalog.track", "playback.resolve")
private val compatibilityJson = GsonBuilder().disableHtmlEscaping().create()

// Keep arbitrary JSON keys as data when delivering host input to an isolate.
private fun compatibilityJsonString(value: JsonObject): String = compatibilityJson.toJson(value.toString())

private fun invalidCompatibilityResult(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE)

/** Foreign code can request ordinary HTTP but cannot submit native SDK or host-effect fields. */
private fun compatibilityRequest(options: JsonObject): JsonObject = JsonObject().apply {
    for (key in listOf("url", "method", "body", "bodyEncoding", "responseEncoding")) {
        val value = options.get(key)?.takeUnless { it.isJsonNull }
        if (value == null && key != "url") continue
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isString) invalidCompatibilityResult()
        add(key, value)
    }
    options.get("headers")?.takeUnless { it.isJsonNull }?.let { headers ->
        if (!headers.isJsonObject || headers.asJsonObject.entrySet().any { (_, value) ->
                !value.isJsonPrimitive || !value.asJsonPrimitive.isString
            }) invalidCompatibilityResult()
        add("headers", headers)
    }
}

private fun boundedCompatibilityResult(value: JsonElement): JsonElement {
    val pending = ArrayDeque<Pair<JsonElement, Int>>()
    pending.add(value to 0)
    var nodes = 0
    while (pending.isNotEmpty()) {
        val (item, depth) = pending.removeLast()
        if (depth > 64 || ++nodes > 65_536) invalidCompatibilityResult()
        if (item.isJsonObject) item.asJsonObject.entrySet().forEach { pending.add(it.value to depth + 1) }
        else if (item.isJsonArray) item.asJsonArray.forEach { pending.add(it to depth + 1) }
    }
    return value
}

private val libraryTraceOperations = setOf(
    "library.likedTracks", "library.createdPlaylists", "library.savedPlaylists", "catalog.tracks",
)
private val libraryTraceVersion = Regex("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}")
private val libraryTraceHosts = setOf("music.163.com", "interface.music.163.com", "interface3.music.163.com")
private val libraryTracePaths = setOf(
    "/weapi/user/playlist", "/weapi/user/playlist/create", "/weapi/user/playlist/collect",
    "/eapi/user/playlist", "/eapi/user/playlist/create", "/eapi/user/playlist/collect",
    "/eapi/w/nuser/account/get", "/eapi/nuser/account/get", "/api/v6/playlist/detail", "/api/v3/song/detail",
)
private val libraryTraceReasons = setOf(
    "invalid-json", "invalid-envelope", "missing-api-code", "invalid-api-code", "api-error", "invalid-library-cursor",
    "invalid-playlist-data", "missing-playlist-list", "invalid-playlist-list", "empty-playlist-page",
    "missing-playlist-detail", "playlist-id-mismatch", "missing-track-index", "invalid-track-index",
    "invalid-track-ids", "invalid-song-list",
)

internal fun libraryRequestLabel(frame: JsonObject): String {
    val url = frame.get("url")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.toHttpUrlOrNull()
    return if (url != null && url.host in libraryTraceHosts && url.encodedPath in libraryTracePaths) {
        "${url.host}${url.encodedPath}"
    } else "other-route"
}

internal fun libraryResponseSummary(label: String, response: JsonObject?, diagnostic: JsonElement?): String {
    val status = response?.get("status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toIntOrNull()?.takeIf { it in 100..599 }
    val body = response?.get("body")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    val shape = when (body?.firstOrNull { !it.isWhitespace() }) {
        null -> if (body == null) "none" else "empty"
        '{' -> "object"
        '[' -> "array"
        '<' -> "markup"
        else -> "other"
    }
    val details = diagnostic?.takeIf(JsonElement::isJsonObject)?.asJsonObject
    val reason = details?.get("reason")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it in libraryTraceReasons }
    val apiCode = details?.get("apiCode")?.takeIf { reason != null && it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toIntOrNull()?.takeIf { it in 0..99_999 }
    return "$label http=${status ?: "-"} body=$shape chars=${body?.length ?: 0} apiCode=${apiCode ?: "-"} reason=${reason ?: "-"}"
}

internal fun loginRequestLabel(frame: JsonObject): String {
    val url = frame.get("url")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.toHttpUrlOrNull() ?: return "other-route"
    val route = "${url.host}${url.encodedPath}"
    return when (route) {
        "sdk.reg.163.com/uns/sdk/app/v1/ini" -> "urs-init"
        "sdk.reg.163.com/uns/sdk/login/mob/sms/v1/login" -> "urs-verify"
        "sdk.reg.163.com/uns/sdk/login/mob/sms/v1/check" -> "urs-check"
        "interface3.music.163.com/eapi/middle/device-info/get" -> "device-registry"
        "interface3.music.163.com/eapi/login/cellphone" -> "mobile-login"
        else -> "other-route"
    }
}

internal fun loginResponseSummary(label: String, response: JsonObject?, diagnostic: JsonElement?): String {
    val httpStatus = traceNumericCode(response?.get("status"), 100..599)
    val diagnosticCode = diagnostic?.takeIf(JsonElement::isJsonObject)?.asJsonObject?.get("apiCode")
    val payload = if (label == "other-route") null else traceResponseBody(response)
    val code = payload?.get("code")?.takeUnless(JsonElement::isJsonNull)
        ?: payload?.get("result")?.takeIf { label.startsWith("urs-") }
    val apiCode = traceNumericCode(diagnosticCode, 0..99_999) ?: traceNumericCode(code, 0..99_999, allowString = true)
    return "$label http=${httpStatus ?: "-"} apiCode=${apiCode ?: "-"}"
}

internal fun phoneBindingTraceAction(pluginId: String, operation: String, params: JsonObject): String? {
    if (pluginId != BundledSourceProvisioner.NETEASE_ID || operation != "feature.invoke" ||
        params.get("feature") != JsonPrimitive("security")) return null
    return when (params.get("action")) {
        JsonPrimitive("beginPhoneBinding") -> "beginPhoneBinding"
        JsonPrimitive("sendPhoneBindingCode") -> "sendPhoneBindingCode"
        JsonPrimitive("submitPhoneBindingCode") -> "submitPhoneBindingCode"
        JsonPrimitive("confirmPhoneBinding") -> "confirmPhoneBinding"
        else -> null
    }
}

private val phoneBindingTraceRoutes = mapOf(
    "/eapi/user/binding/cellphone" to "phone-status",
    "/eapi/user/bindorunbind/safecheck" to "phone-safecheck",
    "/eapi/feedback/account/cellphone/replace/check" to "phone-replace-check",
    "/eapi/middle/captcha/sent/v1" to "phone-send",
    "/eapi/feedback/account/cellphone/replace" to "phone-replace",
)
private val phoneBindingInputStages = setOf("old", "new", "confirm")
private val phoneBindingOutputStages = phoneBindingInputStages + setOf("complete", "blocked", "expired", "rejected")
private val phoneBindingSecurityCookieNames = listOf("NMCID", "NMDI", "NMTID", "MUSIC_U", "MUSIC_A", "__csrf")

internal fun phoneBindingRequestLabel(frame: JsonObject): String {
    if (frame.get("method") != JsonPrimitive("POST")) return "other-route"
    val url = frame.get("url")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.toHttpUrlOrNull()
    return url?.let { phoneBindingHttpRoute(it, "POST") } ?: "other-route"
}

internal fun phoneBindingHttpRoute(url: HttpUrl, method: String): String? =
    if (method == "POST" && url.isHttps && url.host == "interface3.music.163.com" && url.port == 443)
        phoneBindingTraceRoutes[url.encodedPath]
    else null

internal fun phoneBindingRequestStage(label: String?, state: JsonElement?): String? {
    if (label != "phone-send" && label != "phone-replace") return null
    val flow = state?.takeIf(JsonElement::isJsonObject)?.asJsonObject?.get("phoneBindingFlow")
        ?.takeIf(JsonElement::isJsonObject)?.asJsonObject
    return flow?.get("stage")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it in phoneBindingInputStages }
}

internal fun phoneBindingResultStage(result: JsonObject): String? {
    val stage = result.get("stage")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    return when {
        stage == "old" && result.get("reason") == JsonPrimitive("missingVerification") -> "old-missing-verification"
        stage == "old" && result.get("status") == JsonPrimitive("sent") -> "old-sent"
        stage == "new" && result.get("status") == JsonPrimitive("sent") -> "new-sent"
        stage != null && stage in phoneBindingOutputStages -> stage
        result.get("hostEffect")?.isJsonObject == true -> "continue"
        else -> null
    }
}

internal fun phoneBindingResponseSummary(label: String, response: JsonObject?, requestStage: String? = null): String {
    if (label == "no-request") return "no-request"
    if (label !in phoneBindingTraceRoutes.values) return "other-route"

    val status = traceNumericCode(response?.get("status"), 100..599)
    val payload = traceResponseBody(response)
    val code = traceNumericCode(payload?.get("code"), 0..99_999)
    val cookies = response?.get("setCookies")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
    val knownNames = cookies?.mapNotNullTo(mutableSetOf()) { header ->
        header.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?.substringBefore(';')?.substringBefore('=', "")?.trim()
            ?.takeIf { it in phoneBindingSecurityCookieNames }
    }.orEmpty()
    val names = phoneBindingSecurityCookieNames.filter { it in knownNames }.joinToString(",")
    val stage = requestStage?.takeIf {
        (label == "phone-send" || label == "phone-replace") && it in phoneBindingInputStages
    }?.let { " requestStage=$it" }.orEmpty()
    val sent = traceNumericCode(response?.get("flowCookiesSent"), 0..32)
    val saved = traceNumericCode(response?.get("flowCookiesSaved"), 0..32)
    val continuity = if (sent != null && saved != null) " flowCookiesSent=$sent flowCookiesSaved=$saved" else ""
    val prefix = "$label$stage http=${status ?: "-"} apiCode=${code ?: "-"} setCookies=${cookies?.size() ?: "-"} cookieNames=[$names]$continuity"
    if (label != "phone-replace" || payload == null) return prefix

    val data = payload.get("data")?.takeUnless(JsonElement::isJsonNull) ?: payload
    val fields = data.takeIf(JsonElement::isJsonObject)?.asJsonObject
    val phoneCheck = fields?.get("phoneCheckResult")?.takeIf(JsonElement::isJsonObject)?.asJsonObject
    return "$prefix replaceResult=${traceFieldType(fields?.get("replaceResult"))} " +
        "phoneCheckResult.exist=${traceFieldType(phoneCheck?.get("exist"))}"
}

private fun traceNumericCode(value: JsonElement?, range: IntRange, allowString: Boolean = false): Int? =
    value?.takeIf { it.isJsonPrimitive && (it.asJsonPrimitive.isNumber || allowString && it.asJsonPrimitive.isString) }
        ?.asString?.toIntOrNull()?.takeIf { it in range }

private fun traceResponseBody(response: JsonObject?): JsonObject? =
    response?.get("body")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it.length <= 65_536 }
        ?.let { body -> runCatching { JsonParser.parseString(body) }.getOrNull()?.takeIf(JsonElement::isJsonObject)?.asJsonObject }

private fun traceFieldType(value: JsonElement?): String = when {
    value == null -> "missing"
    value.isJsonNull -> "null"
    value.isJsonObject -> "object"
    value.isJsonArray -> "array"
    value.asJsonPrimitive.isBoolean -> "boolean"
    value.asJsonPrimitive.isNumber -> "number"
    else -> "string"
}

internal fun scriptResultLimit(manifest: PluginManifest, operation: String, parameters: JsonObject): Int {
    val bulk = operation in manifest.capabilities && (operation == "playlist.get" || operation == "album.get" || operation == "catalog.tracks" ||
        operation == "library.likedTracks" && parameters.get("metadataOnly")?.let {
            it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
        } == true)
    return if (bulk) ScriptRuntime.MAX_CATALOG_RESULT_BYTES else ScriptRuntime.MAX_RESULT_BYTES
}

internal fun parseScriptResult(raw: String, maximumBytes: Int = ScriptRuntime.MAX_RESULT_BYTES): JsonElement {
    if (maximumBytes !in setOf(ScriptRuntime.MAX_RESULT_BYTES, ScriptRuntime.MAX_CATALOG_RESULT_BYTES)) {
        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
    if (raw.toByteArray(Charsets.UTF_8).size > maximumBytes) {
        if (maximumBytes == ScriptRuntime.MAX_CATALOG_RESULT_BYTES) throw SourceResponseSizeException()
        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
    val result = JsonParser.parseString(raw)
    val envelope = result.takeIf(JsonElement::isJsonObject)?.asJsonObject
    val returned = envelope?.get("result") ?: result
    val hostEffect = returned.takeIf(JsonElement::isJsonObject)?.asJsonObject?.has("hostEffect") == true
    if ((envelope?.has("request") == true || hostEffect) && raw.toByteArray(Charsets.UTF_8).size > ScriptRuntime.MAX_RESULT_BYTES) {
        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
    if (envelope?.get("request")?.takeIf(JsonElement::isJsonObject)
            ?.asJsonObject?.has("cache") == true) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    for (key in listOf("state", "storage")) envelope?.get(key)?.let { state ->
        val pending = ArrayDeque<Pair<JsonElement, Int>>()
        pending.add(state to 0)
        var nodes = 0
        while (pending.isNotEmpty()) {
            val (value, depth) = pending.removeLast()
            if (depth > 64 || ++nodes > 65_536) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
            if (value.isJsonObject) value.asJsonObject.entrySet().forEach { pending.add(it.value to depth + 1) }
            else if (value.isJsonArray) value.asJsonArray.forEach { pending.add(it to depth + 1) }
        }
        if (state.toString().toByteArray(Charsets.UTF_8).size > 65_536) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
    return result
}

internal fun scriptErrorResponse(error: SourceException, allowed: Boolean): JsonObject? {
    if (!allowed) return null
    val code = when {
        error is SourceResponseSizeException -> "RESPONSE_TOO_LARGE"
        error.code in setOf(SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT) -> error.code.name
        else -> return null
    }
    return JsonObject().apply { addProperty("status", 0); addProperty("body", ""); addProperty("error", code) }
}

internal enum class ScriptRuntimePhase { CONNECTION, INITIALIZATION, SCRIPT, OPERATION, RESULT, REQUEST }

/** Runtime availability is separate from script/resource/permission failures. */
internal fun scriptRuntimeFailure(error: Throwable, phase: ScriptRuntimePhase,
    memoryLimited: Boolean = false, requestSent: Boolean = false): SourceException {
    var cause = error
    repeat(8) {
        val next = (cause as? java.util.concurrent.ExecutionException)?.cause
        if (next != null && next !== cause) cause = next
    }
    if (cause is CancellationException) throw cause as CancellationException
    if (cause is SourceException) return cause as SourceException
    val memoryFailure = memoryLimited || cause is QuickJsMemoryLimitExceededException
    val code = when {
        memoryFailure -> SourceErrorCode.PLUGIN
        cause is QuickJsTimeoutException -> SourceErrorCode.TIMEOUT
        cause is QuickJsEvaluationResultSizeLimitExceededException -> SourceErrorCode.INVALID_RESPONSE
        cause is QuickJsSandboxUnsupportedException -> SourceErrorCode.UNSUPPORTED
        cause is ScriptConnectionCloseException -> SourceErrorCode.UNAVAILABLE
        cause is QuickJsEvaluationFailedException -> if (phase == ScriptRuntimePhase.SCRIPT) SourceErrorCode.PLUGIN else SourceErrorCode.INVALID_RESPONSE
        phase in setOf(ScriptRuntimePhase.RESULT, ScriptRuntimePhase.REQUEST) &&
            cause !is QuickJsException && cause !is android.os.RemoteException -> SourceErrorCode.INVALID_RESPONSE
        else -> SourceErrorCode.UNAVAILABLE
    }
    return if (code == SourceErrorCode.UNAVAILABLE) SourceRuntimeUnavailableException(outcomeUnknown = requestSent)
    else SourceException(code, outcomeUnknown = requestSent && memoryFailure)
}

/** A cancelled caller retires its late binding before another acquisition proceeds. */
internal class ScriptConnectionGate {
    private val acquisition = Mutex()
    private var retirement: CompletableDeferred<Unit>? = null

    suspend fun <T : AutoCloseable> connect(create: () -> ListenableFuture<T>): ScriptConnectionLease<T> = acquisition.withLock {
        retirement?.await()
        val settled = CompletableDeferred<Unit>()
        retirement = settled
        val connection = try { create() } catch (error: Throwable) { settled.complete(Unit); throw error }
        suspendCancellableCoroutine<ScriptConnectionLease<T>> { continuation ->
            // Keep the listener alive if cancellation races the isolated service connection
            // and block later acquisitions until a late result has actually been closed.
            connection.addListener({
                try {
                    val lease = ScriptConnectionLease(connection.get()) { failure ->
                        if (failure == null) settled.complete(Unit) else settled.completeExceptionally(failure)
                    }
                    continuation.resume(lease) { _, abandoned, _ ->
                        runCatching { abandoned.close() }
                    }
                } catch (error: Exception) {
                    settled.complete(Unit)
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }, java.util.concurrent.Executor { it.run() })
        }
    }
}

/** The binding remains leased until its single close has proven retirement successful. */
internal class ScriptConnectionLease<T : AutoCloseable>(val value: T, private val retire: (Throwable?) -> Unit) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { value.close() }
        catch (_: Throwable) {
            // Do not expose framework exception text or retry a partially completed unbind.
            val failure = ScriptConnectionCloseException()
            retire(failure)
            throw failure
        }
        retire(null)
    }
}

private class ScriptConnectionCloseException : Exception("Sandbox retirement failed")


/** Shares one engine binding without holding its lifecycle mutex during JavaScript or HTTP. */
internal class ScriptSandboxPool<T : AutoCloseable>(
    private val connections: ScriptConnectionGate,
    private val scope: CoroutineScope,
    private val idleTimeoutMs: Long = 15_000,
) {
    /** Only connection setup may be retried, before the invocation has executed any plugin code. */
    suspend fun <R> withSandbox(
        create: () -> ListenableFuture<T>,
        isClosed: (T) -> Boolean,
        block: suspend (T, Lease<T>) -> R,
    ): R {
        repeat(2) { attempt ->
            val lease = try {
                acquire(create)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (attempt != 0 ||
                    scriptRuntimeFailure(error, ScriptRuntimePhase.CONNECTION) !is SourceRuntimeUnavailableException
                ) throw error
                Timber.tag("ScriptRuntime").w("Retrying sandbox connection attempt=2")
                delay(250)
                return@repeat
            }
            try {
                if (!isClosed(lease.value)) return block(lease.value, lease)
                invalidate(lease)
            } finally {
                if (isClosed(lease.value)) invalidate(lease)
                withContext(NonCancellable) { release(lease) }
            }
            if (attempt == 0) {
                Timber.tag("ScriptRuntime").w("Retrying closed sandbox connection attempt=2")
                delay(250)
            }
        }
        throw QuickJsSandboxDeadException()
    }

    internal class Entry<T : AutoCloseable>(val connection: ScriptConnectionLease<T>) {
        val retired = CompletableDeferred<Unit>()
        var references = 0
        var idle: Job? = null
    }

    class Lease<T : AutoCloseable> internal constructor(internal val entry: Entry<T>) {
        internal val released = java.util.concurrent.atomic.AtomicBoolean(false)
        val value: T get() = entry.connection.value
        val retired: Deferred<Unit> get() = entry.retired
    }

    private val lifecycle = Mutex()
    private var current: Entry<T>? = null
    private var pending: Opening<T>? = null
    private var keepWarm = false

    suspend fun setKeepWarm(
        enabled: Boolean,
        create: (() -> ListenableFuture<T>)? = null,
        isClosed: ((T) -> Boolean)? = null,
    ) {
        var shouldPrewarm = false
        lifecycle.withLock {
            keepWarm = enabled
            val entry = current
            if (enabled) {
                entry?.idle?.cancel()
                if (entry != null) entry.idle = null
                if ((entry == null || entry.retired.isCompleted || (isClosed != null && isClosed(entry.connection.value))) &&
                    pending == null && create != null
                ) {
                    shouldPrewarm = true
                }
            } else if (entry != null && entry.references == 0 && !entry.retired.isCompleted && entry.idle == null) {
                scheduleIdleRetirement(entry)
            }
        }
        if (shouldPrewarm && create != null) {
            try {
                val lease = acquire(create)
                withContext(NonCancellable) {
                    if (isClosed?.invoke(lease.value) == true) invalidate(lease)
                    release(lease)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Normal invocation retries handle transient connection errors when needed.
            }
        }
    }

    private class Opening<T : AutoCloseable> {
        val ready = CompletableDeferred<Entry<T>>()
        val claimed = CompletableDeferred<Unit>()
        lateinit var job: Job
        var waiters = 0
    }

    suspend fun acquire(create: () -> ListenableFuture<T>): Lease<T> {
        val opening = lifecycle.withLock {
            current?.takeIf { it.retired.isCompleted }?.let {
                current = null
                it.idle?.cancel()
                it.connection.close()
            }
            current?.let { entry ->
                entry.idle?.cancel()
                entry.idle = null
                entry.references++
                return Lease(entry)
            }
            (pending ?: opening(create).also { pending = it }).also { it.waiters++ }
        }
        opening.job.start()
        try {
            val entry = opening.ready.await()
            return lifecycle.withLock {
                check(!entry.retired.isCompleted) { "Sandbox binding was retired" }
                if (!opening.claimed.isCompleted) {
                    current = entry
                    if (pending === opening) pending = null
                    opening.claimed.complete(Unit)
                }
                entry.idle?.cancel()
                entry.idle = null
                entry.references++
                Lease(entry)
            }
        } finally {
            withContext(NonCancellable) {
                val abandoned = lifecycle.withLock {
                    opening.waiters--
                    if (opening.waiters == 0 && !opening.claimed.isCompleted) {
                        if (pending === opening) pending = null
                        true
                    } else false
                }
                if (abandoned) opening.job.cancel()
            }
        }
    }

    private fun opening(create: () -> ListenableFuture<T>): Opening<T> = Opening<T>().also { opening ->
        opening.job = scope.launch(start = CoroutineStart.LAZY) {
            var connection: ScriptConnectionLease<T>? = null
            try {
                connection = connections.connect(create)
                opening.ready.complete(Entry(connection))
                opening.claimed.await()
            } catch (cancelled: CancellationException) {
                opening.ready.completeExceptionally(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                opening.ready.completeExceptionally(error)
            } finally {
                if (!opening.claimed.isCompleted) runCatching { connection?.close() }
            }
        }
    }

    suspend fun release(lease: Lease<T>) = lifecycle.withLock {
        if (!lease.released.compareAndSet(false, true)) return@withLock
        val entry = lease.entry
        check(entry.references > 0)
        entry.references--
        if (entry.references == 0 && current === entry && !entry.retired.isCompleted && !keepWarm) {
            scheduleIdleRetirement(entry)
        }
    }

    private fun scheduleIdleRetirement(entry: Entry<T>) {
        entry.idle?.cancel()
        entry.idle = scope.launch {
            try {
                delay(idleTimeoutMs)
                lifecycle.withLock {
                    if (!keepWarm && current === entry && entry.references == 0) {
                        current = null
                        entry.retired.complete(Unit)
                        entry.connection.close()
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Throwable) {
                // ScriptConnectionGate keeps a failed retirement closed to new bindings.
            }
        }
    }

    fun invalidate(lease: Lease<T>) {
        val entry = lease.entry
        if (!entry.retired.complete(Unit)) return
        // Framework callbacks may hold isolate locks. Retire outside their call stack.
        scope.launch {
            try {
                lifecycle.withLock {
                    if (current === entry) current = null
                    entry.idle?.cancel()
                    entry.connection.close()
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Throwable) {
                // A failed close poisons the connection gate rather than risking another binding.
            }
        }
    }
}
