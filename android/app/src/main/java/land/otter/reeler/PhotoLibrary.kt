package land.otter.reeler

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.UUID

internal enum class PhotoState { LOCAL, QUEUED, UPLOADING, UPLOADED, POSTING, SHARED, FAILED, UNCERTAIN }
internal enum class PhotoStorage { LOCAL, MEMORY, HOSTED }
internal data class PhotoRecord(
    val id:String,val created:Long,val profile:String,val title:String,val server:String,
    val state:PhotoState,val url:String="",val detail:String="",val storage:PhotoStorage=PhotoStorage.LOCAL,
    val publishAfter:Long=0L
) {
    fun json()=JSONObject().put("id",id).put("created",created).put("profile",profile)
        .put("title",title).put("server",server).put("state",state.name).put("url",url).put("detail",detail).put("storage",storage.name).put("publishAfter",publishAfter)
    companion object {
        fun parse(j:JSONObject)=PhotoRecord(j.getString("id"),j.getLong("created"),j.optString("profile"),
            j.optString("title","Photo Booth"),j.optString("server"),PhotoState.valueOf(j.getString("state")),
            j.optString("url"),j.optString("detail"),PhotoStorage.valueOf(j.optString("storage","LOCAL")),j.optLong("publishAfter",0L))
    }
}

/** Identical upload/download path for a saved JPEG and a volatile fallback.
 * Byte arrays are privately owned by the library and never mutated. */
internal sealed class PhotoSource {
    abstract val length:Long
    abstract fun open():InputStream
    class Disk(private val file:File):PhotoSource() {
        override val length=file.length()
        override fun open()=file.inputStream()
    }
    class Memory(private val bytes:ByteArray):PhotoSource() {
        override val length=bytes.size.toLong()
        override fun open()=bytes.inputStream()
    }
}

/** No photo count, total size or free-space admission policy. Attempt the
 * atomic local write first. If it actually fails, use bounded temporary RAM
 * for explicitly opted-in sharing. Never evict an original to admit another. */
