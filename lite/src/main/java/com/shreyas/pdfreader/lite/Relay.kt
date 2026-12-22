package com.shreyas.pdfreader.lite

import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Lets the old WebView use the website. Android 4.0 knows only TLS 1.0, which web servers refuse, so
 * the page talks plain HTTP to this class inside the tablet and this class talks TLS 1.3 to the website.
 *
 * It listens on the loopback address only. ponytail: another app on the tablet could use the board
 * through it while the board is open. Add a secret to the local address if unknown apps come on the tablet.
 *
 * @param site address of the relay on the website, https only
 * @param password the password of the website
 */
class Relay(private val tls: Tls, private val site: String, private val password: String) {

    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newFixedThreadPool(4)
    val address = "http://127.0.0.1:${server.localPort}/"

    init {
        Thread {
            try {
                while (true) {
                    val client = server.accept()
                    workers.execute { answer(client) }
                }
            } catch (e: Exception) {
                // The board closed.
            }
        }.start()
    }

    fun stop() {
        server.close()
        workers.shutdownNow()
    }

    private fun answer(client: Socket) {
        try {
            client.soTimeout = 10_000
            val (method, path) = parseRequest(client.getInputStream().bufferedReader()) ?: return
            val out = client.getOutputStream()
            try {
                val reply = ask(method, path)
                if (path == "/" && reply.responseCode != 200) throw IOException("status ${reply.responseCode}")
                val body = (if (reply.responseCode < 400) reply.inputStream else reply.errorStream)?.use { it.readBytes() }
                    ?: ByteArray(0)
                out.write(head(reply.responseCode, reply.contentType, body.size))
                out.write(body)
            } catch (e: IOException) {
                android.util.Log.w("Board", "website: $e")
                // Without any answer the WebView reports an error, and the board shows its waiting screen.
                if (path == "/") return
                out.write(head(502, "text/plain", 0))
            }
            out.flush()
        } catch (e: IOException) {
            // The page went away.
        } finally {
            client.close()  // no use { }: a Socket is not a Closeable on Android 4.0
        }
    }

    private fun ask(method: String, path: String): HttpURLConnection {
        // The website redirects an address with a slash at the end.
        val connection = tls.connect(site + path.removeSuffix("/"))
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false  // the password goes to one address only
        connection.setRequestProperty("Authorization", "Bearer $password")
        if (method == "POST") {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(0)
            connection.outputStream.close()
        }
        return connection
    }

    companion object {
        /** Method and path of an HTTP request without a body, or null. Reads to the end of the head. */
        fun parseRequest(input: BufferedReader): Pair<String, String>? {
            val parts = input.readLine()?.split(' ') ?: return null
            while (!input.readLine().isNullOrEmpty()) Unit
            if (parts.size != 3 || parts[0] !in listOf("GET", "POST") || !parts[1].startsWith("/")) return null
            return parts[0] to parts[1]
        }

        private fun head(status: Int, type: String?, size: Int) = (
            "HTTP/1.1 $status Relay\r\nContent-Type: ${type ?: "text/plain"}\r\nContent-Length: $size\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
            ).toByteArray()
    }
}
