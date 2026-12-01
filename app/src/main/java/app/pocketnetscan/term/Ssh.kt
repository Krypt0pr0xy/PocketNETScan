package app.pocketnetscan.term

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pocketnetscan.net.NetPath
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * SSH shell through JSch, over any [NetPath] (Android network or the own USB stack).
 * Host keys: unknown keys are accepted and remembered (fingerprint shown), a changed key is refused.
 */
class Ssh(
    path: NetPath, host: String, port: Int, user: String, password: String, privateKey: String?, knownHosts: File,
    private val onData: (ByteArray) -> Unit, private val onClose: (String) -> Unit, onInfo: (String) -> Unit,
) : TermSession {
    override val title = "SSH $user@$host"
    private val session: Session
    private val channel: ChannelShell
    private val out: OutputStream

    init {
        val jsch = JSch()
        knownHosts.parentFile?.mkdirs()
        if (!knownHosts.exists()) knownHosts.createNewFile()
        jsch.setKnownHosts(knownHosts.path)
        if (!privateKey.isNullOrBlank()) jsch.addIdentity("key", privateKey.toByteArray(), null, if (password.isNotEmpty()) password.toByteArray() else null)
        session = jsch.getSession(user, host, port)
        if (password.isNotEmpty()) session.setPassword(password)
        session.setConfig("StrictHostKeyChecking", "ask")
        session.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        session.userInfo = object : UserInfo {
            override fun getPassphrase(): String? = null
            override fun getPassword(): String = password
            override fun promptPassword(message: String?) = password.isNotEmpty()
            override fun promptPassphrase(message: String?) = false
            // only "unknown host" questions get a yes; "REMOTE HOST IDENTIFICATION HAS CHANGED" is refused
            override fun promptYesNo(message: String?): Boolean {
                val unknown = message?.contains("can't be established") == true
                if (unknown) onInfo("Neuer Host-Schlüssel gespeichert:\n" + message!!.lines().firstOrNull { "fingerprint" in it }.orEmpty())
                return unknown
            }
            override fun showMessage(message: String?) { if (message != null) onInfo(message) }
        }
        session.setSocketFactory(object : com.jcraft.jsch.SocketFactory {
            override fun createSocket(host: String, port: Int): Socket = path.socketFactory.createSocket(
                kotlinx.coroutines.runBlocking { path.resolve(host) } ?: throw java.net.UnknownHostException(host), port)
            override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
            override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
        })
        session.connect(15000)
        channel = session.openChannel("shell") as ChannelShell
        channel.setPtyType("vt100", 100, 40, 0, 0)
        val inp = channel.inputStream
        out = channel.outputStream
        channel.connect(10000)
        Thread({
            val buf = ByteArray(8192)
            try {
                while (true) { val n = inp.read(buf); if (n < 0) break; onData(buf.copyOf(n)) }
                onClose("Verbindung beendet")
            } catch (e: Exception) { onClose(e.message ?: "Verbindung beendet") }
        }, "ssh").apply { isDaemon = true; start() }
    }

    override fun send(data: ByteArray) = synchronized(out) { out.write(data); out.flush() }
    override fun close() { try { channel.disconnect() } catch (_: Exception) {}; try { session.disconnect() } catch (_: Exception) {} }
}

/** Passwords of saved connections, encrypted with an AES key that never leaves the Android Keystore. */
object SecretStore {
    private const val ALIAS = "pocketnetscan-secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String = try {
        if (enc.isEmpty()) "" else {
            val b = Base64.decode(enc, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12))
        }
    } catch (_: Exception) { "" }
}
