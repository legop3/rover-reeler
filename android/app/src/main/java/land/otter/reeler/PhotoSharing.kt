package land.otter.reeler

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

internal interface PhotoHost {
    fun upload(source:PhotoSource,settings:PhotoSettings):String
}

/** Shared bounded multipart transport. The provider chooses the endpoint,
 * fields and response parser. No implicit redirect or cross-provider retry. */
internal class MultipartPhotoUpload(private val endpoint:URL) {
    fun upload(source:PhotoSource,fields:Map<String,String>,fileField:String):String {
        check(source.length>0){"Photo image unavailable"}
        val boundary="reeler"+UUID.randomUUID().toString().replace("-","")
        val prefix=(fields.entries.joinToString(""){(name,value)->
            "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
        }+"--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray(Charsets.UTF_8)
        val suffix="\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)
        val connection=endpoint.openConnection() as HttpURLConnection
        try {
            connection.requestMethod="POST";connection.doOutput=true;connection.instanceFollowRedirects=false
            connection.connectTimeout=10000;connection.readTimeout=20000
            connection.setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary")
            connection.setRequestProperty("User-Agent","RoverReeler/PhotoBooth")
            connection.setFixedLengthStreamingMode(prefix.size.toLong()+source.length+suffix.size)
            connection.outputStream.use { out->out.write(prefix);source.open().use { it.copyTo(out) };out.write(suffix) }
            val code=connection.responseCode
            if(code !in 200..299)throw PhotoUploadRejected("Image host returned HTTP $code",code in 400..499 && code!=408)
            return connection.inputStream.use { input->
                val bytes=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(4096)
                while(true){val n=input.read(buffer);if(n<0)break;check(bytes.size()+n<=65536){"Invalid image host response"};bytes.write(buffer,0,n)}
                bytes.toString("UTF-8").trim()
            }
        }finally{connection.disconnect()}
    }
}
internal class PhotoUploadRejected(message:String,val definite:Boolean):Exception(message)
internal fun directPhotoUrl(value:String,host:String):String {
    val uri=runCatching { URI(value) }.getOrNull()
    check(uri!=null&&uri.scheme=="https"&&uri.host==host&&uri.userInfo==null&&uri.port==-1&&
        uri.rawQuery==null&&uri.rawFragment==null&&uri.path.matches(Regex("/[A-Za-z0-9_./-]+\\.(?i:jpg|jpeg|png|webp)"))&&value.length<=1024){"Image host did not return a valid direct image URL"}
    return value
}
internal class CatboxHost(private val transport:MultipartPhotoUpload=MultipartPhotoUpload(URL("https://catbox.moe/user/api.php"))):PhotoHost {
    override fun upload(source:PhotoSource,settings:PhotoSettings):String =
        directPhotoUrl(transport.upload(source,mapOf("reqtype" to "fileupload"),"fileToUpload"),"files.catbox.moe")
}
internal class ImgBBHost(private val transport:MultipartPhotoUpload=MultipartPhotoUpload(URL("https://api.imgbb.com/1/upload"))):PhotoHost {
    override fun upload(source:PhotoSource,settings:PhotoSettings):String {
        val fields=linkedMapOf("key" to settings.apiKey)
        if(settings.expiration>0)fields["expiration"]=settings.expiration.toString()
        val result=JSONObject(transport.upload(source,fields,"image"))
        check(result.optBoolean("success")){"Image host reported a failure"}
        return directPhotoUrl(result.getJSONObject("data").getString("url"),"i.ibb.co")
    }
}
internal class ConfiguredPhotoHost:PhotoHost {
    private val catbox=CatboxHost()
    private val imgbb=ImgBBHost()
    override fun upload(source:PhotoSource,settings:PhotoSettings):String = when(settings.provider){
        "catbox"->catbox.upload(source,settings)
        "imgbb"->imgbb.upload(source,settings)
        else->error("Unsupported image host")
    }
}
internal fun uploadFailure(error:Throwable,provider:String):Pair<PhotoState,String> = when(error){
    is java.net.UnknownHostException -> PhotoState.FAILED to "Cannot resolve $provider. Check the phone's DNS or network."
    is java.net.ConnectException -> PhotoState.FAILED to "Could not connect to $provider. Check the network."
    is PhotoUploadRejected -> (if(error.definite)PhotoState.FAILED else PhotoState.UNCERTAIN) to (error.message ?: "Host rejected upload")
    else -> PhotoState.UNCERTAIN to "Upload not confirmed by $provider. Check the image host before retrying."
}

/** Check the same public image URL used by chat bridges. A bounded GET
 * (rather than HEAD alone) confirms an actual image response. */
internal fun publicPhotoReady(url:String):Boolean {
    val uri=URI(url)
    val host=uri.host ?: return false
    if(host !in setOf("files.catbox.moe","i.ibb.co"))return false
    directPhotoUrl(url,host)
    val connection=uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects=false;connection.connectTimeout=5000;connection.readTimeout=5000
        connection.setRequestProperty("Range","bytes=0-1023")
        connection.setRequestProperty("User-Agent","RoverReeler/PhotoBooth")
        val code=connection.responseCode
        if(code !in setOf(200,206)||connection.contentType?.substringBefore(';')?.lowercase()?.startsWith("image/")!=true)return false
        return connection.inputStream.use { it.read()>=0 }
    }finally{connection.disconnect()}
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
    private val host:PhotoHost=ConfiguredPhotoHost(),
    private val now:()->Long=System::currentTimeMillis,
    private val ready:(String)->Boolean=::publicPhotoReady
):AutoCloseable {
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    val active get()=busy
    private var closed=false
    private fun settings(record:PhotoRecord):PhotoSettings? {
        val c=config()
        if(record.server!=c.server)return null
        return c.profiles.firstOrNull { it.id==record.profile && it.kind==ActivityKind.PHOTO_BOOTH && it.photo.sharing }?.photo
    }
    fun retry(id:String,reupload:Boolean=false){
        val old=library.get(id) ?: error("Photo not found")
        val c=config()
        check(c.server.isNotEmpty()){"Configure the MRR server first"}
        check(c.profiles.any { it.id==old.profile && it.kind==ActivityKind.PHOTO_BOOTH && it.photo.sharing }){"Enable photo sharing in this photo's activity first"}
        library.retry(id,c.server,reupload);changed()
    }
    fun tick(){
        if(closed||busy)return
        val candidates=library.pending().filter { settings(it)!=null && (it.state!=PhotoState.UPLOADED||now()>=it.publishAfter) }
        // Unsaved photos are the most vulnerable. Attempt hosting immediately
        // even if MRR chat is offline, then post only when connected.
        val record=candidates.firstOrNull { it.storage==PhotoStorage.MEMORY&&it.state==PhotoState.QUEUED }
            ?: candidates.firstOrNull { connected()&&config().server.isNotEmpty() } ?: return
        val settings=settings(record) ?: return
        if(record.state==PhotoState.UPLOADED){
            // Settling time is durable. Availability checks are read-only,
            // off core, and do not advance the durable chat state until ready.
            busy=true;changed()
            worker.execute {
                val accessible=runCatching { ready(record.url) }.getOrDefault(false)
                enqueue {
                    if(!closed){
                        busy=false
                        val current=library.get(record.id)
                        if(current!=null&&current.state==PhotoState.UPLOADED&&current.url==record.url&&settings(current)!=null){
                            if(!accessible){
                                library.update(current.id){it.copy(publishAfter=now()+15000,detail="Waiting for public image host; will retry")}
                            }else if(connected())sendPhoto(current)
                        }
                        changed()
                    }
                }
            }
            return
        }
        val source=library.source(record.id) ?: run {
            library.update(record.id){it.copy(state=PhotoState.FAILED,detail="No retained image to upload")};changed();return
        }
        library.update(record.id){it.copy(state=PhotoState.UPLOADING,detail="Uploading photo")}
        busy=true;changed()
        worker.execute {
            val result=runCatching { host.upload(source,settings) }
            enqueue {
                if(!closed){
                    try{
                        result.onSuccess { url->library.update(record.id){it.copy(state=PhotoState.UPLOADED,url=url,publishAfter=now()+5000,detail="Waiting for public image host")} }
                            .onFailure { error->val (state,detail)=uploadFailure(error,settings.provider);library.update(record.id){it.copy(state=state,detail=detail)};log(detail) }
                    }finally{busy=false;changed()}
                }
            }
        }
    }
    private fun sendPhoto(record:PhotoRecord){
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
    }
    override fun close(){closed=true;worker.shutdownNow()}
}
