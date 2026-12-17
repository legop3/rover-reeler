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
    @Test fun cameraGeometryPrioritizesSensorCoverage(){
        fun f(w:Int,h:Int)=PhotoCameraGeometry.Frame(w,h)
        val sizes=listOf(f(640,480),f(1280,720),f(1024,768),f(1600,1200),f(4000,3000))
        assertEquals(f(1024,768),PhotoCameraGeometry.choose(sizes,f(4000,3000)))
        assertEquals(f(1280,720),PhotoCameraGeometry.choose(sizes,f(1920,1080)))
        assertEquals(f(1024,768),PhotoCameraGeometry.choose(sizes,f(3000,4000)))
        assertEquals(f(1600,1200),PhotoCameraGeometry.choose(listOf(f(1280,720),f(1600,1200)),f(4000,3000)))
        assertEquals(f(1280,720),PhotoCameraGeometry.choose(sizes,null))
        assertEquals(f(1280,720),PhotoCameraGeometry.choose(listOf(f(1280,720)),f(4000,3000)))
        assertFails { PhotoCameraGeometry.choose(listOf(f(4000,3000)),f(4000,3000)) }
    }
    @Test fun expandedEffectCatalogMigratesAllButPreservesCustomSelections(){
        val legacy=PhotoEffect.entries.take(8)
        val all=PhotoSettings(effects=legacy).json().apply { remove("effectsSchema") }
        assertEquals(PhotoEffect.entries.toList(),PhotoSettings.parse(all).effects)
        val custom=PhotoSettings(effects=listOf(PhotoEffect.MONO,PhotoEffect.FRAME))
        assertEquals(custom,PhotoSettings.parse(custom.json().apply { remove("effectsSchema") }))
        assertEquals(legacy,PhotoSettings.parse(PhotoSettings(effects=legacy).json()).effects)
        val expanded=PhotoSettings(effects=listOf(PhotoEffect.NEGATIVE,PhotoEffect.NEON,PhotoEffect.MIRROR))
        assertEquals(expanded,PhotoSettings.parse(expanded.json()))
    }
    @Test fun effectsAreDeterministicAndDoNotAlterInput(){
        val input=IntArray(64){0xff000000.toInt() or (it*4 shl 16) or (255-it*4)}
        val original=input.copyOf()
        for(effect in PhotoEffect.entries){
            val result=PhotoEffects.render(input,8,8,effect)
            assertEquals(64,result.size);assertArrayEquals(result,PhotoEffects.render(input,8,8,effect))
        }
        for(effect in PhotoEffect.entries.drop(8)){
            assertFalse("New effect must transform the frame: $effect",PhotoEffects.render(input,8,8,effect).contentEquals(input))
        }
        assertEquals(0xff00ffff.toInt(),PhotoEffects.render(intArrayOf(0xffff0000.toInt()),1,1,PhotoEffect.NEGATIVE)[0])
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
    @Test fun captureBeyondFormerCountAndByteQuotaKeepsEveryOriginal(){
        val dir=Files.createTempDirectory("reeler-capacity").toFile()
        try{
            val library=PhotoLibrary(dir)
            // Use a sparse test JPEG to exceed the previous size restriction
            // without spending 128 MiB of test disk writes.
            val first=library.capture(profile(),""){it.write(1);true}
            java.io.RandomAccessFile(library.file(first.id)!!,"rw").use { it.setLength(129L*1024*1024) }
            val reloaded=PhotoLibrary(dir)
            repeat(101){reloaded.capture(profile(),""){it.write(2);true}}
            assertEquals(102,reloaded.all().size)
            assertTrue(reloaded.bytes()>128L*1024*1024)
            assertEquals(129L*1024*1024,reloaded.file(first.id)!!.length())
            assertEquals(24,reloaded.json().getJSONArray("items").length())
            assertEquals(6,reloaded.json(96).getJSONArray("items").length())
            assertEquals(102,PhotoLibrary(dir).all().size)
        }finally{dir.deleteRecursively()}
    }
    @Test fun storageFailureUsesSameUploadPipelineFromMemoryEvenWithoutChat(){
        val dir=Files.createTempFile("reeler-unwritable",".file").toFile()
        val queue=LinkedBlockingQueue<()->Unit>()
        val p=profile(true);val config=Config(server="https://mrr.example",profiles=listOf(p))
        val library=PhotoLibrary(dir)
        val saved=library.capture(p,config.server){it.write(byteArrayOf(1,2,3));true}
        assertEquals(PhotoStorage.MEMORY,saved.storage)
        assertArrayEquals(byteArrayOf(1,2,3),library.source(saved.id)!!.open().use{it.readBytes()})
        var online=false;var posts=0;var time=1000L;var accessible=false;var probes=0
        val sharing=PhotoSharing(library,{config},{online},{text,done->
            assertTrue(text.contains("https://files.catbox.moe/a.jpg"));posts++;done(null);true
        },{queue.add(it)},{},{},object:PhotoHost{
            override fun upload(source:PhotoSource,settings:PhotoSettings):String{
                assertArrayEquals(byteArrayOf(1,2,3),source.open().use{it.readBytes()})
                return "https://files.catbox.moe/a.jpg"
            }
        },{time},{probes++;accessible})
        try{
            sharing.tick();(queue.poll(5,TimeUnit.SECONDS)?:error("Memory upload not attempted"))()
            assertEquals(PhotoStorage.HOSTED,library.get(saved.id)?.storage)
            assertEquals(PhotoState.UPLOADED,library.get(saved.id)?.state)
            assertNull(library.source(saved.id));assertEquals(0,posts)
            online=true;sharing.tick()
            assertEquals(0,posts);assertEquals(0,probes)
            time+=4999;sharing.tick();assertEquals(0,probes)
            time++;sharing.tick();(queue.poll(5,TimeUnit.SECONDS)?:error("Readiness probe not attempted"))()
            assertEquals(1,probes);assertEquals(0,posts)
            assertEquals(PhotoState.UPLOADED,library.get(saved.id)?.state)
            accessible=true;time+=15000;sharing.tick();(queue.poll(5,TimeUnit.SECONDS)?:error("Readiness retry not attempted"))()
            assertEquals(PhotoState.SHARED,library.get(saved.id)?.state);assertEquals(1,posts)
            sharing.tick();assertEquals(1,posts)
            try{library.capture(profile(),config.server){it.write(1);true};fail("Private photo should not be uploaded")}catch(_:java.io.IOException){}
        }finally{sharing.close();dir.delete()}
    }
    @Test fun unavailableMetadataDoesNotAllowReplayableHostedPost(){
        val root=Files.createTempDirectory("reeler-hosted-metadata").toFile()
        val dir=java.io.File(root,"photos")
        dir.writeText("unavailable")
        val library=PhotoLibrary(dir)
        val saved=library.capture(profile(true),"https://mrr.example"){it.write(42);true}
        dir.delete();assertTrue(dir.mkdir())
        library.update(saved.id){it.copy(state=PhotoState.UPLOADING)}
        library.update(saved.id){it.copy(state=PhotoState.UPLOADED,url="https://files.catbox.moe/a.jpg")}
        val backup=java.io.File(root,"backup")
        assertTrue(dir.renameTo(backup));dir.writeText("unavailable again")
        try{
            library.update(saved.id){it.copy(state=PhotoState.POSTING)}
            fail("Should not post without persisting the transition")
        }catch(_:java.io.IOException){}
        assertEquals(PhotoState.FAILED,library.get(saved.id)?.state)
        assertEquals("https://files.catbox.moe/a.jpg",library.get(saved.id)?.url)
        dir.delete();assertTrue(backup.renameTo(dir))
        assertEquals(PhotoState.UPLOADED,PhotoLibrary(dir).get(saved.id)?.state)
        root.deleteRecursively()
    }
    @Test fun failedMemoryUploadsRetainBytesForExplicitRetry(){
        val path=Files.createTempFile("reeler-unwritable",".file").toFile()
        val library=PhotoLibrary(path)
        val p=profile(true);val config=Config(server="https://mrr.example",profiles=listOf(p))
        val saved=library.capture(p,config.server){it.write(42);true}
        val queue=LinkedBlockingQueue<()->Unit>()
        var attempts=0
        val sharing=PhotoSharing(library,{config},{false},{_,_->error("Unexpected chat post")},{queue.add(it)},{},{},object:PhotoHost{
            override fun upload(source:PhotoSource,settings:PhotoSettings):String{attempts++;throw java.net.UnknownHostException()}
        })
        try{
            sharing.tick();(queue.poll(5,TimeUnit.SECONDS)?:error("Upload not attempted"))()
            assertEquals(PhotoState.FAILED,library.get(saved.id)?.state)
            assertEquals(42,library.source(saved.id)!!.open().use{it.read()})
            sharing.tick();assertEquals(1,attempts)
            sharing.retry(saved.id);assertEquals(PhotoState.QUEUED,library.get(saved.id)?.state)
        }finally{sharing.close();path.delete()}
    }
    @Test fun sharingWaitsForConnectionAndNeverAutomaticallyRepeatsUnconfirmedPost(){
        val dir=Files.createTempDirectory("reeler-share").toFile()
        val queued=LinkedBlockingQueue<()->Unit>()
        var online=false;var uploads=0;var posts=0;var time=1000L
        val p=profile(true);var config=Config(server="https://mrr.example",profiles=listOf(p))
        val library=PhotoLibrary(dir)
        val saved=library.capture(p,config.server){it.write(1);true}
        val sharing=PhotoSharing(library,{config},{online},{text,done->
            assertTrue(text.contains("https://i.ibb.co/a/photo.jpg"));posts++;done("timeout");true
        },{queued.add(it)},{},{},object:PhotoHost{
            override fun upload(source:PhotoSource,settings:PhotoSettings):String {uploads++;return "https://i.ibb.co/a/photo.jpg"}
        },{time},{true})
        try{
            sharing.tick();assertEquals(PhotoState.QUEUED,library.get(saved.id)?.state)
            online=true;config=config.copy(server="https://other.example");sharing.tick()
            assertEquals(PhotoState.QUEUED,library.get(saved.id)?.state)
            config=config.copy(server=saved.server);sharing.tick()
            val complete=queued.poll(5,TimeUnit.SECONDS) ?: error("Upload did not complete")
            complete();assertEquals(1,uploads)
            assertEquals(PhotoState.UPLOADED,library.get(saved.id)?.state)
            sharing.tick();assertEquals(0,posts)
            time+=5000;sharing.tick();(queued.poll(5,TimeUnit.SECONDS)?:error("Readiness probe did not complete"))()
            assertEquals(1,posts);assertEquals(PhotoState.UNCERTAIN,library.get(saved.id)?.state)
            repeat(5){sharing.tick()};assertEquals(1,posts);assertEquals(1,uploads)
        }finally{sharing.close();dir.deleteRecursively()}
    }
}
