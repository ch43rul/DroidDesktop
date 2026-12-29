package com.droiddesktop.launcher.daemon

import android.content.Context
import android.os.Build
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Concrete [AbsAdbConnectionManager] managing DroidDesktop's persistent RSA-2048 identity
 * and self-signed X.509 certificate for on-device Wireless Debugging pairing and daemon bootstrap.
 */
class DroidDesktopAdbManager private constructor(context: Context) : AbsAdbConnectionManager() {

    private val appContext: Context = context.applicationContext
    private val keyFile: File = File(appContext.filesDir, KEY_FILE_NAME)
    private val certFile: File = File(appContext.filesDir, CERT_FILE_NAME)
    private val credentialLock = Any()

    private lateinit var privateKey: PrivateKey
    private lateinit var certificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(DEFAULT_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        synchronized(credentialLock) {
            loadOrGenerateCredentialsLocked()
        }
    }

    override fun getPrivateKey(): PrivateKey = privateKey

    override fun getCertificate(): Certificate = certificate

    override fun getDeviceName(): String = DEVICE_NAME

    /**
     * Safely and idempotently closes the active ADB connection if present.
     */
    override fun disconnect() {
        runCatching {
            super.disconnect()
        }.onFailure { err ->
            Log.w(TAG, "Ignoring error while disconnecting ADB session", err)
        }
    }

