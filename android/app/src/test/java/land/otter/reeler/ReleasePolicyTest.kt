package land.otter.reeler

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleasePolicyTest {
    private val tag="android-"+"a".repeat(40)
    private val name="rover-reeler-0.5.0-dev.39.apk"
    private val digest="b".repeat(64)
    private fun asset(name:String,size:Long)=JSONObject().put("name",name).put("size",size)
        .put("state","uploaded").put("browser_download_url","https://github.com/legop3/rover-reeler/releases/download/$tag/$name")
    private fun release()=JSONObject().put("tag_name",tag).put("draft",false).put("prerelease",false)
        .put("published_at","2026-12-17T00:00:00Z").put("assets",JSONArray(listOf(
            asset(name,100).put("digest","sha256:$digest"),asset("SHA256SUMS",96),asset("SIGNER-SHA256",65))))
    private fun rejected(block:()->Unit){try{block();fail("Expected rejection")}catch(_:IllegalArgumentException){}catch(_:IllegalStateException){}}
    @Test fun officialVersionedReleaseAndChecksum(){
        val r=ReleasePolicy.parse(release())
        assertEquals(1039,r.code);assertEquals("0.5.0-dev.39",r.version)
        assertEquals(digest,ReleasePolicy.checksum("$digest  $name\n",r.apk))
        rejected { ReleasePolicy.checksum("$digest  another.apk",r.apk) }
        rejected { ReleasePolicy.checksum("c".repeat(64)+"  "+name,r.apk) }
        rejected { ReleasePolicy.checksum("$digest  $name\n$digest  $name",r.apk) }
    }
    @Test fun rejectsNonAndroidDraftAndUntrustedAssets(){
        rejected { ReleasePolicy.parse(release().put("tag_name","firmware-"+"a".repeat(40))) }
        rejected { ReleasePolicy.parse(release().put("draft",true)) }
        rejected { ReleasePolicy.parse(release().put("prerelease",true)) }
        val wrong=release();wrong.getJSONArray("assets").getJSONObject(0).put("browser_download_url","https://example.org/$name")
        rejected { ReleasePolicy.parse(wrong) }
        val tooLarge=release();tooLarge.getJSONArray("assets").getJSONObject(0).put("size",ReleasePolicy.APK_LIMIT+1)
        rejected { ReleasePolicy.parse(tooLarge) }
        assertTrue(ReleasePolicy.allowedUrl("https://release-assets.githubusercontent.com/github-production-release-asset/123?sig=abc"))
        assertFalse(ReleasePolicy.allowedUrl("http://github.com/test"))
        assertFalse(ReleasePolicy.allowedUrl("https://github.com.attacker.example/test"))
        assertFalse(ReleasePolicy.allowedUrl("https://github.com:8443/test"))
        assertFalse(ReleasePolicy.allowedUrl("https://attacker@github.com/test"))
    }
    @Test fun validatesPackageSignerAndStrictlyNewerVersion(){
        val r=ReleasePolicy.parse(release())
        fun validate(current:Long=1038,pkg:String="land.otter.reeler",version:String="0.5.0-dev.39",code:Long=1039,signer:String="same") =
            ReleasePolicy.validatePackage(r,current,pkg,version,code,setOf("same"),setOf(signer))
        validate()
        rejected { validate(current=1039) }
        rejected { validate(current=1040) }
        rejected { validate(pkg="other.app") }
        rejected { validate(version="wrong") }
        rejected { validate(code=1040) }
        rejected { validate(signer="different") }
    }
    @Test fun existingConfigurationsDefaultToManualInstallAndPreservePreference(){
        assertFalse(Config.parse(JSONObject()).autoUpdate)
        assertTrue(Config.parse(Config(autoUpdate=true).json()).autoUpdate)
    }
}
