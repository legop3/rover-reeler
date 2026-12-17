package land.otter.reeler

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.ServerSocket
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class PhotoHostTest {
    @Test fun anonymousCatboxSendsRealMultipartAndAcceptsDirectImageUrl(){
        verifyMultipart(false);verifyMultipart(true)
    }
    private fun verifyMultipart(memory:Boolean){
        val jpeg=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xd9.toByte())
        // Use only java.net/java.io APIs available to Android's JVM test
        // compiler. Read headers and binary body from the same stream.
        val server=ServerSocket().apply {
            bind(InetSocketAddress("127.0.0.1",0));soTimeout=5000
        }
        val exchange=FutureTask<Pair<String,ByteArray>> {
            server.accept().use { socket ->
                socket.soTimeout=5000
                val input=DataInputStream(BufferedInputStream(socket.getInputStream()))
                fun line():String {
                    val bytes=ByteArrayOutputStream()
                    while(true){
                        val b=input.read()
                        check(b>=0){"Incomplete HTTP request"}
                        if(b==10)break
                        check(bytes.size()<8192){"Oversized HTTP header"}
                        bytes.write(b)
                    }
                    return bytes.toString("US-ASCII").trimEnd('\r')
                }
                assertEquals("POST /upload HTTP/1.1",line())
                val headers=mutableMapOf<String,String>()
                while(true){
                    val header=line()
                    if(header.isEmpty())break
                    check(headers.size<100){"Too many HTTP headers"}
                    headers[header.substringBefore(':').lowercase(java.util.Locale.ROOT)]=header.substringAfter(':').trim()
                }
                val length=headers.getValue("content-length").toInt()
                check(length in 1..8192)
                val body=ByteArray(length).also { input.readFully(it) }
                val response="https://files.catbox.moe/abc123.jpg\n".toByteArray()
                val output=socket.getOutputStream()
                output.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.write(response);output.flush()
                headers.getValue("content-type") to body
            }
        }
        val file=Files.createTempFile("reeler-host",".jpg").toFile()
        try{
            file.writeBytes(jpeg)
            Thread(exchange,"photo-host-test").apply { isDaemon=true;start() }
            val host=CatboxHost(MultipartPhotoUpload(URL("http://127.0.0.1:${server.localPort}/upload")))
            assertEquals("https://files.catbox.moe/abc123.jpg",host.upload(if(memory)PhotoSource.Memory(jpeg) else PhotoSource.Disk(file),PhotoSettings(sharing=true)))
            val (contentType,body)=exchange.get(5,TimeUnit.SECONDS)
            val request=body.toString(Charsets.ISO_8859_1)
            val boundary=contentType.substringAfter("boundary=")
            assertTrue(request.contains("name=\"reqtype\"\r\n\r\nfileupload\r\n"))
            assertTrue(request.contains("name=\"fileToUpload\"; filename=\"photo.jpg\""))
            assertTrue(request.contains(jpeg.toString(Charsets.ISO_8859_1)))
            assertTrue(request.endsWith("--$boundary--\r\n"))
            assertFalse(request.contains("userhash"));assertFalse(request.contains("expiration"));assertFalse(request.contains("name=\"key\""))
        }finally{server.close();exchange.cancel(true);file.delete()}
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
