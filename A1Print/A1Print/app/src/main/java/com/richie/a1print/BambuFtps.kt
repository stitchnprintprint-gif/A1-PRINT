package com.richie.a1print

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/**
 * Minimal implicit-TLS FTP client (port 990) for uploading a file to a
 * Bambu printer's storage. User is always "bblp", password is the LAN
 * access code shown on the printer.
 */
class BambuFtps(
    private val host: String,
    private val accessCode: String,
    private val log: (String) -> Unit
) {
    private lateinit var control: SSLSocket
    private lateinit var reader: BufferedReader
    private lateinit var writer: OutputStream

    class FtpException(msg: String) : IOException(msg)

    fun upload(remoteName: String, file: File, onProgress: (Long, Long) -> Unit) {
        val factory = Tls.context.socketFactory
        val raw = Socket()
        raw.connect(InetSocketAddress(host, PORT), 10_000)
        raw.soTimeout = 60_000
        control = factory.createSocket(raw, host, PORT, true) as SSLSocket
        control.useClientMode = true
        control.startHandshake()
        reader = BufferedReader(InputStreamReader(control.inputStream, Charsets.UTF_8))
        writer = control.outputStream

        try {
            expect(readReply(), "connect", 220)
            expect(command("USER bblp"), "login", 331, 230)
            val pass = command("PASS $accessCode", hide = true)
            if (pass.first == 530) throw FtpException("Printer rejected the access code. Check it on the printer screen.")
            expect(pass, "login", 230)
            expect(command("TYPE I"), "binary mode", 200)
            expect(command("PBSZ 0"), "PBSZ", 200)
            expect(command("PROT P"), "PROT", 200)

            val pasv = command("PASV")
            expect(pasv, "passive mode", 227)
            val port = parsePasvPort(pasv.second)

            val dataRaw = Socket()
            dataRaw.connect(InetSocketAddress(host, port), 10_000)
            dataRaw.soTimeout = 60_000

            val stor = command("STOR $remoteName")
            expect(stor, "start upload", 125, 150)

            // Passing the control port (990) as the peer port makes Android's
            // TLS session cache hand back the control connection's session,
            // which the printer requires on the data channel.
            val data = factory.createSocket(dataRaw, host, PORT, true) as SSLSocket
            data.useClientMode = true
            data.startHandshake()

            val total = file.length()
            var sent = 0L
            data.outputStream.use { out ->
                FileInputStream(file).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        onProgress(sent, total)
                    }
                    out.flush()
                }
            }
            try { data.close() } catch (_: Exception) {}

            expect(readReply(), "finish upload", 226, 250)
            try { command("QUIT") } catch (_: Exception) {}
        } finally {
            try { control.close() } catch (_: Exception) {}
        }
    }

    private fun parsePasvPort(text: String): Int {
        val m = Regex("(\\d+),(\\d+),(\\d+),(\\d+),(\\d+),(\\d+)").find(text)
            ?: throw FtpException("Could not read passive port: $text")
        val p1 = m.groupValues[5].toInt()
        val p2 = m.groupValues[6].toInt()
        return p1 * 256 + p2
    }

    private fun command(cmd: String, hide: Boolean = false): Pair<Int, String> {
        log("FTP > " + if (hide) cmd.substringBefore(' ') + " ****" else cmd)
        writer.write((cmd + "\r\n").toByteArray(Charsets.UTF_8))
        writer.flush()
        return readReply()
    }

    private fun readReply(): Pair<Int, String> {
        val first = reader.readLine() ?: throw FtpException("Printer closed the connection")
        val sb = StringBuilder(first)
        if (first.length >= 4 && first[3] == '-') {
            val code = first.substring(0, 3)
            while (true) {
                val line = reader.readLine() ?: break
                sb.append('\n').append(line)
                if (line.startsWith("$code ")) break
            }
        }
        val text = sb.toString()
        log("FTP < " + text.lineSequence().last())
        val code = text.take(3).toIntOrNull() ?: throw FtpException("Bad reply: $text")
        return code to text
    }

    private fun expect(reply: Pair<Int, String>, step: String, vararg ok: Int) {
        if (reply.first !in ok) throw FtpException("FTP $step failed: ${reply.second}")
    }

    companion object {
        const val PORT = 990
    }
}
