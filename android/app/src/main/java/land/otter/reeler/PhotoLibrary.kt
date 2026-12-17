package land.otter.reeler

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.UUID

internal enum class PhotoState { LOCAL, QUEUED, UPLOADING, UPLOADED, POSTING, SHARED, FAILED, UNCERTAIN }
internal data class PhotoRecord(
    val id:String,val created:Long,val profile:String,val title:String,val server:String,
    val state:PhotoState,val url:String="",val detail:String=""
) {
    fun json()=JSONObject().put("id",id).put("created",created).put("profile",profile)
        .put("title",title).put("server",server).put("state",state.name).put("url",url).put("detail",detail)
    companion object {
        fun parse(j:JSONObject)=PhotoRecord(j.getString("id"),j.getLong("created"),j.optString("profile"),
            j.optString("title","Photo Booth"),j.optString("server"),PhotoState.valueOf(j.getString("state")),
            j.optString("url"),j.optString("detail"))
    }
}

/** Captures are user data, never an automatically evicted cache. A bounded
 * library refuses new captures when full. Metadata and each JPEG are committed
 * separately; an orphaned JPEG is recovered rather than silently removed. */
internal class PhotoLibrary(private val dir:File) {
    companion object {
        const val MAX_PHOTOS=100
        const val MAX_BYTES=128L*1024*1024
        const val MAX_IMAGE_BYTES=4L*1024*1024
        fun validId(id:String)=id.matches(Regex("[a-f0-9]{32}"))
    }
    private val records=LinkedHashMap<String,PhotoRecord>()
    init {
        check(dir.isDirectory||dir.mkdirs()) { "Photo storage unavailable" }
        dir.listFiles()?.filter { it.name.endsWith(".jpg") && validId(it.nameWithoutExtension) }?.forEach { file->
            val id=file.nameWithoutExtension
            val loaded=runCatching { PhotoRecord.parse(JSONObject(metadata(id).readText())).also { require(it.id==id) } }.getOrNull()
            var record=loaded ?: PhotoRecord(id,file.lastModified(),"","Photo Booth","",PhotoState.LOCAL,detail="Recovered local photo")
            if(record.state in setOf(PhotoState.UPLOADING,PhotoState.POSTING)){
                record=record.copy(state=PhotoState.UNCERTAIN,detail="Interrupted operation. Check the host or chat before retrying.")
                runCatching { persist(record) }
            }
            records[id]=record
        }
    }
    private fun metadata(id:String)=File(dir,"$id.json")
    private fun image(id:String)=File(dir,"$id.jpg")
    private fun atomic(target:File,write:(FileOutputStream)->Unit) {
        val tmp=File.createTempFile(".photo-",".part",dir)
        try{
            FileOutputStream(tmp).use { out->write(out);out.fd.sync() }
            try{Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
            catch(_:AtomicMoveNotSupportedException){Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)}
        }finally{tmp.delete()}
    }
    private fun persist(record:PhotoRecord)=atomic(metadata(record.id)){it.write(record.json().toString().toByteArray(Charsets.UTF_8))}
    @Synchronized fun bytes():Long=records.keys.sumOf { image(it).length() }
    @Synchronized fun canCapture()=records.size<MAX_PHOTOS && bytes()+MAX_IMAGE_BYTES<=MAX_BYTES && dir.usableSpace>=MAX_IMAGE_BYTES+1024*1024
    @Synchronized fun capture(profile:ActivityProfile,server:String,write:(OutputStream)->Boolean):PhotoRecord {
        check(canCapture()){ "Photo library is full. Download or delete local photos in Reeler." }
        val id=UUID.randomUUID().toString().replace("-","")
        atomic(image(id)){out->
            check(write(out)){"Could not encode photo"}
            check(out.channel.size() in 1..MAX_IMAGE_BYTES){"Photo exceeds the maximum image size"}
        }
        val record=PhotoRecord(id,System.currentTimeMillis(),profile.id,profile.title,server,
            if(profile.photo.sharing)PhotoState.QUEUED else PhotoState.LOCAL)
        records[id]=record
        persist(record)
        return record
    }
    @Synchronized fun get(id:String)=records[id]
    @Synchronized fun all()=records.values.sortedByDescending { it.created }
    @Synchronized fun file(id:String):File?=if(validId(id)&&id in records)image(id).takeIf { it.isFile } else null
    @Synchronized fun update(id:String,transform:(PhotoRecord)->PhotoRecord):PhotoRecord {
        val old=records[id] ?: error("Photo not found")
        val next=transform(old)
        require(next.id==old.id)
        persist(next)
        records[id]=next
        return next
    }
    @Synchronized fun retry(id:String,server:String) {
        update(id){old->
            check(old.state in setOf(PhotoState.FAILED,PhotoState.UNCERTAIN,PhotoState.LOCAL,PhotoState.QUEUED,PhotoState.UPLOADED)){"Photo is already shared or busy"}
            old.copy(server=server,state=if(old.url.isEmpty())PhotoState.QUEUED else PhotoState.UPLOADED,detail="")
        }
    }
    @Synchronized fun delete(id:String) {
        val old=records[id] ?: error("Photo not found")
        check(old.state !in setOf(PhotoState.UPLOADING,PhotoState.POSTING)){"Photo is being shared"}
        check(image(id).delete()||!image(id).exists()){"Could not delete local photo"}
        records.remove(id)
        metadata(id).delete()
    }
    @Synchronized fun json()=JSONObject().put("items",JSONArray(all().map { it.json().put("bytes",image(it.id).length()) }))
        .put("bytes",bytes()).put("maxBytes",MAX_BYTES).put("maxPhotos",MAX_PHOTOS).put("canCapture",canCapture())
}
