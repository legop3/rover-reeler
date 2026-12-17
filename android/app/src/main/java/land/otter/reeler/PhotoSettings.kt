package land.otter.reeler

import org.json.JSONArray
import org.json.JSONObject

enum class ActivityKind { EXTERNAL, PHOTO_BOOTH }
enum class PhotoEffect(val label:String) {
    NORMAL("Normal"), MONO("Black and white"), SEPIA("Sepia"), FISHEYE("Fisheye"),
    PIXEL("Pixelated"), THERMAL("Thermal"), CARTOON("Cartoon"), FRAME("Party frame"),
    NEGATIVE("Negative"), POP_ART("Pop art"), SKETCH("Pencil sketch"), NEON("Neon edges"),
    NIGHT_VISION("Night vision"), COOL("Ice blue"), WARM("Golden hour"),
    MIRROR("Mirror world"), VIGNETTE("Vignette"), DUOTONE("Two tone")
}
data class PhotoSettings(
    val camera:String="front",
    val effects:List<PhotoEffect> = PhotoEffect.entries.toList(),
    val countdown:Int=3,
    val quality:Int=85,
    val branding:String="",
    val shutter:Boolean=true,
    val sharing:Boolean=false,
    val provider:String="catbox",
    val apiKey:String="",
    val expiration:Int=86400,
    val countdownSound:Boolean=true,
    val stripCount:Int=1,
    val stripInterval:Int=3,
    val stripGrid:Boolean=false,
    val timestamp:Boolean=false,
    val sessionBranding:Boolean=false
) {
    init {
        require(stripCount in 1..4&&stripInterval in 1..10) { "Choose 1 to 4 pictures and 1 to 10 seconds between pictures" }
        require(camera in setOf("front","back")) { "Choose a front or rear camera" }
        require(effects.isNotEmpty() && effects.distinct().size==effects.size) { "Choose at least one unique effect" }
        require(countdown in 0..10) { "Countdown must be 0 to 10 seconds" }
        require(quality in 50..100) { "JPEG quality must be 50 to 100" }
        require(branding.length<=60 && branding.none(Char::isISOControl)) { "Invalid photo branding" }
        require(provider in setOf("catbox","imgbb")) { "Unsupported photo hosting provider" }
        require(apiKey.length<=128 && apiKey.all { it.isLetterOrDigit() || it=='-' || it=='_' }) { "Invalid hosting API key" }
        require(!sharing || provider!="imgbb" || apiKey.isNotBlank()) { "Enter a hosting API key before enabling sharing" }
        require(expiration==0 || expiration in 60..15552000) { "Image expiration must be permanent or 60 to 15552000 seconds" }
    }
    fun json()=JSONObject().put("camera",camera).put("effectsSchema",2).put("effects",JSONArray(effects.map { it.name }))
        .put("countdown",countdown).put("quality",quality).put("branding",branding).put("shutter",shutter)
        .put("sharing",sharing).put("provider",provider).put("apiKey",apiKey).put("expiration",expiration).put("countdownSound",countdownSound).put("stripCount",stripCount).put("stripInterval",stripInterval).put("stripGrid",stripGrid).put("timestamp",timestamp).put("sessionBranding",sessionBranding)
    companion object {
        fun parse(j:JSONObject?):PhotoSettings {
            if(j==null)return PhotoSettings()
            val raw=j.optJSONArray("effects")
            val key=j.optString("apiKey")
            val provider=j.optString("provider","catbox").let { if(it=="imgbb"&&key.isBlank())"catbox" else it }
            val selected=if(raw==null)PhotoEffect.entries.toList() else (0 until raw.length()).map { PhotoEffect.valueOf(raw.getString(it)) }
            val legacy=PhotoEffect.entries.take(8)
            // Existing "all effects" profiles gain the expanded catalog.
            // Explicit subsets and subsequent edits remain untouched.
            val effects=if(j.optInt("effectsSchema",1)<2&&selected==legacy)PhotoEffect.entries.toList() else selected
            return PhotoSettings(j.optString("camera","front"),effects,
                j.optInt("countdown",3),j.optInt("quality",85),j.optString("branding"),
                j.optBoolean("shutter",true),j.optBoolean("sharing",false),provider,
                key,j.optInt("expiration",86400),j.optBoolean("countdownSound",true),j.optInt("stripCount",1),j.optInt("stripInterval",3),j.optBoolean("stripGrid",false),j.optBoolean("timestamp",false),j.optBoolean("sessionBranding",false))
        }
    }
}
