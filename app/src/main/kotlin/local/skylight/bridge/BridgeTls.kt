package local.skylight.bridge

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

internal class BridgeTls(context: Context) {
    private val identity = AtomicFile(File(context.noBackupFilesDir, "https.p12"))
    val stagedIdentity = File(context.noBackupFilesDir, "https-staged.p12")
    val configured: Boolean get() = identity.baseFile.isFile

    fun context(): SSLContext = identity.openRead().use { readTlsIdentity(it).context }

    fun remove() {
        identity.delete()
        stagedIdentity.delete()
    }

    fun install(): String {
        try {
            val data = stagedIdentity.inputStream().use {
                val bytes = ByteArray(MAX_IDENTITY_BYTES + 1)
                var size = 0
                while (size < bytes.size) {
                    val count = it.read(bytes, size, bytes.size - size)
                    if (count < 0) break
                    size += count
                }
                bytes.copyOf(size)
            }
            require(data.size in 1..MAX_IDENTITY_BYTES) {
                "Expected a PKCS#12 file of at most 64 KiB."
            }
            val candidate = data.inputStream().use(::readTlsIdentity)
            val output = identity.startWrite()
            try {
                output.write(data)
                identity.finishWrite(output)
            } catch (failure: Exception) {
                identity.failWrite(output)
                throw failure
            }
            return candidate.hostname
        } finally {
            stagedIdentity.delete()
        }
    }

    companion object {
        const val PORT = 8788
        private const val MAX_IDENTITY_BYTES = 64 * 1024
    }
}

internal data class TlsIdentity(val context: SSLContext, val hostname: String)

internal fun readTlsIdentity(input: InputStream): TlsIdentity {
    val password = charArrayOf()
    val keyStore = KeyStore.getInstance("PKCS12").apply { load(input, password) }
    val alias = keyStore.aliases().toList().filter(keyStore::isKeyEntry).singleOrNull()
    requireNotNull(alias) {
        "The identity must contain exactly one private key and certificate chain."
    }
    val certificate = keyStore.getCertificate(alias) as? X509Certificate
    requireNotNull(certificate) { "The identity must contain an X.509 server certificate." }
    certificate.checkValidity()
    val hostname = certificate.subjectAlternativeNames.orEmpty()
        .firstNotNullOfOrNull { entry ->
            (entry.getOrNull(1) as? String)?.takeIf { entry.firstOrNull() == 2 && '*' !in it }
        }
    requireNotNull(hostname) { "The certificate must name a dedicated DNS hostname." }

    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        .apply { init(keyStore, password) }
    val context = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, null, null) }
    return TlsIdentity(context, hostname)
}
