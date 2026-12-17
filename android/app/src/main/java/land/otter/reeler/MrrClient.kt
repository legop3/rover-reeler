package land.otter.reeler

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.github.fge.jsonpatch.JsonPatch
import io.socket.client.Ack
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONObject
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** All mutable state and socket callbacks are serialized on the appliance executor. */
class MrrClient(
    private val executor: ScheduledExecutorService,
    private val changed: () -> Unit,
    private val log: (String) -> Unit,
    private val onReady: () -> Unit,
    private val onCommand: (String) -> String
) {
    private val mapper = ObjectMapper()
    private var socket: Socket? = null
    private var config = Config()
    private var connectionEpoch = 0L
    private var session: JsonNode? = null
    private var revision: Long? = null
    private var resyncPending = false
    private var lastReplyAt = 0L
    private val seen = LinkedHashSet<String>()
    var state = "Not configured"
        private set
    var ready = false
        private set
    val mode: String? get() = session?.get("mode")?.asText()
    @Volatile private var currentAudience=Audience()
    internal fun audience()=currentAudience
    private fun refreshAudience(){currentAudience=Audience.from(session.takeIf { ready&&!resyncPending })}

    fun configure(next: Config, root: Boolean) {
        val same = config.server == next.server && config.nickname == next.nickname &&
            config.command == next.command && (socket != null) == (root && next.server.isNotEmpty())
        config = next
        if (same) return
        close()
        if (!root || next.server.isEmpty()) {
            state = if (!root) "Waiting for root" else "Not configured"
            changed()
            return
        }
        try {
            val options = IO.Options.builder()
                .setTransports(arrayOf("websocket", "polling"))
                .setReconnection(true)
                .setReconnectionDelay(1000)
                .setReconnectionDelayMax(15000)
                .setForceNew(true)
                .build()
            val client = IO.socket(next.server, options)
            socket = client
            fun listen(event: String, handler: (Array<out Any>) -> Unit) {
                client.on(event) { args ->
                    executor.execute { if (socket === client) handler(args) }
                }
            }
            listen(Socket.EVENT_CONNECT) {
                val epoch = ++connectionEpoch
                resetSession()
                state = "Joining spectator role"
                changed()
                acknowledge(client, epoch, "nickname:set", JSONObject().put("nickname", config.nickname)) { error ->
                    if (error != null) setupFailed(error, client, epoch)
                    else acknowledge(client, epoch, "session:setRole", JSONObject().put("role", "spectator")) { roleError ->
                        if (roleError != null) setupFailed(roleError, client, epoch)
                        else {
                            ready = true
                            refreshAudience()
                            state = "Connected as spectator"
                            log("MRR spectator connected")
                            changed()
                            onReady()
                        }
                    }
                }
            }
            listen(Socket.EVENT_DISCONNECT) {
                ++connectionEpoch
                resetSession()
                state = "Disconnected; reconnecting"
                changed()
            }
            listen(Socket.EVENT_CONNECT_ERROR) {
                state = "Connection failed; retrying"
                changed()
            }
            listen("session:sync") { args ->
                try {
                    val snapshot = args.getOrNull(0) as? JSONObject ?: error("Missing snapshot")
                    val nextRevision = args.getOrNull(1) as? Number ?: error("Missing revision")
                    session = mapper.readTree(snapshot.toString())
                    revision = nextRevision.toLong()
                    resyncPending = false
                    refreshAudience()
                    changed()
                } catch (_: Exception) { requestResync(client) }
            }
            listen("session:patch") { args ->
                if (!resyncPending) {
                    try {
                        val payload = args.getOrNull(0) as? JSONObject ?: error("Missing patch")
                        val rev = payload.getLong("revision")
                        val current = session ?: error("Missing snapshot")
                        require(rev == (revision ?: -1L) + 1)
                        session = JsonPatch.fromJson(mapper.readTree(payload.getJSONArray("operations").toString())).apply(current)
                        revision = rev
                        refreshAudience()
                        changed()
                    } catch (_: Exception) { requestResync(client) }
                }
            }
            // chat:init is deliberately not a command source.
            listen("chat:message") { args ->
                val msg = args.getOrNull(0) as? JSONObject
                if (ready && msg != null && !msg.optBoolean("bot") && !msg.optBoolean("hidden") &&
                    msg.optString("nickname") != config.nickname) {
                    val id = msg.optString("id", "")
                    if (id.isNotEmpty() && !seen.add(id)) return@listen
                    if (seen.size > 256) seen.remove(seen.first())
                    val command = publicCommand(msg.optString("text"), config.command, config.profiles.map { it.id }.toSet())
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (command != null && now - lastReplyAt >= 1500) {
                        lastReplyAt = now
                        val response=onCommand(command)
                        // Only a current public session assignment identifies a chat requester.
                        val who=if(command in config.profiles.map { it.id })audience().requester(msg.optString("socketId")) else null
                        send(if(who==null)response else "$who: $response")
                    }
                }
            }
            state = "Connecting"
            changed()
            client.connect()
        } catch (e: Exception) {
            state = "Connection setup failed"
            log("MRR setup: ${e.message}")
            changed()
        }
    }

    private fun acknowledge(client: Socket, epoch: Long, event: String, payload: JSONObject, callback: (String?) -> Unit) {
        var finished = false
        fun finish(error: String?) {
            if (finished || socket !== client || connectionEpoch != epoch) return
            finished = true
            callback(error)
        }
        client.emit(event, payload, Ack { args ->
            executor.execute {
                val response = args.getOrNull(0) as? JSONObject
                val error = response?.optString("error", "")?.takeIf { it.isNotBlank() && it != "null" }
                finish(error)
            }
        })
        executor.schedule({ finish("$event timed out") }, 8, TimeUnit.SECONDS)
    }

    private fun setupFailed(error: String, client: Socket, epoch: Long) {
        ready = false
        refreshAudience()
        state = "Spectator setup rejected: ${error.take(160)}"
        log(state)
        changed()
        // Keep retries bounded in rate; role rejection is not a successful connection.
        executor.schedule({
            if (socket === client && connectionEpoch == epoch && !ready) {
                client.disconnect()
                client.connect()
            }
        }, 30, TimeUnit.SECONDS)
    }
    private fun requestResync(client: Socket) {
        session = null
        revision = null
        refreshAudience()
        if (!resyncPending) {
            resyncPending = true
            client.emit("session:resync")
            val epoch = connectionEpoch
            executor.schedule({
                if (socket === client && epoch == connectionEpoch && resyncPending) {
                    resyncPending = false
                    requestResync(client)
                }
            }, 15, TimeUnit.SECONDS)
        }
        changed()
    }
    fun send(text: String) {
        val client = socket ?: return
        if (!ready || !client.connected()) return
        acknowledge(client, connectionEpoch, "chat:send", JSONObject().put("text", text).put("bot", true)) { error ->
            if (error != null) log("MRR message not confirmed: $error")
        }
    }
    /** Capture uploads require a delivery result. Never retry an ambiguous
     * acknowledgment or move a pending photo to a different connection. */
    fun sendConfirmed(text:String,done:(String?)->Unit):Boolean {
        val client=socket ?: return false
        if(!ready||!client.connected())return false
        val epoch=connectionEpoch
        var finished=false
        fun finish(error:String?) {
            if(finished)return
            finished=true
            done(if(socket!==client||connectionEpoch!=epoch)"Connection changed; delivery uncertain" else error)
        }
        executor.schedule({finish("Chat acknowledgment timed out")},8,TimeUnit.SECONDS)
        try {
            client.emit("chat:send",JSONObject().put("text",text).put("bot",true),Ack { args->
                executor.execute {
                    val response=args.getOrNull(0) as? JSONObject
                    val error=response?.optString("error","")?.takeIf { it.isNotBlank()&&it!="null" }
                    finish(error)
                }
            })
        } catch(e:Exception) { finish("Chat send failed") }
        return true
    }
    private fun resetSession() {
        ready = false
        session = null
        revision = null
        resyncPending = false
        refreshAudience()
    }
    fun close() {
        val old = socket
        socket = null
        ++connectionEpoch
        resetSession()
        old?.off()
        old?.disconnect()
    }
}
