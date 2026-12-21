package com.richie.a1print

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

/**
 * Tiny MQTT 3.1.1 client over TLS (port 8883) - just enough to tell a Bambu
 * printer in LAN mode to start a file, and to read its status reports back.
 */
class BambuMqtt(
    private val host: String,
    private val accessCode: String,
    private val serial: String,
    private val log: (String) -> Unit
) {
    class MqttException(msg: String) : IOException(msg)

    private lateinit var socket: SSLSocket
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream

    /**
     * Sends the print command and then watches status reports for a while.
     * Returns a short human-readable result.
     */
    fun startPrint(fileName: String, taskName: String, useAms: Boolean, onStatus: (String) -> Unit): String {
        connect()
        try {
            subscribe("device/$serial/report")

            val print = JSONObject()
                .put("sequence_id", "0")
                .put("command", "project_file")
                .put("param", "Metadata/plate_1.gcode")
                .put("url", "file:///sdcard/$fileName")
                .put("subtask_name", taskName)
                .put("subtask_id", "0")
                .put("task_id", "0")
                .put("project_id", "0")
                .put("profile_id", "0")
                .put("md5", "")
                .put("bed_type", "auto")
                .put("use_ams", useAms)
                .put("timelapse", false)
                .put("bed_leveling", true)
                .put("flow_cali", false)
                .put("vibration_cali", false)
                .put("layer_inspect", false)
            if (useAms) print.put("ams_mapping", org.json.JSONArray().put(0))
            publish("device/$serial/request", JSONObject().put("print", print).toString())
            log("MQTT > print command sent")

            // ask for a full status report too
            publish(
                "device/$serial/request",
                JSONObject().put("pushing", JSONObject().put("sequence_id", "1").put("command", "pushall")).toString()
            )

            return watch(onStatus)
        } finally {
            try { output.write(byteArrayOf(0xE0.toByte(), 0)); output.flush() } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun watch(onStatus: (String) -> Unit): String {
        val deadline = System.currentTimeMillis() + 45_000
        socket.soTimeout = 5_000
        var lastState = ""
        while (System.currentTimeMillis() < deadline) {
            val pkt = (try { readPacket() } catch (e: SocketTimeoutException) { null }) ?: continue
            val type = (pkt.first.toInt() and 0xF0)
            if (type != 0x30) continue
            val body = pkt.second
            if (body.size < 2) continue
            val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
            val qos = (pkt.first.toInt() shr 1) and 3
            var offset = 2 + topicLen
            if (qos > 0) offset += 2
            if (offset > body.size) continue
            val json = try { JSONObject(String(body, offset, body.size - offset, Charsets.UTF_8)) } catch (_: Exception) { continue }
            val p = json.optJSONObject("print") ?: continue

            if (p.optString("command") == "project_file" && p.optString("result").equals("fail", true)) {
                return "Printer refused the job: ${p.optString("reason", p.toString())}"
            }
            val err = p.optInt("print_error", 0)
            if (err != 0) {
                return "Printer reported error code ${Integer.toHexString(err).uppercase()} (check the printer screen)"
            }
            val state = p.optString("gcode_state", "")
            if (state.isNotEmpty() && state != lastState) {
                lastState = state
                onStatus("Printer state: $state")
                when (state) {
                    "PREPARE", "RUNNING", "SLICING" -> return "Printing started ($state)"
                    "FAILED" -> return "Printer says the print FAILED to start - check the printer screen"
                }
            }
        }
        return if (lastState.isEmpty()) "Command sent - no confirmation yet, check the printer"
        else "Command sent - printer state is $lastState"
    }

    private fun connect() {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, 8883), 10_000)
        raw.soTimeout = 15_000
        socket = Tls.context.socketFactory.createSocket(raw, host, 8883, true) as SSLSocket
        socket.useClientMode = true
        socket.startHandshake()
        input = DataInputStream(socket.inputStream)
        output = socket.outputStream

        val vh = ByteArrayOutputStream()
        writeString(vh, "MQTT")
        vh.write(4)            // protocol level 3.1.1
        vh.write(0xC2)         // username + password + clean session
        vh.write(0); vh.write(60) // keepalive 60s
        writeString(vh, "a1print_" + (System.currentTimeMillis() % 100000))
        writeString(vh, "bblp")
        writeString(vh, accessCode)
        sendPacket(0x10, vh.toByteArray())

        val ack = readPacket() ?: throw MqttException("No reply from printer")
        if ((ack.first.toInt() and 0xF0) != 0x20 || ack.second.size < 2) throw MqttException("Unexpected reply from printer")
        when (ack.second[1].toInt()) {
            0 -> log("MQTT < connected")
            4, 5 -> throw MqttException("Printer rejected the access code (MQTT).")
            else -> throw MqttException("Printer refused connection, code ${ack.second[1]}")
        }
    }

    private fun subscribe(topic: String) {
        val b = ByteArrayOutputStream()
        b.write(0); b.write(1) // packet id
        writeString(b, topic)
        b.write(0) // qos 0
        sendPacket(0x82, b.toByteArray())
        val ack = readPacket()
        if (ack == null || (ack.first.toInt() and 0xF0) != 0x90) log("MQTT: no SUBACK (continuing)")
    }

    private fun publish(topic: String, payload: String) {
        val b = ByteArrayOutputStream()
        writeString(b, topic)
        b.write(payload.toByteArray(Charsets.UTF_8))
        sendPacket(0x30, b.toByteArray())
    }

    private fun sendPacket(header: Int, body: ByteArray) {
        val b = ByteArrayOutputStream()
        b.write(header)
        var len = body.size
        do {
            var digit = len % 128
            len /= 128
            if (len > 0) digit = digit or 0x80
            b.write(digit)
        } while (len > 0)
        b.write(body)
        output.write(b.toByteArray())
        output.flush()
    }

    private fun readPacket(): Pair<Byte, ByteArray>? {
        val h = input.read()
        if (h < 0) throw MqttException("Printer closed the connection")
        var mult = 1
        var len = 0
        while (true) {
            val d = input.readUnsignedByte()
            len += (d and 127) * mult
            if (d and 128 == 0) break
            mult *= 128
            if (mult > 128 * 128 * 128) throw MqttException("Bad packet length")
        }
        val body = ByteArray(len)
        input.readFully(body)
        return h.toByte() to body
    }

    private fun writeString(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        out.write(bytes.size shr 8)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }
}
