package land.otter.reeler

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

class PhotoHostTest {
    @Test fun anonymousCatboxSendsRealMultipartAndAcceptsDirectImageUrl(){
        val jpeg=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xd9.toByte())
        val body=AtomicReference<ByteArray>()
        val contentType=AtomicReference<String>()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/upload"){exchange->
            contentType.set(exchange.requestHeaders.getFirst("Content-Type"))
            body.set(exchange.requestBody.use{it.readBytes()})
            val response="https://files.catbox.moe/abc123.jpg\n".toByteArray()
            exchange.sendResponseHeaders(200,response.size.toLong())
            exchange.responseBody.use{it.write(response)}
        }
        val file=Files.createTempFile("reeler-host",".jpg").toFile()
        try{
            file.writeBytes(jpeg);server.start()
            val host=CatboxHost(MultipartPhotoUpload(URL("http://127.0.0.1:${server.address.port}/upload")))
            assertEquals("https://files.catbox.moe/abc123.jpg",host.upload(file,PhotoSettings(sharing=true)))
            val request=body.get().toString(Charsets.ISO_8859_1)
            val boundary=contentType.get().substringAfter("boundary=")
            assertTrue(request.contains("name=\"reqtype\"\r\n\r\nfileupload\r\n"))
            assertTrue(request.contains("name=\"fileToUpload\"; filename=\"photo.jpg\""))
            assertTrue(request.contains(jpeg.toString(Charsets.ISO_8859_1)))
            assertTrue(request.endsWith("--$boundary--\r\n"))
            assertFalse(request.contains("userhash"));assertFalse(request.contains("expiration"));assertFalse(request.contains("name=\"key\""))
        }finally{server.stop(0);file.delete()}
    }
    @Test fun rejectsNonImageAndForeignHostUrls(){
        for(url in listOf("https://files.catbox.moe.evil.test/a.jpg","http://files.catbox.moe/a.jpg","https://files.catbox.moe/a.html","https://files.catbox.moe/a.jpg?foo=bar","Error: invalid upload")){
            try{directPhotoUrl(url,"files.catbox.moe");fail("Invalid response accepted: $url")}catch(_:IllegalStateException){}
        }
    }
    @Test fun connectionFailuresAreDistinguishedFromAmbiguousDelivery(){
        assertEquals(PhotoState.FAILED,uploadFailure(java.net.UnknownHostException(),"catbox").first)
        assertEquals(PhotoState.UNCERTAIN,uploadFailure(java.net.SocketTimeoutException(),"catbox").first)
    }
}
