package land.otter.reeler

import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One root grant per service lifetime. The native broker owns every grab and
 * accepts only typed fixed operations over the private subprocess pipes. */
class RootAccess(private val context: Context) : AutoCloseable {
    data class Result(val ok: Boolean, val message: String)
    data class Reply(val code: Int, val rows: List<String>)
    private data class Request(val future: CompletableFuture<Reply> = CompletableFuture(), val rows: MutableList<String> = ArrayList())
    private data class Listener(val press: (InputCode) -> Unit, val stopped: () -> Unit)
    private val helper = File(context.applicationInfo.nativeLibraryDir, "libreeler_input.so")
    private val sequence = AtomicInteger()
    private val requests = ConcurrentHashMap<Int, Request>()
    private val listeners = ConcurrentHashMap<Int, Listener>()
    private val videos = ConcurrentHashMap<Int, VideoStream>()
    private val screenServer:File by lazy {
        val target=File(context.filesDir,"scrcpy-server-v3.3.4.jar")
        val expected="8588238c9a5a00aa542906b6ec7e6d5541d9ffb9b5d0f6e1bc0e365e2303079e"
        fun valid(file:File):Boolean {
            if(!file.isFile)return false
            val hash=java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input->
                val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}
            }
            return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }==expected
        }
        if(!valid(target)){
            val temp=File.createTempFile("screen-",".jar",context.filesDir)
            try {
                context.assets.open("screen/scrcpy-server.jar").use { input->temp.outputStream().use { input.copyTo(it) } }
                check(valid(temp)) { "Screen encoder asset failed verification" }
                check(temp.setReadOnly()) { "Could not protect screen encoder asset" }
                if(target.exists())check(target.delete())
                check(temp.renameTo(target)) { "Could not install screen encoder asset" }
            } finally { temp.delete() }
        }
        check(target.setReadOnly()) { "Could not protect screen encoder asset" }
        target
    }
    // Never let a slow HTTP client block the broker reader. On overflow
    // terminate the whole stream instead of dropping arbitrary H.264 bytes.
    class VideoStream(val token:Int,val width:Int,val height:Int,private val stop:()->Unit):InputStream() {
        private data class Packet(val bytes:ByteArray,val at:Long=android.os.SystemClock.elapsedRealtime())
        private val queue=ArrayBlockingQueue<Packet>(64)
        private val ended=AtomicBoolean(false)
        private var current=ByteArray(0)
        private var offset=0
        @Volatile var format="raw"
            internal set
        val active get()=!ended.get()
        fun offer(bytes:ByteArray) {
            if(!active)return
            val now=android.os.SystemClock.elapsedRealtime()
            if((queue.peek()?.let { now-it.at>500 }==true) || !queue.offer(Packet(bytes,now)))close()
        }
        fun finish() { if(ended.compareAndSet(false,true)) { queue.clear(); queue.offer(Packet(ByteArray(0))) } }
        override fun close() { if(active) { finish(); stop() } }
        override fun read():Int { val b=ByteArray(1); return if(read(b,0,1)<0) -1 else b[0].toInt() and 255 }
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            if(len==0)return 0
            if(!active)return -1
            if(offset>=current.size) {
                val packet=queue.poll(30,TimeUnit.SECONDS) ?: run { close(); return -1 }
                if(android.os.SystemClock.elapsedRealtime()-packet.at>500){close();return -1}
                current=packet.bytes
                offset=0
                if(current.isEmpty() || !active)return -1
            }
            val n=minOf(len,current.size-offset)
            current.copyInto(b,off,offset,offset+n);offset+=n
            return n
        }
    }
    fun startVideo(width:Int,height:Int,fallback:Boolean=false):VideoStream {
        val token=sequence.incrementAndGet()
        videos.values.toList().forEach { it.close() }
        val video=VideoStream(token,width,height) {
            videos.remove(token)
            runCatching {
                val (id,req)=submit("stopvideo $token")
                req.future.whenComplete { _,_->requests.remove(id) }
            }
        }
        videos[token]=video
        try {
            val scale=minOf(1.0,960.0/maxOf(width,height))
            fun even(n:Int)=((n*scale).toInt()/2*2).coerceAtLeast(16)
            val jar=if(fallback)"legacy" else runCatching { screenServer.absolutePath }.getOrDefault("legacy")
            val (id,req)=submit("video $token ${even(width)} ${even(height)} $jar")
            try {
                val reply=req.future.get(4,TimeUnit.SECONDS)
                check(reply.code==0) { "Android screen encoder failed to start" }
                video.format=reply.rows.firstOrNull { it=="scrcpy" || it=="raw" } ?: "raw"
            } finally { requests.remove(id) }
        } catch(e:Exception) { video.close();throw e }
        return video
    }
    @Volatile private var process: Process? = null
    private val mutex = Any()
    val alive: Boolean get() = process?.isAlive == true

    private fun open() = synchronized(mutex) {
        if (alive) return@synchronized
        if (process != null) disconnect()
        check(helper.canExecute() && !helper.absolutePath.contains("'")) { "Native root broker unavailable" }
        val child = ProcessBuilder("su", "-c", "exec '${helper.absolutePath}' serve").redirectErrorStream(true).start()
        process = child
        Thread({
            try {
                child.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (process !== child) return@forEach
                        val parts = line.split(' ', limit = 3)
                        val id = parts.getOrNull(1)?.toIntOrNull() ?: return@forEach
                        val value = parts.getOrNull(2) ?: ""
                        when (parts[0]) {
                            "D" -> requests[id]?.rows?.add(value)
                            "R" -> requests.remove(id)?.let { it.future.complete(Reply(value.toIntOrNull() ?: 1, it.rows.toList())) }
                            "P" -> {
                                val p = value.split(' ')
                                val code = runCatching { InputCode(p[0].toInt(),p[1].toInt(),p[2].toInt()) }.getOrNull()
                                if (code != null) listeners[id]?.press?.invoke(code)
                            }
                            "X" -> listeners.remove(id)?.stopped?.invoke()
                            "V" -> videos[id]?.offer(Base64.decode(value,Base64.DEFAULT))
                            "E" -> videos.remove(id)?.finish()
                        }
                    }
                }
            } catch (_: Exception) {
                // EOF or broken pipe is a lost root session, not a new permission request.
            } finally {
                synchronized(mutex) { if (process === child) disconnect() }
            }
        }, "reeler-root-broker").apply { isDaemon = true }.start()
    }
    private fun disconnect() {
        val old = process; process = null
        runCatching { old?.outputStream?.close() }; old?.destroy()
        requests.values.forEach { it.future.completeExceptionally(IllegalStateException("Root session disconnected")) }
        requests.clear()
        videos.values.forEach { it.finish() }; videos.clear()
        val callbacks = listeners.values.toList(); listeners.clear()
        callbacks.forEach { it.stopped() }
    }
    private fun submit(command: String): Pair<Int, Request> = synchronized(mutex) {
        val p = process ?: error("Root session not connected")
        check(p.isAlive) { "Root session disconnected" }
        check(command.matches(Regex("[a-zA-Z0-9_./ \\$-]+")))
        val id = sequence.incrementAndGet()
        val request = Request()
        requests[id] = request
        try { p.outputStream.write("$id $command\n".toByteArray(Charsets.US_ASCII)); p.outputStream.flush() }
        catch(e: Exception) { requests.remove(id); disconnect(); throw e }
        id to request
    }
    fun request(command: String, seconds: Long = 20): Reply {
        val (id, request) = submit(command)
        return try { request.future.get(seconds, TimeUnit.SECONDS) }
        catch (e: Exception) { synchronized(mutex) { disconnect() }; throw e }
        finally { requests.remove(id) }
    }
    private fun execute(command: String): Result = try {
        val reply = request(command)
        val detail=reply.rows.joinToString(" ").trim().take(800)
        val ok=reply.code==0 && !detail.contains("Error:",ignoreCase=true) && !detail.contains("Error type",ignoreCase=true) &&
            !detail.contains("Exception",ignoreCase=true) && !detail.contains("Status: timeout",ignoreCase=true)
        Result(ok,if(ok) detail.ifBlank { "OK" } else "$command failed (${reply.code}): ${detail.ifBlank { "Android returned no diagnostic output" }}")
    } catch (e: Exception) { Result(false, e.message ?: "Root operation failed") }
    fun check(): Result = try {
        open()
        val reply = request("check", 30)
        if (reply.code == 0) Result(true,"Root granted") else { close(); Result(false,"Root denied") }
    } catch (e: Exception) { close(); Result(false,e.message ?: "Root unavailable") }
    internal fun provision(step:ProvisionStep)=execute(step.command)
    internal fun installUpdate():Result=try {
        val user=android.os.Process.myUid()/100000
        val reply=request("installupdate $user",200)
        val detail=reply.rows.joinToString(" ").trim().take(800)
        Result(reply.code==0&&detail.split(Regex("\\s+")).contains("Success"),
            detail.ifBlank { "Android installer returned code ${reply.code}" })
    }catch(e:Exception){Result(false,e.message ?: "Android installation failed")}
    fun screen(on: Boolean) = execute(if (on) "screen on" else "screen off")
    fun dismissKeyguard()=execute("dismisskeyguard")
    fun launch(profile: ActivityProfile): Result {
        val pm=context.packageManager
        val component=pm.getLaunchIntentForPackage(profile.packageId)?.component
            ?: pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(profile.packageId),0).firstOrNull()?.activityInfo?.let { ComponentName(it.packageName,it.name) }
            ?: return Result(false,"No launchable activity found for ${profile.title}")
        return execute("launch ${component.flattenToString()}")
    }
    fun returnToEditor()=execute("editor")
    fun launchBooth()=execute("booth")
    fun tap(x:Int,y:Int)=execute("tap $x $y")
    fun swipe(x:Int,y:Int,toX:Int,toY:Int,ms:Int)=execute("swipe $x $y $toX $toY $ms")
    fun desktopKey(code:Int)=execute("desktopkey $code")
    fun key(code: Int) = execute("key $code")
    fun grab(device: ControllerDevice, ready: () -> Unit, press: (InputCode) -> Unit, stopped: () -> Unit): Int {
        val token = sequence.incrementAndGet()
        listeners[token] = Listener(press, stopped)
        try {
            val (id, req) = submit("grab $token ${device.path} ${device.id}")
            req.future.whenComplete { reply, failure ->
                if (failure != null || reply.code != 0) listeners.remove(token)?.stopped?.invoke()
                else if (listeners.containsKey(token)) ready()
                requests.remove(id)
            }
            return token
        } catch(e: Exception) { listeners.remove(token); throw e }
    }
    fun release(token: Int) {
        listeners.remove(token)
        runCatching {
            val (id, req) = submit("release $token")
            req.future.whenComplete { _, _ -> requests.remove(id) }
        }
    }
    override fun close() = synchronized(mutex) { disconnect() }
}
