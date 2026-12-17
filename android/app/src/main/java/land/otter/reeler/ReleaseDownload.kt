package land.otter.reeler

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** HTTPS only, limited redirects to exact GitHub asset hosts, bounded input,
 * no credentials or user-specified URL. Files are private and never executed. */
internal class ReleaseDownload(private val context:Context) {
    val apk=File(context.filesDir,ReleasePolicy.APK_FILE)
    private val partial=File(context.filesDir,ReleasePolicy.APK_FILE+".part")
    private var stagedHash:String?=null
    fun cleanup(){stagedHash=null;partial.delete();apk.delete()}
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun request(url:String,limit:Long,read:(InputStream)->Unit){
        var address=url
        for(hop in 0..5){
            check(ReleasePolicy.allowedUrl(address)){"Untrusted release redirect"}
            val connection=URI(address).toURL().openConnection() as HttpsURLConnection
            try{
                connection.instanceFollowRedirects=false
                connection.connectTimeout=15000;connection.readTimeout=20000
                connection.setRequestProperty("User-Agent","Rover-Reeler/"+BuildConfig.VERSION_NAME)
                connection.setRequestProperty("Accept",if(URI(address).host=="api.github.com")"application/vnd.github+json" else "application/octet-stream")
                connection.setRequestProperty("Accept-Encoding","identity")
                val code=connection.responseCode
                if(code in listOf(301,302,303,307,308)){
                    val location=connection.getHeaderField("Location") ?: error("Release redirect has no destination")
                    address=URI(address).resolve(location).toString()
                    continue
                }
                check(code==200){"GitHub release request returned HTTP $code"}
                val size=connection.contentLengthLong
                check(size<=limit){"Release download is too large"}
                connection.inputStream.use(read)
                return
            }finally{connection.disconnect()}
        }
        error("Too many release redirects")
    }
    private fun small(url:String,limit:Long):ByteArray {
        val out=ByteArrayOutputStream()
        request(url,limit){ input->
            val buffer=ByteArray(8192)
            val deadline=SystemClock.elapsedRealtime()+60000
            while(true){
                check(SystemClock.elapsedRealtime()<deadline&&!Thread.currentThread().isInterrupted){"Release request timed out"}
                val n=input.read(buffer);if(n<0)break
                check(out.size().toLong()+n<=limit){"Release response is too large"}
                out.write(buffer,0,n)
            }
        }
        return out.toByteArray()
    }
    fun latest():ReleasePolicy.Release=ReleasePolicy.parse(JSONObject(small(ReleasePolicy.LATEST,512L*1024).toString(Charsets.UTF_8)))
    fun download(release:ReleasePolicy.Release,progress:(Long)->Unit){
        cleanup()
        try{
            val checksum=small(release.checksum.url,8192)
            check(checksum.size.toLong()==release.checksum.size){"Incomplete checksum download"}
            release.checksum.digest?.let { check(hex(MessageDigest.getInstance("SHA-256").digest(checksum))==it){"Checksum asset digest mismatch"} }
            val expected=ReleasePolicy.checksum(checksum.toString(Charsets.UTF_8),release.apk)
            val sha=MessageDigest.getInstance("SHA-256")
            var count=0L
            val deadline=SystemClock.elapsedRealtime()+5*60*1000
            FileOutputStream(partial).use { out->
                request(release.apk.url,release.apk.size){ input->
                    val buffer=ByteArray(64*1024)
                    while(true){
                        check(SystemClock.elapsedRealtime()<deadline&&!Thread.currentThread().isInterrupted){"APK download timed out"}
                        val n=input.read(buffer);if(n<0)break
                        count+=n
                        check(count<=release.apk.size){"APK exceeds published size"}
                        sha.update(buffer,0,n);out.write(buffer,0,n);progress(count)
                    }
                }
                check(count==release.apk.size&&hex(sha.digest())==expected){"APK download checksum mismatch"}
                out.fd.sync()
            }
            check(partial.renameTo(apk)){"Could not stage downloaded APK"}
            stagedHash=expected
            verify(release)
        }catch(e:Exception){cleanup();throw e}
    }
    @Suppress("DEPRECATION")
    fun verify(release:ReleasePolicy.Release){
        check(apk.isFile&&apk.length()==release.apk.size){"Staged APK unavailable"}
        val expected=stagedHash ?: error("Staged APK has no verified checksum")
        val digest=MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        }
        check(hex(digest.digest())==expected){"Staged APK checksum changed"}
        val pm=context.packageManager
        val flags=PackageManager.GET_SIGNING_CERTIFICATES
        val installed=pm.getPackageInfo(context.packageName,flags)
        val candidate=pm.getPackageArchiveInfo(apk.absolutePath,flags) ?: error("Downloaded file is not a valid Android APK")
        fun signers(info:android.content.pm.PackageInfo)=info.signingInfo?.apkContentsSigners.orEmpty()
            .map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
        ReleasePolicy.validatePackage(release,installed.longVersionCode,candidate.packageName,candidate.versionName,
            candidate.longVersionCode,signers(installed),signers(candidate))
        check((candidate.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE)<=android.os.Build.VERSION.SDK_INT){"Update requires a newer Android version"}
        // Android's installer independently checks the entire APK signature
        // and package identity again before replacing the installed package.
    }
}
