package app.divan

import android.content.res.AssetManager
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.MIME_PLAINTEXT
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.newFixedLengthResponse
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** One of divan's pages, with what they share (vpn.js) put inside. */
fun AssetManager.page(name: String): String {
    fun text(f: String) = open(f).bufferedReader().use { it.readText() }
    return text(name).replace("<script src=\"vpn.js\"></script>", "<script>${text("vpn.js")}</script>")
}

/** Serves the remote page to phones on the LAN and relays their WebSocket messages. Callbacks run on server threads. */
class RemoteServer private constructor(
    port: Int,
    private val page: String,
    private val pairing: Pairing,
    private val tvName: String,
    private val handler: (JSONObject) -> Unit,
    private val phonesChanged: (List<String>) -> Unit,
) : NanoWSD(port) {
    private val phones = CopyOnWriteArraySet<Phone>()
    private val names get() = phones.map { it.name }

    override fun serve(s: IHTTPSession): Response {
        if (isWebsocketRequested(s) &&
            !pairing.check(s.parameters["k"]?.firstOrNull(), s.parameters["code"]?.firstOrNull())
        ) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "pair first")
        return super.serve(s)
    }

    override fun serveHttp(s: IHTTPSession): Response =
        if (s.uri == "/") newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
        else newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "404")

    override fun openWebSocket(s: IHTTPSession): WebSocket = Phone(s)

    // Socket writes can't happen on the main thread (NetworkOnMainThreadException), so they get their own thread.
    private val out = Executors.newSingleThreadExecutor()
    fun broadcast(json: String) = out.execute { phones.forEach { runCatching { it.send(json) } } }

    /** After a new pairing key: every phone has to pair again. */
    fun dropAll() = out.execute {
        phones.forEach { runCatching { it.close(WebSocketFrame.CloseCode.PolicyViolation, "revoked", false) } }
    }

    private inner class Phone(s: IHTTPSession) : WebSocket(s) {
        val name = phoneName(s.headers["user-agent"])

        override fun onOpen() {
            phones += this
            runCatching { send(JSONObject().put("t", "hello").put("k", pairing.key).put("name", tvName).toString()) }
            phonesChanged(names)
        }

        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) = gone()
        override fun onException(e: IOException) = gone()
        override fun onPong(frame: WebSocketFrame) {}
        override fun onMessage(frame: WebSocketFrame) {
            runCatching { handler(JSONObject(frame.textPayload)) }
        }

        private fun gone() {
            if (phones.remove(this)) phonesChanged(names)
        }
    }

    companion object {
        fun start(
            assets: AssetManager,
            pairing: Pairing,
            tvName: String,
            handler: (JSONObject) -> Unit,
            phonesChanged: (List<String>) -> Unit,
        ): RemoteServer? {
            val page = assets.page("remote.html")
            for (port in 8080..8089) {
                val s = RemoteServer(port, page, pairing, tvName, handler, phonesChanged)
                try {
                    s.start(0, true) // 0 = no read timeout, otherwise idle sockets drop after 5 s
                    return s
                } catch (_: IOException) {
                }
            }
            return null
        }
    }
}
