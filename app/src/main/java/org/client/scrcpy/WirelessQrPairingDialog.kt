package org.client.scrcpy

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import ernest.ascrcpy.adb.AdbEndpoint
import ernest.ascrcpy.adb.AdbTlsKeyProvider
import ernest.ascrcpy.adb.DefaultAdbClient
import org.client.scrcpy.utils.AdbHelper
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import java.io.File
import java.io.FileReader
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/**
 * Adds Android 11+ QR pairing without replacing the existing native ADB executable.
 * The pairing client reads the exact RSA identity already used by libadb.so.
 */
class WirelessQrPairingDialog(
    private val activity: Activity,
    private val listener: OnConnectedListener,
) {
    fun interface OnConnectedListener {
        fun onConnected(endpoint: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: WirelessQrPairingSession? = null

    fun show() {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            android.widget.Toast.makeText(activity, R.string.qr_requires_android_8, android.widget.Toast.LENGTH_LONG).show()
            return
        }

        val qr = QrPayload()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val status = TextView(activity).apply {
            text = activity.getString(R.string.qr_status_starting)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
        }
        val image = ImageView(activity).apply {
            setImageBitmap(qr.bitmap(dp(280)))
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = activity.getString(R.string.qr_image_description)
        }
        val instructions = TextView(activity).apply {
            text = activity.getString(R.string.qr_scan_instructions)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        content.addView(status, LinearLayout.LayoutParams(-1, -2))
        content.addView(image, LinearLayout.LayoutParams(-1, dp(300)))
        content.addView(instructions, LinearLayout.LayoutParams(-1, -2))

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.qr_title)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            session?.stop()
            session = null
        }
        dialog.show()

        session = WirelessQrPairingSession(
            activity,
            qr,
            onStatus = { message -> main.post { if (dialog.isShowing) status.text = message } },
            onError = { message ->
                main.post {
                    if (dialog.isShowing) {
                        status.text = message
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = activity.getString(R.string.close)
                    }
                }
            },
            onConnected = { endpoint ->
                main.post {
                    if (dialog.isShowing) {
                        status.text = activity.getString(R.string.qr_connected)
                        dialog.dismiss()
                        listener.onConnected(endpoint)
                    }
                }
            },
        ).also { it.start() }
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()
}

private data class QrPayload(
    private val random: SecureRandom = SecureRandom(),
) {
    private val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    val serviceName: String = "studio-" + randomText(10)
    val password: String = randomText(16)
    val contents: String = "WIFI:T:ADB;S:" + serviceName + ";P:" + password + ";;"

    private fun randomText(length: Int): String = buildString {
        repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    fun bitmap(size: Int): Bitmap {
        val bits = QRCodeWriter().encode(
            contents, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.MARGIN to 3),
        )
        val pixels = IntArray(size * size) { index ->
            if (bits[index % size, index / size]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}

private class WirelessQrPairingSession(
    context: Activity,
    private val qr: QrPayload,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onConnected: (String) -> Unit,
) {
    private data class Service(val type: String, val name: String, val host: String, val port: Int)

    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val lock = wifi.createMulticastLock("scrcpy-android-qr-pairing").apply {
        setReferenceCounted(false)
    }
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val pending = ArrayDeque<Pair<String, NsdServiceInfo>>()
    private val seen = mutableSetOf<String>()
    private val resolvedConnections = mutableListOf<Service>()
    private var resolving = false
    private var active = false
    private var pairingStarted = false
    private var guid: String? = null

    private val timeout = Runnable { fail(appContext.getString(R.string.qr_timeout)) }

    fun start() {
        if (active) return
        active = true
        try {
            lock.acquire()
            discover(PAIRING_TYPE)
            discover(CONNECTION_TYPE)
            main.postDelayed(timeout, 120_000)
            onStatus(appContext.getString(R.string.qr_status_waiting))
        } catch (error: Exception) {
            fail(appContext.getString(R.string.qr_discovery_failed, error.message ?: error.javaClass.simpleName))
        }
    }

    fun stop() {
        if (!active) return
        active = false
        main.removeCallbacks(timeout)
        pending.clear()
        listeners.forEach { listener ->
            try { nsd.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) { }
        }
        listeners.clear()
        if (lock.isHeld) lock.release()
        scope.cancel()
    }

    private fun discover(type: String) {
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post {
                    if (active) fail(appContext.getString(R.string.qr_discovery_failed, "NSD " + errorCode))
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                main.post {
                    seen.remove(type + "/" + serviceInfo.serviceName)
                    resolvedConnections.removeAll { it.name == serviceInfo.serviceName }
                }
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                main.post {
                    if (!active) return@post
                    if (type == PAIRING_TYPE && serviceInfo.serviceName != qr.serviceName) return@post
                    val key = type + "/" + serviceInfo.serviceName
                    if (seen.add(key)) {
                        pending.addLast(key to serviceInfo)
                        resolveNext()
                    }
                }
            }
        }
        listeners.add(discovery)
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery)
    }

    private fun resolveNext() {
        if (!active || resolving || pending.isEmpty()) return
        val (key, info) = pending.removeFirst()
        resolving = true
        try {
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    main.post {
                        resolving = false
                        seen.remove(key)
                        resolveNext()
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    main.post {
                        resolving = false
                        if (active && serviceInfo.host != null && serviceInfo.port in 1..65535) {
                            val host = serviceInfo.host.hostAddress
                            if (!host.isNullOrBlank()) {
                                val resolved = Service(
                                    if (key.startsWith(PAIRING_TYPE)) PAIRING_TYPE else CONNECTION_TYPE,
                                    serviceInfo.serviceName,
                                    host,
                                    serviceInfo.port,
                                )
                                if (resolved.type == PAIRING_TYPE) onPairingService(resolved)
                                else onConnectionService(resolved)
                            }
                        }
                        resolveNext()
                    }
                }
            })
        } catch (error: Exception) {
            resolving = false
            seen.remove(key)
            resolveNext()
        }
    }

    private fun onPairingService(service: Service) {
        if (pairingStarted) return
        pairingStarted = true
        onStatus(appContext.getString(R.string.qr_status_pairing))
        scope.launch {
            try {
                val pairedGuid = withContext(Dispatchers.IO) {
                    withTimeout(35_000) {
                        // Ensure the legacy ADB key exists before loading the same
                        // identity into the protocol implementation used for QR pairing.
                        check(AdbHelper.executeWithTimeout({ AdbHelper.adbCmd(appContext, "devices") }, 10, TimeUnit.SECONDS)) {
                            "ADB initialization timed out"
                        }
                        val keyFile = File(appContext.filesDir, ".android/adbkey")
                        val provider = ExistingAdbKeyProvider.load(keyFile)
                        val client = DefaultAdbClient(provider)
                        try {
                            client.pairWireless(AdbEndpoint(service.host, service.port), qr.password)
                        } finally {
                            client.close()
                        }
                    }
                }
                if (!active) return@launch
                guid = pairedGuid
                onStatus(appContext.getString(R.string.qr_status_paired))
                findConnectionService()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(appContext.getString(R.string.qr_pair_failed, error.message ?: error.javaClass.simpleName))
            }
        }
    }

    private fun onConnectionService(service: Service) {
        resolvedConnections.removeAll { it.name == service.name && it.host == service.host && it.port == service.port }
        resolvedConnections.add(service)
        findConnectionService()
    }

    private fun findConnectionService() {
        val expected = guid ?: return
        val match = resolvedConnections.firstOrNull { it.name.contains(expected, ignoreCase = true) } ?: return
        if (!active) return
        active = false
        main.removeCallbacks(timeout)
        listeners.forEach { listener ->
            try { nsd.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) { }
        }
        listeners.clear()
        if (lock.isHeld) lock.release()
        scope.cancel()
        val adbHost = if (match.host.contains(":") && !match.host.startsWith("[")) "[" + match.host + "]" else match.host
        val endpoint = adbHost + ":" + match.port
        onStatus(appContext.getString(R.string.qr_status_connecting))
        Thread({
            val online = AdbHelper.isDeviceOnline(appContext, adbHost, match.port)
            main.post {
                if (online) onConnected(endpoint)
                else onError(appContext.getString(R.string.qr_native_adb_connect_failed, endpoint))
            }
        }, "qr-native-adb-connect").start()
    }

    private fun fail(message: String) {
        if (!active) return
        onError(message)
        stop()
    }

    private companion object {
        const val PAIRING_TYPE = "_adb-tls-pairing._tcp."
        const val CONNECTION_TYPE = "_adb-tls-connect._tcp."
    }
}

