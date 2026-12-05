package com.j2team.fileserver.core.session

import com.j2team.fileserver.core.model.ServerProfile
import com.j2team.fileserver.core.model.ServerUser
import com.j2team.fileserver.core.network.FileBrowserClient
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPolicyTest {
    @Test
    fun rejectedTokenRelogsInExactlyOnce() = runTest {
        val transport = FakeTransport(responses = mutableListOf(401, 200, 200))
        val policy = SessionPolicy(transport)

        assertTrue(policy.execute("old-token") { transport.request(it) }.isSuccess)
        assertEquals(1, transport.loginCalls)
        assertEquals(2, transport.requestCalls)
    }

    @Test
    fun forbiddenTokenRelogsInExactlyOnce() = runTest {
        val transport = FakeTransport(responses = mutableListOf(403, 200, 200))
        val policy = SessionPolicy(transport)

        assertTrue(policy.execute("old-token") { transport.request(it) }.isSuccess)
        assertEquals(1, transport.loginCalls)
        assertEquals(2, transport.requestCalls)
    }

    @Test
    fun serverFailureDoesNotRelogIn() = runTest {
        val transport = FakeTransport(responses = mutableListOf(500))
        val policy = SessionPolicy(transport)

        assertTrue(policy.execute("old-token") { transport.request(it) }.isFailure)
        assertEquals(0, transport.loginCalls)
        assertEquals(1, transport.requestCalls)
    }

    @Test
    fun rejectedRenewedTokenDoesNotRelogInAgain() = runTest {
        val transport = FakeTransport(responses = mutableListOf(401, 200, 401))
        val policy = SessionPolicy(transport)

        assertTrue(policy.execute("old-token") { transport.request(it) }.isFailure)
        assertEquals(1, transport.loginCalls)
        assertEquals(2, transport.requestCalls)
    }

    @Test
    fun successfulOwnPasswordChangeRotatesProcessCredential() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.requestBody.close()
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            }
            start()
        }
        val profile = ServerProfile(
            id = "profile",
            displayName = "Test",
            scheme = "http",
            host = "127.0.0.1",
            port = server.address.port,
            basePath = "/",
        )
        val secrets = ProcessSecretStore().apply {
            put(profile.id, StoredCredential("reader", "old-password".toCharArray()))
        }
        val repository = SessionRepository(
            secretStore = secrets,
            transport = FileBrowserClient(),
            tokenStore = mutableMapOf(profile.id to "token"),
        )
        try {
            val result = repository.saveUser(
                profile = profile,
                user = ServerUser(id = 7, username = "reader"),
                newPassword = "new-password",
                currentPassword = "old-password",
                profileOnly = true,
            )

            assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
            val stored = requireNotNull(secrets.get(profile.id))
            try {
                assertEquals("reader", stored.username)
                assertEquals("new-password", stored.password.concatToString())
            } finally {
                stored.password.fill('\u0000')
            }
        } finally {
            server.stop(0)
            secrets.clearAll()
        }
    }

    @Test
    fun managedUserUpdateUsesStoredLoginPasswordWhenCurrentPasswordIsOmitted() = runTest {
        val requestBody = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                requestBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            }
            start()
        }
        val profile = ServerProfile(
            id = "profile",
            displayName = "Test",
            scheme = "http",
            host = "127.0.0.1",
            port = server.address.port,
            basePath = "/",
        )
        val secrets = ProcessSecretStore().apply {
            put(profile.id, StoredCredential("admin", "admin-password".toCharArray()))
        }
        val repository = SessionRepository(
            secretStore = secrets,
            transport = FileBrowserClient(),
            tokenStore = mutableMapOf(profile.id to "token"),
        )
        try {
            val result = repository.saveUser(
                profile = profile,
                user = ServerUser(id = 8, username = "test2"),
            )

            assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
            assertEquals("admin-password", JSONObject(requestBody.get()).getString("current_password"))
        } finally {
            server.stop(0)
            secrets.clearAll()
        }
    }

    @Test
    fun managedUserDeleteUsesStoredLoginPasswordWhenCurrentPasswordIsOmitted() = runTest {
        val requestBody = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                requestBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            }
            start()
        }
        val profile = ServerProfile(
            id = "profile",
            displayName = "Test",
            scheme = "http",
            host = "127.0.0.1",
            port = server.address.port,
            basePath = "/",
        )
        val secrets = ProcessSecretStore().apply {
            put(profile.id, StoredCredential("admin", "admin-password".toCharArray()))
        }
        val repository = SessionRepository(
            secretStore = secrets,
            transport = FileBrowserClient(),
            tokenStore = mutableMapOf(profile.id to "token"),
        )
        try {
            val result = repository.deleteUser(profile, id = 8)

            assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
            assertEquals("admin-password", JSONObject(requestBody.get()).getString("current_password"))
        } finally {
            server.stop(0)
            secrets.clearAll()
        }
    }

    @Test
    fun loginDecodesGzippedJwtAndDoesNotBlockOnSlowSyncIdentity() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/login") { exchange ->
                exchange.requestBody.close()
                val raw = ByteArrayOutputStream().use { out ->
                    GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use { it.write("\"gzipped-jwt-token\"") }
                    out.toByteArray()
                }
                exchange.responseHeaders.add("Content-Encoding", "gzip")
                exchange.sendResponseHeaders(200, raw.size.toLong())
                exchange.responseBody.use { it.write(raw) }
            }
            createContext("/api/sync/identity") { exchange ->
                exchange.requestBody.close()
                val raw = ByteArrayOutputStream().use { out ->
                    GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use {
                        it.write("{\"serverId\":\"srv-1\",\"userId\":2}")
                    }
                    out.toByteArray()
                }
                exchange.responseHeaders.add("Content-Encoding", "gzip")
                exchange.sendResponseHeaders(200, raw.size.toLong())
                exchange.responseBody.use { it.write(raw) }
            }
            start()
        }
        val profile = ServerProfile(
            id = "gzip-login",
            displayName = "Cloudflare Gzip Server",
            scheme = "http",
            host = "127.0.0.1",
            port = server.address.port,
            basePath = "/",
        )
        val secrets = ProcessSecretStore()
        val client = FileBrowserClient()
        val repository = SessionRepository(secretStore = secrets, transport = client)
        try {
            val unauthenticatedOpen = repository.open(profile)
            assertTrue(unauthenticatedOpen.exceptionOrNull() is LoginRequiredException)

            val loginResult = repository.login(profile, "linh3", "secret".toCharArray())
            assertTrue(loginResult.exceptionOrNull()?.message, loginResult.isSuccess)
            assertEquals("gzipped-jwt-token", loginResult.getOrThrow().token)

            val identityResult = client.syncIdentityResult(profile, "gzipped-jwt-token")
            assertEquals(200, identityResult.code)
            assertEquals("srv-1", identityResult.value?.serverId)
            assertEquals(2L, identityResult.value?.userId)
        } finally {
            server.stop(0)
            secrets.clearAll()
        }
    }

    @Test
    fun listWithPermissionsRenewsExpiredTokenWhenUsersEndpointReturns401() = runTest {
        val loginCalls = AtomicInteger(0)
        val validToken = "hdr." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"user\":{\"id\":9}}".toByteArray()) + ".sig"
        val expiredToken = "hdr." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"user\":{\"id\":9}}".toByteArray()) + ".old"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/login") { exchange ->
                loginCalls.incrementAndGet()
                exchange.requestBody.close()
                val bytes = "\"$validToken\"".toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            createContext("/api/users/9") { exchange ->
                if (exchange.requestHeaders.getFirst("X-Auth") != validToken) {
                    exchange.sendResponseHeaders(401, -1)
                } else {
                    val bytes = "{\"id\":9,\"perm\":{\"download\":true,\"create\":true}}".toByteArray(Charsets.UTF_8)
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                exchange.close()
            }
            createContext("/api/resources/") { exchange ->
                if (exchange.requestHeaders.getFirst("X-Auth") != validToken) {
                    exchange.sendResponseHeaders(401, -1)
                } else {
                    val bytes = "{\"items\":[{\"name\":\"a.txt\",\"path\":\"/a.txt\",\"isDir\":false,\"size\":1}]}".toByteArray(Charsets.UTF_8)
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                exchange.close()
            }
            start()
        }
        val profile = ServerProfile("renew-perm", "Test", "http", "127.0.0.1", server.address.port, "/")
        val secrets = ProcessSecretStore().apply {
            put(profile.id, StoredCredential("linh3", "secret".toCharArray()))
        }
        val repository = SessionRepository(
            secretStore = secrets,
            transport = FileBrowserClient(),
            tokenStore = mutableMapOf(profile.id to expiredToken),
        )
        try {
            val result = repository.listWithPermissions(profile, "/")
            assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
            assertEquals(1, loginCalls.get())
            assertEquals(1, result.getOrThrow().resources.size)
            assertTrue(result.getOrThrow().directoryPermissions.canDownload)
        } finally {
            server.stop(0)
            secrets.clearAll()
        }
    }

    private class FakeTransport(private val responses: MutableList<Int>) : SessionPolicy.TokenRefresher {
        var loginCalls = 0
        var requestCalls = 0

        override suspend fun renew(): Result<String> {
            loginCalls++
            return if (responses.removeAt(0) in 200..299) Result.success("new-token")
            else Result.failure(IllegalStateException("Login failed"))
        }

        fun request(token: String): ApiResult<String> {
            requestCalls++
            return ApiResult(responses.removeAt(0), token)
        }
    }
}