internal class PhotoLibrary(private val dir:File) {
    companion object {
        const val FALLBACK_BYTES=16L*1024*1024
        const val FALLBACK_IMAGES=4
        const val PAGE_SIZE=24
        fun validId(id:String)=id.matches(Regex("[a-f0-9]{32}"))
    }
    private val records=LinkedHashMap<String,PhotoRecord>()
    private val durable=HashMap<String,PhotoRecord>()
    private val sizes=HashMap<String,Long>()
    private val memory=HashMap<String,ByteArray>()
    private val pendingIds=LinkedHashSet<String>()
    private var localBytes=0L
    private var revision=0L
    private var firstPage:JSONObject?=null
    init {
        // Unavailable storage must not prevent the camera or appliance from starting.
        runCatching { if(!dir.isDirectory)dir.mkdirs() }
        val files=runCatching { dir.listFiles().orEmpty() }.getOrDefault(emptyArray())
        val ids=files.filter { it.extension in setOf("jpg","json") && validId(it.nameWithoutExtension) }
            .map { it.nameWithoutExtension }.distinct()
        val loaded=ids.mapNotNull { id->
            val file=image(id)
            val saved=runCatching { PhotoRecord.parse(JSONObject(metadata(id).readText())).also { require(it.id==id) } }.getOrNull()
            if(saved!=null)durable[id]=saved
            val record=if(file.isFile) {
                sizes[id]=file.length();localBytes+=file.length()
                (saved ?: PhotoRecord(id,file.lastModified(),"","Photo Booth","",PhotoState.LOCAL,detail="Recovered local photo")).copy(storage=PhotoStorage.LOCAL)
            }else saved?.takeIf { it.storage!=PhotoStorage.LOCAL } ?: return@mapNotNull null
            when {
                record.storage==PhotoStorage.MEMORY -> record.copy(state=if(record.state==PhotoState.UPLOADING)PhotoState.UNCERTAIN else PhotoState.FAILED,
                    detail="Temporary photo lost when Reeler restarted; check the image host if an upload was in progress.")
                record.state in setOf(PhotoState.UPLOADING,PhotoState.POSTING) ->
                    record.copy(state=PhotoState.UNCERTAIN,detail="Interrupted operation. Check the host or chat before retrying.")
                else->record
            }
        }.sortedBy { it.created }
        for(record in loaded){remember(record);if(record.state in setOf(PhotoState.UNCERTAIN,PhotoState.FAILED))runCatching { persist(record) }}
    }
    private fun metadata(id:String)=File(dir,"$id.json")
    private fun image(id:String)=File(dir,"$id.jpg")
    private fun atomic(target:File,write:(FileOutputStream)->Unit) {
        if(!dir.isDirectory&&!dir.mkdirs())throw IOException("Photo storage unavailable")
        val tmp=File.createTempFile(".photo-",".part",dir)
        try{
            FileOutputStream(tmp).use { out->write(out);out.fd.sync() }
            try{Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
            catch(_:AtomicMoveNotSupportedException){Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)}
        }finally{tmp.delete()}
    }
    private fun persist(record:PhotoRecord){
        atomic(metadata(record.id)){it.write(record.json().toString().toByteArray(Charsets.UTF_8))}
        durable[record.id]=record
    }
    private fun remember(record:PhotoRecord){
        records[record.id]=record
        if(record.state in setOf(PhotoState.QUEUED,PhotoState.UPLOADED))pendingIds.add(record.id) else pendingIds.remove(record.id)
        revision++;firstPage=null
    }
    @Synchronized fun bytes():Long=localBytes
    @Synchronized fun hasVolatilePhotos()=memory.isNotEmpty()
    @Synchronized fun capture(profile:ActivityProfile,server:String,write:(OutputStream)->Boolean):PhotoRecord {
        val id=UUID.randomUUID().toString().replace("-","")
        val record=PhotoRecord(id,System.currentTimeMillis(),profile.id,profile.title,server,
            if(profile.photo.sharing)PhotoState.QUEUED else PhotoState.LOCAL)
        val saved=runCatching {
            atomic(image(id)){out->
                check(write(out)){"Could not encode photo"}
                check(out.channel.size()>0){"Photo is empty"}
            }
        }
        if(saved.isSuccess){
            val size=image(id).length()
            sizes[id]=size;localBytes+=size
            // A committed JPEG is not a failed capture just because metadata
            // could not be committed. Recover it as local-only on restart.
            val result=if(runCatching { persist(record) }.isSuccess)record else
                record.copy(detail="Photo saved; metadata could not be written yet.")
            remember(result)
            return result
        }
        val error=saved.exceptionOrNull()!!
        if(error !is IOException && error !is SecurityException)throw error
        if(!profile.photo.sharing)throw IOException("Local save failed. Sharing is disabled; photo could not be retained.",error)
        // A real resource bound on unsaved temporary data, not a library quota.
        // Existing fallback photos are not silently discarded on overflow.
        val remaining=FALLBACK_BYTES-memory.values.sumOf { it.size.toLong() }
        check(memory.size<FALLBACK_IMAGES&&remaining>0){"Local save failed and temporary upload memory is occupied. Photo could not be retained."}
        val bytes=ByteArrayOutputStream()
        val bounded=object:OutputStream(){
            override fun write(b:Int){check(bytes.size().toLong()<remaining){"Temporary photo exceeds available memory"};bytes.write(b)}
            override fun write(b:ByteArray,off:Int,len:Int){
                check(bytes.size().toLong()+len<=remaining){"Temporary photo exceeds available memory"}
                bytes.write(b,off,len)
            }
        }
        check(write(bounded)&&bytes.size()>0){"Could not encode fallback photo"}
        memory[id]=bytes.toByteArray()
        val fallback=record.copy(storage=PhotoStorage.MEMORY,detail="Local save failed; uploading from temporary memory. Not saved on this phone.")
        runCatching { persist(fallback) }
        remember(fallback)
        return fallback
    }
    @Synchronized fun get(id:String)=records[id]
    @Synchronized fun all()=records.values.toList().asReversed()
    @Synchronized fun pending()=pendingIds.mapNotNull { records[it] }.sortedBy { it.created }
    @Synchronized fun file(id:String):File?=if(validId(id)&&id in records)image(id).takeIf { it.isFile } else null
    @Synchronized fun source(id:String):PhotoSource? =
        if(!validId(id)||id !in records)null else memory[id]?.let { PhotoSource.Memory(it) } ?: file(id)?.let { PhotoSource.Disk(it) }
    @Synchronized fun update(id:String,transform:(PhotoRecord)->PhotoRecord):PhotoRecord {
        val old=records[id] ?: error("Photo not found")
        var next=transform(old)
        require(next.id==old.id)
        if(old.storage==PhotoStorage.MEMORY&&next.url.isNotEmpty()&&next.state==PhotoState.UPLOADED){
            next=next.copy(storage=PhotoStorage.HOSTED,detail="Uploaded from memory; no local copy. Waiting to post to MRR.")
        }
        val saved=runCatching { persist(next) }
        if(saved.isFailure){
            // Retain the last known on-disk state in RAM. Reading the same
            // failing filesystem here cannot establish that metadata is absent.
            val previous=durable[id]
            val starting=next.state in setOf(PhotoState.UPLOADING,PhotoState.POSTING)
            val replayable=previous!=null&&previous.storage!=PhotoStorage.MEMORY&&
                previous.state in setOf(PhotoState.QUEUED,PhotoState.UPLOADED)
            val unknown=previous==null&&metadata(id).exists()
            if(starting&&(replayable||unknown)){
                val detail="Cannot update photo metadata; no upload or chat message was started."
                remember(old.copy(state=PhotoState.FAILED,detail=detail))
                throw IOException(detail,saved.exceptionOrNull())
            }
            // A successful upload or post is not undone because the disk
            // filled. Preserve its result in RAM and explain restart risk.
            next=next.copy(detail=next.detail+" Metadata not saved; status may be lost on restart.")
        }
        if(next.storage==PhotoStorage.HOSTED)memory.remove(id)
        remember(next)
        return next
    }
    @Synchronized fun retry(id:String,server:String,reupload:Boolean=false) {
        update(id){old->
            check(old.state in setOf(PhotoState.FAILED,PhotoState.UNCERTAIN,PhotoState.LOCAL,PhotoState.QUEUED,PhotoState.UPLOADED,PhotoState.SHARED)){"Photo is busy"}
            check(if(reupload)source(id)!=null else old.url.isNotEmpty()||source(id)!=null){"No retained image to retry"}
            val url=if(reupload)"" else old.url
            old.copy(server=server,url=url,state=if(url.isEmpty())PhotoState.QUEUED else PhotoState.UPLOADED,detail="",publishAfter=0L)
        }
    }
    @Synchronized fun delete(id:String) {
        val old=records[id] ?: error("Photo not found")
        check(old.state !in setOf(PhotoState.UPLOADING,PhotoState.POSTING)){"Photo is being shared"}
        check(image(id).delete()||!image(id).exists()){"Could not delete local photo"}
        val metadataRemoved=metadata(id).delete()||!metadata(id).exists()
        localBytes-=sizes.remove(id) ?: 0L
        records.remove(id);memory.remove(id);pendingIds.remove(id);revision++;firstPage=null
        if(metadataRemoved)durable.remove(id)
        check(metadataRemoved){"Photo removed, but its metadata could not be deleted"}
    }
    @Synchronized fun json(offset:Int=0):JSONObject {
        val start=offset.coerceIn(0,records.size)
        if(start==0)firstPage?.let { return it }
        val result=JSONObject().put("items",JSONArray(all().drop(start).take(PAGE_SIZE).map { record->
            record.json().put("bytes",sizes[record.id] ?: memory[record.id]?.size?.toLong() ?: 0L)
                .put("downloadable",record.id in sizes||record.id in memory)
        })).put("bytes",localBytes).put("total",records.size).put("offset",start)
            .put("pageSize",PAGE_SIZE).put("revision",revision)
            .put("temporaryBytes",memory.values.sumOf { it.size.toLong() })
        if(start==0)firstPage=result
        return result
    }
}
