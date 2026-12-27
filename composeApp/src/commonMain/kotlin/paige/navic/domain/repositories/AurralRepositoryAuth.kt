package paige.navic.domain.repositories

import paige.navic.data.remote.aurral.*

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import paige.navic.domain.manager.PreferenceManager

internal class AurralRepositoryAuth(
	private val preferenceManager: PreferenceManager,
	private val apiClient: AurralApiClient
) {
	private val sessionMutex = Mutex()
	private var authenticatedHeadersCache: AurralAuthenticatedHeadersCacheEntry? = null
	private var replacedAuthorization: String? = null

	init {
		(apiClient as? KtorAurralApiClient)?.onBearerRejected = ::recoverRejectedBearer
	}

	suspend fun apiRequestHeaders(baseUrl: String): Map<String, String> =
		sessionMutex.withLock { requestHeadersLocked(baseUrl) }

	private fun cacheKey(baseUrl: String): String = aurralAuthenticatedHeadersCacheKey(
		baseUrl = baseUrl,
		username = preferenceManager.aurralUsername.trim(),
		password = preferenceManager.aurralPassword.trim(),
		fallbackHeaders = preferenceManager.aurralRequestHeadersMap()
	)

	private suspend fun recoverRejectedBearer(url: String, authorization: String, retry: Boolean): String? =
		sessionMutex.withLock {
			val baseUrl = configuredAurralBaseUrl(preferenceManager.aurralBaseUrl) ?: return@withLock null
			if (aurralRequestHeadersForUrl(baseUrl, url, mapOf("Authorization" to authorization)).isEmpty()) {
				return@withLock null
			}
			val cached = authenticatedHeadersCache?.takeIf { it.key == cacheKey(baseUrl) } ?: return@withLock null
			val current = cached.headers["Authorization"] ?: return@withLock null
			if (retry && replacedAuthorization == authorization && current != authorization) return@withLock current
			if (current != authorization) return@withLock null
			authenticatedHeadersCache = null
			replacedAuthorization = null
			if (!retry) return@withLock null
			val refreshed = requestHeadersLocked(baseUrl)["Authorization"]
				?.takeIf { it.startsWith("Bearer ") && it != authorization }
			if (refreshed != null) replacedAuthorization = authorization
			else authenticatedHeadersCache = null
			refreshed
		}

	private suspend fun requestHeadersLocked(baseUrl: String): Map<String, String> {
		val fallbackHeaders = preferenceManager.aurralRequestHeadersMap()
		val username = preferenceManager.aurralUsername.trim().takeIf { it.isNotEmpty() }
			?: return fallbackHeaders
		val password = preferenceManager.aurralPassword.trim().takeIf { it.isNotEmpty() }
			?: return fallbackHeaders
		val cacheKey = aurralAuthenticatedHeadersCacheKey(
			baseUrl = baseUrl,
			username = username,
			password = password,
			fallbackHeaders = fallbackHeaders
		)
		authenticatedHeadersCache?.takeIf { it.key == cacheKey }?.let { return it.headers }
		authenticatedHeadersCache = null
		replacedAuthorization = null
		val bearerHeaders = aurralBearerAuthHeaders(login(baseUrl, fallbackHeaders, username, password))
		if (cacheKey != cacheKey(baseUrl) || configuredAurralBaseUrl(preferenceManager.aurralBaseUrl) != baseUrl) {
			return emptyMap()
		}
		if (bearerHeaders.isNotEmpty()) {
			authenticatedHeadersCache = AurralAuthenticatedHeadersCacheEntry(
				key = cacheKey,
				headers = bearerHeaders
			)
			return bearerHeaders
		}
		return fallbackHeaders
	}

	fun bearerTokenFromHeaders(requestHeaders: Map<String, String>): String? {
		val authorization = requestHeaders.entries.firstOrNull { (key, _) ->
			key.equals("Authorization", ignoreCase = true)
		}?.value?.trim().orEmpty()
		return authorization
			.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
			?.drop("Bearer ".length)
			?.trim()
			?.takeIf { it.isNotEmpty() }
	}

	suspend fun loginSessionToken(
		baseUrl: String,
		requestHeaders: Map<String, String>
	): String? {
		val username = preferenceManager.aurralUsername.trim().takeIf { it.isNotEmpty() }
			?: return null
		val password = preferenceManager.aurralPassword.trim().takeIf { it.isNotEmpty() }
			?: return null
		return login(baseUrl, requestHeaders, username, password)
	}

	private suspend fun login(
		baseUrl: String,
		requestHeaders: Map<String, String>,
		username: String,
		password: String
	): String? {
		return runCatching {
			apiClient.login(
				baseUrl = baseUrl,
				requestHeaders = requestHeaders,
				username = username,
				password = password
			).also { currentCoroutineContext().ensureActive() }?.token?.trim()?.takeIf { it.isNotEmpty() }
		}.onFailure { error ->
			currentCoroutineContext().ensureActive()
			if (error is CancellationException) throw error
		}.getOrNull()
	}
}
