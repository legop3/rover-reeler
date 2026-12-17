package land.otter.reeler

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.InputStream
import java.net.Socket

/** Trusted-LAN HTTP. Mutations require same-origin requests and a custom header;
 * this is not authentication. No arbitrary paths or shell commands are exposed. */
class AdminServer(private val context: Context, private val core: ApplianceCore) : NanoHTTPD("0.0.0.0", PORT) {
    companion object { const val PORT = 8080 }
    override fun createClientHandler(socket:Socket,inputStream:InputStream):ClientHandler {
        // Small live video packets and interactive command responses must
        // not wait for TCP's small-write coalescing algorithm.
        socket.tcpNoDelay=true
        return super.createClientHandler(socket,inputStream)
    }
    override fun serve(session: IHTTPSession): Response {
        val host = session.headers["host"] ?: ""
        val allowedHosts = localAddresses().map { "$it:$PORT" }.toSet() + "localhost:$PORT"
        if (host !in allowedHosts) return json(Response.Status.FORBIDDEN, error("Use the phone's local IP address"))
        return try {
            if (session.method == Method.GET) {
                when (session.uri) {
                    "/" -> asset("index.html", "text/html; charset=utf-8")
                    "/app.js" -> asset("app.js", "application/javascript; charset=utf-8")
                    "/style.css" -> asset("style.css", "text/css; charset=utf-8")
                    "/api/state" -> response(Response.Status.OK, "application/json", core.state())
                    "/api/config/backup" -> response(Response.Status.OK,"application/json",core.configBackup()).apply { addHeader("Content-Disposition","attachment; filename=reeler-config.json") }
                    "/api/photos" -> response(Response.Status.OK,"application/json",core.photoPage(session.parameters["offset"]?.firstOrNull()?.toIntOrNull()?.coerceAtLeast(0) ?: 0))
                    else -> {
                        val path=session.uri
                        val match=Regex("/api/photos/([a-f0-9]{32})\\.jpg").matchEntire(path)
                        val source=match?.groupValues?.get(1)?.let(core::photoSource)
                        if(source!=null)newFixedLengthResponse(Response.Status.OK,"image/jpeg",source.open(),source.length).apply {
                            addHeader("Cache-Control","no-store");addHeader("X-Content-Type-Options","nosniff")
                            if(session.parameters["download"]?.firstOrNull()=="1")addHeader("Content-Disposition","attachment; filename=reeler-${match!!.groupValues[1]}.jpg")
                        } else json(Response.Status.NOT_FOUND,error("Not found"))
                    }
                }
            } else if (session.method == Method.POST) {
                val origin = session.headers["origin"]
                val fetchSite = session.headers["sec-fetch-site"]
                if (session.headers["x-reeler-request"] != "1" || (origin != null && origin != "http://$host") ||
                    fetchSite == "cross-site" || fetchSite == "same-site") {
                    return json(Response.Status.FORBIDDEN, error("Cross-origin request rejected"))
                }
                val length = session.headers["content-length"]?.toIntOrNull()
                val maxBody=if(session.uri=="/api/config/restore")1048576 else 65536
                if (length == null || length !in 2..maxBody || session.headers["transfer-encoding"] != null ||
                    session.headers["content-type"]?.substringBefore(";") != "application/json") {
                    return json(Response.Status.BAD_REQUEST, error("Expected a small JSON request"))
                }
                val data = HashMap<String, String>()
                session.parseBody(data)
                val body = data["postData"] ?: "{}"
                when (session.uri) {
                    "/api/config" -> response(Response.Status.OK, "application/json", core.save(body))
                    "/api/station" -> response(Response.Status.OK, "application/json", core.operate(body))
                    "/api/config/restore" -> response(Response.Status.OK,"application/json",core.operate(JSONObject().put("operation","restoreConfig").put("backup",JSONObject(body)).toString()))
                    "/api/desktop" -> response(Response.Status.OK, "application/json", core.desktop(body,
                        (host=="127.0.0.1:$PORT" || host=="localhost:$PORT") && session.headers["user-agent"].orEmpty().contains("RoverReelerLocal")))
                    "/api/video" -> {
                        val stream=core.openVideo(JSONObject(body).optBoolean("fallback",false))
                        newChunkedResponse(Response.Status.OK,"video/h264",stream).apply {
                            addHeader("Cache-Control","no-store")
                            addHeader("X-Reeler-Stream",stream.token.toString())
                            addHeader("X-Reeler-Video-Format",stream.format)
                            addHeader("X-Content-Type-Options","nosniff")
                        }
                    }
                    "/api/root/check" -> { core.retryRoot(); json(Response.Status.ACCEPTED, JSONObject().put("accepted", true)) }
                    else -> json(Response.Status.NOT_FOUND, error("Not found"))
                }
            } else json(Response.Status.METHOD_NOT_ALLOWED, error("Method not allowed"))
        } catch (e: Exception) {
            val cause = e.cause ?: e
            json(Response.Status.BAD_REQUEST, error((cause.message ?: "Request failed").take(250)))
        }
    }
    private fun error(text: String) = JSONObject().put("error", text)
    private fun json(status: Response.Status, body: JSONObject) = response(status, "application/json", body.toString())
    private fun asset(name: String, mime: String) = response(Response.Status.OK, mime,
        context.assets.open("web/$name").bufferedReader().use { it.readText() })
    private fun response(status: Response.Status, mime: String, text: String): Response =
        newFixedLengthResponse(status, mime, text).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' data: https://files.catbox.moe https://i.ibb.co; media-src 'self' blob:; frame-ancestors 'none'; object-src 'none'; base-uri 'none'")
            addHeader("X-Frame-Options", "DENY")
        }
}
