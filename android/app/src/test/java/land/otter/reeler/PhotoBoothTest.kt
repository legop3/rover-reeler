package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class PhotoBoothTest {
    private fun profile(sharing:Boolean=false)=ActivityProfile("photo","Photo Booth","",kind=ActivityKind.PHOTO_BOOTH,
        photo=PhotoSettings(sharing=sharing))
    @Test fun nativeAndLegacyProfilesRoundTripWithoutReconfiguration(){
        val external=ActivityProfile("arcade","Arcade","org.example.arcade",buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.TAP))))
        val old=external.json().apply { remove("kind");remove("photo") }
        assertEquals(external,ActivityProfile.parse(old))
        val native=profile(true).copy(photo=PhotoSettings(camera="back",effects=listOf(PhotoEffect.SEPIA),countdown=5,sharing=true,provider="imgbb",apiKey="key"))
        val config=Config(profiles=listOf(external,native),activity="photo",armed=true)
        assertEquals(config,Config.parse(config.json()))
        assertTrue(ChatPresentation.controls(native).contains("Front right: Take photo"))
        assertFails { native.copy(packageId="org.example.other") }
        assertFails { PhotoSettings(effects=emptyList()) }
        assertFails { PhotoSettings(sharing=true,provider="imgbb") }
        assertTrue(PhotoSettings.parse(JSONObject()).countdownSound)
        assertFalse(PhotoSettings.parse(PhotoSettings(countdownSound=false).json()).countdownSound)
        assertEquals("catbox",PhotoSettings(sharing=true).provider)
        assertEquals("catbox",PhotoSettings.parse(JSONObject().put("provider","imgbb")).provider)
        assertEquals("imgbb",PhotoSettings.parse(JSONObject().put("provider","imgbb").put("apiKey","oldkey").put("sharing",true)).provider)
    }
    private fun assertFails(f:()->Unit){try{f();fail("Invalid operation accepted")}catch(_:IllegalArgumentException){}}
    @Test fun effectsAreDeterministicAndDoNotAlterInput(){
        val input=IntArray(64){0xff000000.toInt() or (it*4 shl 16) or (255-it*4)}
        val original=input.copyOf()
        for(effect in PhotoEffect.entries){
            val result=PhotoEffects.render(input,8,8,effect)
            assertEquals(64,result.size);assertArrayEquals(result,PhotoEffects.render(input,8,8,effect))
        }
        assertArrayEquals(original,input)
        val mono=PhotoEffects.render(input,8,8,PhotoEffect.MONO)
        for(c in mono){assertEquals(c and 255,(c ushr 8) and 255);assertEquals(c and 255,(c ushr 16) and 255)}
    }
    @Test fun interruptedSharingAndLocalOriginalsSurviveRestart(){
        val dir=Files.createTempDirectory("reeler-photos").toFile()
        try{
            val first=PhotoLibrary(dir)
            val saved=first.capture(profile(true),"https://mrr.example"){it.write(byteArrayOf(1,2,3));true}
            assertEquals(PhotoState.QUEUED,saved.state)
            first.update(saved.id){it.copy(state=PhotoState.POSTING,url="https://i.ibb.co/a/photo.jpg")}
            val reloaded=PhotoLibrary(dir)
            assertEquals(PhotoState.UNCERTAIN,reloaded.get(saved.id)?.state)
            assertArrayEquals(byteArrayOf(1,2,3),reloaded.file(saved.id)!!.readBytes())
            reloaded.retry(saved.id,"https://mrr.example")
            assertEquals(PhotoState.UPLOADED,reloaded.get(saved.id)?.state)
            reloaded.delete(saved.id)
            assertNull(reloaded.file(saved.id));assertTrue(PhotoLibrary(dir).all().isEmpty())
            assertNull(reloaded.file("../config"))
        }finally{dir.deleteRecursively()}
    }
    @Test fun libraryRefusesNewCapturesWhenFullRatherThanEvicting(){
        val dir=Files.createTempDirectory("reeler-capacity").toFile()
        try{
            val library=PhotoLibrary(dir)
            repeat(PhotoLibrary.MAX_PHOTOS){library.capture(profile(),""){it.write(1);true}}
            assertFalse(library.canCapture());assertEquals(PhotoLibrary.MAX_PHOTOS,library.all().size)
            try{library.capture(profile(),""){it.write(2);true};fail("Full library accepted capture")}catch(_:IllegalStateException){}
            assertEquals(PhotoLibrary.MAX_PHOTOS,PhotoLibrary(dir).all().size)
        }finally{dir.deleteRecursively()}
    }
    @Test fun sharingWaitsForConnectionAndNeverAutomaticallyRepeatsUnconfirmedPost(){
        val dir=Files.createTempDirectory("reeler-share").toFile()
        val queued=LinkedBlockingQueue<()->Unit>()
        var online=false;var uploads=0;var posts=0
        val p=profile(true);var config=Config(server="https://mrr.example",profiles=listOf(p))
        val library=PhotoLibrary(dir)
        val saved=library.capture(p,config.server){it.write(1);true}
        val sharing=PhotoSharing(library,{config},{online},{text,done->
            assertTrue(text.contains("https://i.ibb.co/a/photo.jpg"));posts++;done("timeout");true
        },{queued.add(it)},{},{},object:PhotoHost{
            override fun upload(file:java.io.File,settings:PhotoSettings):String {uploads++;return "https://i.ibb.co/a/photo.jpg"}
        })
        try{
            sharing.tick();assertEquals(PhotoState.QUEUED,library.get(saved.id)?.state)
            online=true;config=config.copy(server="https://other.example");sharing.tick()
            assertEquals(PhotoState.QUEUED,library.get(saved.id)?.state)
            config=config.copy(server=saved.server);sharing.tick()
            val complete=queued.poll(5,TimeUnit.SECONDS) ?: error("Upload did not complete")
            complete();assertEquals(1,uploads)
            assertEquals(PhotoState.UPLOADED,library.get(saved.id)?.state)
            sharing.tick();assertEquals(1,posts);assertEquals(PhotoState.UNCERTAIN,library.get(saved.id)?.state)
            repeat(5){sharing.tick()};assertEquals(1,posts);assertEquals(1,uploads)
        }finally{sharing.close();dir.deleteRecursively()}
    }
}