/** Reuses the same RSA key that the bundled native ADB client uses. */
private class ExistingAdbKeyProvider private constructor(
    override val keyPair: KeyPair,
) : AdbTlsKeyProvider {
    override fun sign(token: ByteArray): ByteArray {
        require(token.size == 20) { "ADB auth token must be 20 bytes" }
        val digestInfo = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02,
            0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        return Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.ENCRYPT_MODE, keyPair.private)
            doFinal(digestInfo + token)
        }
    }

    override fun encodedPublicKey(): ByteArray {
        val key = keyPair.public as RSAPublicKey
        val words = 64
        val wordBase = BigInteger.ONE.shiftLeft(32)
        val n0 = key.modulus.mod(wordBase)
        val n0inv = wordBase.subtract(n0.modInverse(wordBase)).mod(wordBase)
        val rr = BigInteger.ONE.shiftLeft(words * 64).mod(key.modulus)
        val buffer = ByteBuffer.allocate(4 + 4 + words * 4 + words * 4 + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(words)
        buffer.putInt(n0inv.toLong().toInt())
        putWords(buffer, key.modulus, words)
        putWords(buffer, rr, words)
        buffer.putInt(key.publicExponent.toInt())
        val encoded = android.util.Base64.encodeToString(buffer.array(), android.util.Base64.NO_WRAP)
        return (encoded + " scrcpy-android@device\u0000").toByteArray(Charsets.UTF_8)
    }

    companion object {
        fun load(file: File): ExistingAdbKeyProvider {
            require(file.isFile) { "ADB private key not found; initialize ADB first" }
            val parsed = PEMParser(FileReader(file)).use { it.readObject() }
            val converter = JcaPEMKeyConverter()
            val pair = when (parsed) {
                is PEMKeyPair -> converter.getKeyPair(parsed)
                is org.bouncycastle.asn1.pkcs.PrivateKeyInfo -> {
                    // Android's default JCA provider may expose an RSA private key
                    // as RSAPrivateKey rather than RSAPrivateCrtKey. The ADB PEM
                    // contains the public exponent, so recover it from PKCS#1 ASN.1
                    // instead of requiring a provider-specific Java interface.
                    val privateKey = converter.getPrivateKey(parsed)
                    require(privateKey.algorithm.equals("RSA", ignoreCase = true)) {
                        "Existing ADB private key is not RSA"
                    }
                    val rsa = org.bouncycastle.asn1.pkcs.RSAPrivateKey.getInstance(
                        parsed.parsePrivateKey(),
                    )
                    val publicKey = KeyFactory.getInstance("RSA").generatePublic(
                        RSAPublicKeySpec(rsa.modulus, rsa.publicExponent),
                    )
                    KeyPair(publicKey, privateKey)
                }
                else -> error("Unsupported ADB private key format")
            }
            require(pair.private.algorithm.equals("RSA", ignoreCase = true) && pair.public is RSAPublicKey) {
                "Existing ADB key is not an RSA key pair"
            }
            return ExistingAdbKeyProvider(pair)
        }

        private fun putWords(buffer: ByteBuffer, number: BigInteger, count: Int) {
            var remaining = number
            repeat(count) {
                buffer.putInt(remaining.and(BigInteger("ffffffff", 16)).toLong().toInt())
                remaining = remaining.shiftRight(32)
            }
        }
    }
}