    /**
     * Executes a one-shot ADB shell command and returns UTF-8 output bounded by [timeoutMs]
     * and [MAX_OUTPUT_BYTES]. Treats libadb `IOException("Stream closed.")` and [EOFException]
     * after stream open as clean completion returning collected output.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun runShellCommand(command: String, timeoutMs: Long = DEFAULT_SHELL_TIMEOUT_MS): String {
        val stream: AdbStream = openStream("shell:$command")
        return readStreamOutput(
            stream = stream,
            label = command,
            sentinel = null,
            timeoutMs = timeoutMs,
            treatStreamClosedAsEof = true
        )
    }

    /**
     * Opens an interactive `shell:` stream, writes [script] followed by `exit`, and reads UTF-8
     * output until EOF, a line matching [sentinel], or [timeoutMs]. Treats [EOFException] or
     * `IOException` mentioning `"Stream closed"` after writing as clean completion returning
     * any collected output.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun runInteractiveShellScript(
        script: String,
        sentinel: String? = null,
        timeoutMs: Long = DEFAULT_SHELL_TIMEOUT_MS
    ): String {
        val stream: AdbStream = openStream("shell:")
        var wrotePayload = false
        try {
            val output = stream.openOutputStream()
            val payload = "$script\nexit\n".toByteArray(Charsets.UTF_8)
            output.write(payload)
            wrotePayload = true
            output.flush()
        } catch (err: Throwable) {
            if (wrotePayload && isStreamClosedError(err)) {
                runCatching { stream.close() }
                Log.d(TAG, "Interactive shell stream closed immediately after write")
                return ""
            }
            runCatching { stream.close() }
            if (err is IOException) throw err
            if (err is InterruptedException) throw err
            throw IOException("ADB interactive shell write failed: ${err.message}", err)
        }

        return readStreamOutput(
            stream = stream,
            label = "interactive shell",
            sentinel = sentinel?.takeIf { it.isNotEmpty() },
            timeoutMs = timeoutMs,
            treatStreamClosedAsEof = true
        )
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun readStreamOutput(
        stream: AdbStream,
        label: String,
        sentinel: String?,
        timeoutMs: Long,
        treatStreamClosedAsEof: Boolean
    ): String {
        val out = ByteArrayOutputStream()
        val outputFuture = CompletableFuture<String>()

        val readerThread = Thread({
            try {
                val input = stream.openInputStream()
                val buffer = ByteArray(IO_BUFFER_BYTES)
                val pendingLine = if (sentinel != null) StringBuilder() else null
                var totalRead = 0
                while (!Thread.currentThread().isInterrupted) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) {
                        synchronized(out) {
                            val remaining = MAX_OUTPUT_BYTES - totalRead
                            if (remaining > 0) {
                                val toWrite = minOf(count, remaining)
                                out.write(buffer, 0, toWrite)
                                totalRead += toWrite
                            }
                        }
                        if (sentinel != null && pendingLine != null &&
                            consumeForSentinel(buffer, count, pendingLine, sentinel)
                        ) {
                            break
                        }
                    }
                }
                outputFuture.complete(snapshotOutput(out))
            } catch (err: Throwable) {
                if (treatStreamClosedAsEof && isStreamClosedError(err)) {
                    outputFuture.complete(snapshotOutput(out))
                } else {
                    outputFuture.completeExceptionally(err)
                }
            } finally {
                runCatching { stream.close() }
            }
        }, "DroidDesktop-AdbShellReader").apply {
            isDaemon = true
        }
        readerThread.start()

        return try {
            outputFuture.get(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)
        } catch (err: Exception) {
            readerThread.interrupt()
            runCatching { stream.close() }
            if (err is TimeoutException) {
                Log.w(TAG, "Shell command timed out after ${timeoutMs}ms: $label")
                snapshotOutput(out)
            } else {
                val cause = err.cause ?: err
                if (treatStreamClosedAsEof && isStreamClosedError(cause)) {
                    snapshotOutput(out)
                } else {
                    if (cause is IOException) throw cause
                    if (cause is InterruptedException) throw cause
                    throw IOException("ADB shell command failed: ${cause.message}", cause)
                }
            }
        } finally {
            runCatching { stream.close() }
        }
    }

    private fun consumeForSentinel(
        buffer: ByteArray,
        count: Int,
        pendingLine: StringBuilder,
        sentinel: String
    ): Boolean {
        for (i in 0 until count) {
            val ch = (buffer[i].toInt() and 0xFF).toChar()
            if (ch == '\n' || ch == '\r') {
                if (lineMatchesSentinel(pendingLine.toString(), sentinel)) {
                    return true
                }
                pendingLine.setLength(0)
            } else if (pendingLine.length < MAX_SENTINEL_LINE_CHARS) {
                pendingLine.append(ch)
            }
        }
        return lineMatchesSentinel(pendingLine.toString(), sentinel)
    }

    private fun lineMatchesSentinel(line: String, sentinel: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains(sentinel)) return false
        // Ignore interactive PTY echo of the `echo <sentinel>` command itself.
        if (trimmed.contains("echo $sentinel") ||
            trimmed.contains("echo '$sentinel'") ||
            trimmed.contains("echo \"$sentinel\"")
        ) {
            return false
        }
        return true
    }

    private fun isStreamClosedError(err: Throwable): Boolean {
        if (err is EOFException) return true
        if (err is IOException) {
            return err.message?.contains("stream closed", ignoreCase = true) == true
        }
        return false
    }

    private fun snapshotOutput(out: ByteArrayOutputStream): String =
        synchronized(out) { out.toString(Charsets.UTF_8.name()) }

    private fun loadOrGenerateCredentialsLocked() {
        val loadedKey = loadPrivateKey()
        val loadedCert = loadCertificate()
        if (loadedKey != null && loadedCert != null && isCertificateValid(loadedCert)) {
            privateKey = loadedKey
            certificate = loadedCert
            return
        }

        val secureRandom = SecureRandom()
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA").apply {
            initialize(RSA_KEY_SIZE, secureRandom)
        }
        val keyPair = keyPairGenerator.generateKeyPair()
        val generatedPrivateKey = keyPair.private
        val generatedPublicKey = keyPair.public

        val nowMs = System.currentTimeMillis()
        val notBefore = Date(nowMs - CLOCK_SKEW_MS)
        val notAfter = Date(nowMs + CERT_VALIDITY_MS)
        val x500Name = X500Name(CERT_SUBJECT)
        val serial = (secureRandom.nextInt() and Int.MAX_VALUE).coerceAtLeast(1)

        val extensions = CertificateExtensions().apply {
            set(
                "SubjectKeyIdentifier",
                SubjectKeyIdentifierExtension(KeyIdentifier(generatedPublicKey).identifier)
            )
            set(
                "PrivateKeyUsage",
                PrivateKeyUsageExtension(notBefore, notAfter)
            )
        }

        val certInfo = X509CertInfo().apply {
            set("version", CertificateVersion(2))
            set("serialNumber", CertificateSerialNumber(serial))
            set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(CERT_ALGORITHM)))
            set("subject", CertificateSubjectName(x500Name))
            set("key", CertificateX509Key(generatedPublicKey))
            set("validity", CertificateValidity(notBefore, notAfter))
            set("issuer", CertificateIssuerName(x500Name))
            set("extensions", extensions)
        }

        val signedCert = X509CertImpl(certInfo).apply {
            sign(generatedPrivateKey, CERT_ALGORITHM)
        }

        persistCredentials(generatedPrivateKey.encoded, signedCert.encoded)
        privateKey = generatedPrivateKey
        certificate = signedCert
    }

    private fun loadPrivateKey(): PrivateKey? {
        if (!keyFile.exists() || keyFile.length() == 0L) return null
        return runCatching {
            val encoded = keyFile.readBytes()
            val keySpec = PKCS8EncodedKeySpec(encoded)
            KeyFactory.getInstance("RSA").generatePrivate(keySpec)
        }.onFailure { err ->
            Log.w(TAG, "Failed to load persisted ADB private key; regenerating", err)
        }.getOrNull()
    }

    private fun loadCertificate(): Certificate? {
        if (!certFile.exists() || certFile.length() == 0L) return null
        return runCatching {
            val encoded = certFile.readBytes()
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(encoded))
        }.onFailure { err ->
            Log.w(TAG, "Failed to load persisted ADB certificate; regenerating", err)
        }.getOrNull()
    }

    private fun isCertificateValid(cert: Certificate): Boolean {
        val x509 = cert as? X509Certificate ?: return false
        return runCatching {
            x509.checkValidity()
            true
        }.getOrDefault(false)
    }

    private fun persistCredentials(keyBytes: ByteArray, certBytes: ByteArray) {
        runCatching {
            keyFile.parentFile?.mkdirs()
            val tmpKey = File(keyFile.parentFile, "$KEY_FILE_NAME.tmp")
            val tmpCert = File(certFile.parentFile, "$CERT_FILE_NAME.tmp")
            tmpKey.writeBytes(keyBytes)
            tmpCert.writeBytes(certBytes)
            if (!tmpKey.renameTo(keyFile)) {
                keyFile.writeBytes(keyBytes)
                tmpKey.delete()
            }
            if (!tmpCert.renameTo(certFile)) {
                certFile.writeBytes(certBytes)
                tmpCert.delete()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to persist ADB credentials to filesDir", err)
        }
    }

    companion object {
        private const val TAG = "DroidDesktopAdbMgr"
        private const val DEVICE_NAME = "DroidDesktop"
        private const val KEY_FILE_NAME = "adb_key.pkcs8"
        private const val CERT_FILE_NAME = "adb_cert.der"
        private const val CERT_SUBJECT = "CN=DroidDesktop"
        private const val CERT_ALGORITHM = "SHA512withRSA"
        private const val RSA_KEY_SIZE = 2048
        private const val CERT_VALIDITY_MS = 3650L * 86_400_000L
        private const val CLOCK_SKEW_MS = 60_000L
        private const val DEFAULT_CONNECT_TIMEOUT_SECONDS = 10L
        private const val DEFAULT_SHELL_TIMEOUT_MS = 5000L
        private const val IO_BUFFER_BYTES = 4096
        private const val MAX_OUTPUT_BYTES = 256 * 1024
        private const val MAX_SENTINEL_LINE_CHARS = 4096

        @Volatile
        private var instance: DroidDesktopAdbManager? = null

        fun getInstance(context: Context): DroidDesktopAdbManager {
            return instance ?: synchronized(this) {
                instance ?: DroidDesktopAdbManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
