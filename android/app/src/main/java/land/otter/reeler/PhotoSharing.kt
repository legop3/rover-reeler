package land.otter.reeler

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

internal interface PhotoHost {
    fun upload(file:File,settings:PhotoSettings):String
}

/** Provider contract lives outside the camera and activity runtime. */
internal class ImgBBHost:PhotoHost {
    override fun upload(file:File,settings:PhotoSettings):String {
        check(file.isFile && file.length() in 1..PhotoLibrary.MAX_IMAGE_BYTES){"Local image unavailable"}
        val boundary="reeler"+UUID.randomUUID().toString().replace("-","")
        fun field(name:String,value:String)="--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
        val prefix=(field("key",settings.apiKey)+(if(settings.expiration>0)field("expiration",settings.expiration.toString())else "")+
            "--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray(Charsets.UTF_8)
        val suffix="\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        val connection=URL("https://api.imgbb.com/1/upload").openConnection() as HttpURLConnection
        try {
            connection.requestMethod="POST";connection.doOutput=true;connection.instanceFollowRedirects=false
            connection.connectTimeout=10000;connection.readTimeout=20000
            connection.setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(prefix.size.toLong()+file.length()+suffix.size)
            connection.outputStream.use { out->out.write(prefix);file.inputStream().use { it.copyTo(out) };out.write(suffix) }
            val code=connection.responseCode
            if(code !in 200..299)throw IllegalStateException("Image host rejected upload (HTTP $code)")
            val result=connection.inputStream.use { input->
                val bytes=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(4096)
                while(true){val n=input.read(buffer);if(n<0)break;check(bytes.size()+n<=65536){"Invalid image host response"};bytes.write(buffer,0,n)}
                JSONObject(bytes.toString("UTF-8"))
            }
            check(result.optBoolean("success")){"Image host reported a failure"}
            val url=result.getJSONObject("data").getString("url")
            val uri=URI(url)
            check(uri.scheme=="https" && uri.host=="i.ibb.co" && uri.userInfo==null && uri.path.isNotBlank() && url.length<=1024){"Image host did not return a valid direct image URL"}
            return url
        }finally{connection.disconnect()}
    }
}

/** Only the core executor drives tick/retry. Upload runs in a separate
 * single-worker executor. The durable state machine avoids automatic replay
 * after an ambiguous upload or chat acknowledgment. Offline photos stay local. */
internal class PhotoSharing(
    private val library:PhotoLibrary,
    private val config:()->Config,
    private val connected:()->Boolean,
    private val post:(String,(String?)->Unit)->Boolean,
    private val enqueue:(()->Unit)->Unit,
    private val changed:()->Unit,
    private val log:(String)->Unit,
    private val host:PhotoHost=ImgBBHost()
):AutoCloseable {
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    private var closed=false
    private fun settings(record:PhotoRecord):PhotoSettings? {
        val c=config()
        if(c.server.isEmpty()||record.server!=c.server)return null
        return c.profiles.firstOrNull { it.id==record.profile && it.kind==ActivityKind.PHOTO_BOOTH && it.photo.sharing }?.photo
    }
    fun retry(id:String){
        val old=library.get(id) ?: error("Photo not found")
        val c=config()
        check(c.server.isNotEmpty()){"Configure the MRR server first"}
        check(c.profiles.any { it.id==old.profile && it.kind==ActivityKind.PHOTO_BOOTH && it.photo.sharing }){"Enable photo sharing in this photo's activity first"}
        library.retry(id,c.server);changed()
    }
    fun tick(){
        if(closed||busy||!connected())return
        val record=library.all().asReversed().firstOrNull { it.state in setOf(PhotoState.QUEUED,PhotoState.UPLOADED)&&settings(it)!=null } ?: return
        val settings=settings(record) ?: return
        if(record.state==PhotoState.UPLOADED){
            library.update(record.id){it.copy(state=PhotoState.POSTING,detail="Sending photo to MRR")}
            busy=true;changed()
            val started=post("${record.title}:\n${record.url}"){error->
                if(closed)return@post
                try{
                    library.update(record.id){it.copy(state=if(error==null)PhotoState.SHARED else PhotoState.UNCERTAIN,
                        detail=if(error==null)"Posted to MRR" else "Chat delivery not confirmed. Check chat before retrying.")}
                    log(if(error==null)"Photo shared to MRR" else "Photo chat delivery uncertain")
                }finally{busy=false;changed()}
            }
            if(!started){library.update(record.id){it.copy(state=PhotoState.UPLOADED,detail="Waiting for MRR connection")};busy=false;changed()}
            return
        }
        val file=library.file(record.id) ?: return
        library.update(record.id){it.copy(state=PhotoState.UPLOADING,detail="Uploading photo")}
        busy=true;changed()
        worker.execute {
            val result=runCatching { host.upload(file,settings) }
            enqueue {
                if(!closed){
                    try{
                        result.onSuccess { url->library.update(record.id){it.copy(state=PhotoState.UPLOADED,url=url,detail="Waiting to post to MRR")} }
                            .onFailure { library.update(record.id){it.copy(state=PhotoState.UNCERTAIN,detail="Upload not confirmed. Check the image host before retrying.")};log("Photo upload not confirmed") }
                    }finally{busy=false;changed()}
                }
            }
        }
    }
    override fun close(){closed=true;worker.shutdownNow()}
}
