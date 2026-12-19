package local.skylight.bridge

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeTlsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun negotiatesTlsWithHostnameVerificationAndStillRequiresTheToken() {
        val identityFile = temporaryFolder.root.resolve("test.p12")
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool")
        val keygen = ProcessBuilder(
            keytool.toString(), "-genkeypair", "-alias", "test", "-keyalg", "EC",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "1",
            "-storetype", "PKCS12", "-keystore", identityFile.path,
            "-storepass", "test-password", "-noprompt"
        ).redirectErrorStream(true).start()
        assertTrue(keygen.waitFor(15, TimeUnit.SECONDS))
        assertEquals(
            keygen.inputStream.bufferedReader().use {
                it.readText()
            },
            0,
            keygen.exitValue()
        )

        val generated = KeyStore.getInstance("PKCS12").apply {
            identityFile.inputStream().use { load(it, "test-password".toCharArray()) }
        }
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("test", generated.getCertificate("test"))
        }
        val clientTls = SSLContext.getInstance("TLS").apply {
            val trustManagers = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm()
            ).apply { init(trustStore) }
            init(null, trustManagers.trustManagers, null)
        }

        val importBundle = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "test",
                generated.getKey("test", "test-password".toCharArray()),
                charArrayOf(),
                generated.getCertificateChain("test")
            )
        }
        identityFile.outputStream().use { importBundle.store(it, charArrayOf()) }
        val tls = identityFile.inputStream().use(::readTlsIdentity)
        assertEquals("localhost", tls.hostname)
        BridgeHttp(
            0,
            token = { "test-token" },
            trustedClient = { null },
            health = { BridgeHealth(true, 0, emptyMap(), null) },
            socketFactory = tls.context.serverSocketFactory
        ) { _, _ -> error("Unexpected board command") }.use { bridge ->
            val url = "https://localhost:${bridge.port}/health"
            val trustedClient = HttpClient.newBuilder().sslContext(clientTls).build()
            assertThrows(SSLHandshakeException::class.java) {
                request(HttpClient.newHttpClient(), url)
            }
            assertThrows(SSLHandshakeException::class.java) {
                request(trustedClient, "https://127.0.0.1:${bridge.port}/health")
            }
            assertEquals(401, request(trustedClient, url))
            assertEquals(200, request(trustedClient, url, "Bearer test-token"))
        }
    }

    private fun request(client: HttpClient, url: String, authorization: String? = null): Int {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
        if (authorization != null) request.header("Authorization", authorization)
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }
}
