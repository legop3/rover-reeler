package land.otter.reeler

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** This updater has one release origin, not an arbitrary APK installation API.
 * The development signer is public, so TLS and the repository release are the
 * trust boundary. Matching checksums/signers are additional consistency checks. */
internal object ReleasePolicy {
    const val REPOSITORY="legop3/rover-reeler"
    const val LATEST="https://api.github.com/repos/$REPOSITORY/releases/latest"
    const val APK_LIMIT=200L*1024*1024
    const val CHECK_INTERVAL=6L*60*60*1000
    const val RETRY_INTERVAL=15L*60*1000
    const val APK_FILE="reeler-update.apk"
    private val namePattern=Regex("rover-reeler-([0-9]+\\.[0-9]+\\.[0-9]+-dev\\.([1-9][0-9]*))\\.apk")
    private val tagPattern=Regex("android-[0-9a-f]{40}")
    private val hashPattern=Regex("[0-9a-f]{64}")
    private val redirectHosts=setOf("api.github.com","github.com","release-assets.githubusercontent.com",
        "objects.githubusercontent.com","github-releases.githubusercontent.com")
    data class Asset(val name:String,val url:String,val size:Long,val digest:String?)
    data class Release(val tag:String,val version:String,val code:Int,val apk:Asset,val checksum:Asset)
    fun allowedUrl(url:String):Boolean=runCatching {
        val u=URI(url)
        u.scheme=="https"&&u.host in redirectHosts&&u.userInfo==null&&u.fragment==null&&(u.port==-1||u.port==443)
    }.getOrDefault(false)
    fun parse(j:JSONObject):Release {
        val tag=j.getString("tag_name")
        require(tagPattern.matches(tag)&&!j.optBoolean("draft",true)&&!j.optBoolean("prerelease",true)&&
            j.optString("published_at").isNotBlank()&&!j.isNull("published_at")){"No published Android development release"}
        val array=j.getJSONArray("assets")
        val assets=(0 until array.length()).map { array.getJSONObject(it) }
        val apk=assets.singleOrNull { namePattern.matches(it.optString("name")) } ?: error("Release does not contain exactly one versioned APK")
        val match=namePattern.matchEntire(apk.getString("name"))!!
        val sequence=match.groupValues[2].toIntOrNull() ?: error("Invalid release version")
        require(sequence in 1..Int.MAX_VALUE-1000){"Invalid release version"}
        fun asset(raw:JSONObject,limit:Long):Asset {
            val name=raw.getString("name")
            val url=raw.getString("browser_download_url")
            require(url=="https://github.com/$REPOSITORY/releases/download/$tag/$name"){"Unexpected release asset URL"}
            val size=raw.getLong("size")
            require(size in 1..limit){"Invalid release asset size"}
            require(raw.optString("state")=="uploaded"){"Release asset not published"}
            val digest=if(raw.isNull("digest"))null else raw.optString("digest").takeIf { it.isNotEmpty() }
            if(digest!=null)require(digest.startsWith("sha256:")&&hashPattern.matches(digest.substringAfter(':'))){"Invalid release asset digest"}
            return Asset(name,url,size,digest?.substringAfter(':'))
        }
        val checksum=assets.singleOrNull { it.optString("name")=="SHA256SUMS" } ?: error("Release checksum missing")
        return Release(tag,match.groupValues[1],1000+sequence,asset(apk,APK_LIMIT),asset(checksum,8192))
    }
    fun checksum(text:String,asset:Asset):String {
        // The publishing workflow emits exactly one checksum for the APK.
        val lines=text.lineSequence().filter { it.isNotBlank() }.toList()
        require(lines.size==1){"Unexpected checksum file"}
        val match=Regex("([0-9a-fA-F]{64}) [ *]([^\\r\\n]+)").matchEntire(lines.single()) ?: error("Invalid checksum file")
        require(match.groupValues[2]==asset.name){"Checksum names a different APK"}
        val hash=match.groupValues[1].lowercase(Locale.ROOT)
        require(asset.digest==null||asset.digest==hash){"Release digests disagree"}
        return hash
    }
    fun validatePackage(release:Release,installedCode:Long,packageName:String,version:String?,code:Long,
                        installedSigners:Set<String>,candidateSigners:Set<String>) {
        require(packageName=="land.otter.reeler"){"APK package is not Rover Reeler"}
        require(code==release.code.toLong()&&version==release.version&&code>installedCode){"APK version is not the expected newer release"}
        require(installedSigners.isNotEmpty()&&installedSigners==candidateSigners){"APK signing identity differs from the installed app; manual migration required"}
    }
}
