package com.pocketstrike.ar

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Minimal client for the laptop server: one TCP socket, one JSON object per line.
 * All callbacks are delivered on the main thread.
 */
class NetClient(
    private val host: String,
    private val port: Int,
    private val onOpen: () -> Unit,
    private val onMessage: (JSONObject) -> Unit,
    private val onClosed: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var closed = false

    fun connect() {
        val t = Thread {
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 5000)
                socket = s
                main.post { if (!closed) onOpen() }
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    val obj = try {
                        JSONObject(line)
                    } catch (e: Exception) {
                        continue
                    }
                    main.post { if (!closed) onMessage(obj) }
                }
                finish("Connection closed by the server.")
            } catch (e: Exception) {
                if (socket == null) {
                    finish("Could not connect to $host:$port. Check the IP address, that both devices are on the same Wi-Fi, and that the server is running.")
                } else {
                    finish("Connection lost.")
                }
            }
        }
        t.isDaemon = true
        t.start()
    }

    private fun finish(reason: String) {
        main.post {
            if (!closed) {
                closed = true
                onClosed(reason)
            }
        }
    }

    fun send(o: JSONObject) {
        if (closed) return
        val s = socket ?: return
        try {
            writer.execute {
                try {
                    val out = s.getOutputStream()
                    out.write((o.toString() + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                } catch (e: Exception) {
                    // the reader thread reports the broken connection
                }
            }
        } catch (e: Exception) {
        }
    }

    fun close() {
        closed = true
        try {
            socket?.close()
        } catch (e: Exception) {
        }
        try {
            writer.shutdown()
        } catch (e: Exception) {
        }
    }
}
