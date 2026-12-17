package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class FeatureWaveTest {
    @Test fun profileTimeoutAndStripSettingsRoundTrip(){
        val p=ActivityProfile("photo","Photo Booth","",kind=ActivityKind.PHOTO_BOOTH,
            photo=PhotoSettings(stripCount=4,stripInterval=2,stripGrid=true,timestamp=true,sessionBranding=true),idleSeconds=180)
        assertEquals(p,ActivityProfile.parse(p.json()))
        assertEquals(0,ActivityProfile.parse(p.json().apply { remove("idleSeconds") }).idleSeconds)
        assertEquals(PhotoStrip.Layout(2,2),PhotoStrip.layout(3,true))
        assertEquals(PhotoStrip.Layout(1,4),PhotoStrip.layout(4,false))
    }
    @Test fun sharedPhotoCanBeExplicitlyQueuedAgain(){
        val dir=java.nio.file.Files.createTempDirectory("reeler-resend").toFile()
        try{
            val lib=PhotoLibrary(dir)
            val p=ActivityProfile("photo","Photo Booth","",kind=ActivityKind.PHOTO_BOOTH)
            val saved=lib.capture(p,"https://mrr.example"){it.write(42);true}
            lib.update(saved.id){it.copy(state=PhotoState.SHARED,url="https://files.catbox.moe/a.jpg")}
            lib.retry(saved.id,"https://mrr.example")
            assertEquals(PhotoState.UPLOADED,lib.get(saved.id)?.state)
            assertEquals("https://files.catbox.moe/a.jpg",lib.get(saved.id)?.url)
        }finally{dir.deleteRecursively()}
    }
}
