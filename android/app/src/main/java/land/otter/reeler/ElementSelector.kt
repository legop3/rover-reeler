package land.otter.reeler

import org.json.JSONObject

/** Stable semantic identity, not a screen location. A repeated control can be
 * explicitly selected by its occurrence in the accessibility hierarchy; refuse
 * to use that occurrence if the matching group has changed size. */
internal data class ElementIdentity(
    val id:String="", val text:String="", val description:String="", val role:String="",
    val context:List<String> = emptyList()
)
internal data class ElementSelector(
    val id:String="",val text:String="",val description:String="",val role:String="",
    val scope:String="",val occurrence:Int=0,val count:Int=1
) {
    init {
        require(listOf(id,text,description,role,scope).all { it.length<=180 && it.none(Char::isISOControl) })
        require(id.isNotBlank() || text.isNotBlank() || description.isNotBlank() || (scope.isNotBlank() && role.isNotBlank()))
        require(count in 1..700 && occurrence in 0 until count)
    }
    fun matches(node:ElementIdentity) =
        (id.isEmpty() || id==node.id) && (text.isEmpty() || text==node.text) &&
        (description.isEmpty() || description==node.description) && (role.isEmpty() || role==node.role) &&
        (scope.isEmpty() || scope in node.context)
    fun resolve(nodes:List<ElementIdentity>):Int? = resolveMatching(nodes.size){matches(nodes[it])}
    /** Preserve exact group-size/occurrence semantics without constructing
     * identities for every accessibility node in the fast path. */
    fun resolveMatching(size:Int,match:(Int)->Boolean):Int? {
        var found=0
        var selected:Int?=null
        for(index in 0 until size){
            if(!match(index))continue
            if(found==occurrence)selected=index
            found++
            if(found>count)return null
        }
        return if(found==count)selected else null
    }
    fun label() = listOf(description,text,id.substringAfterLast('/'),role.substringAfterLast('.')).first { it.isNotBlank() } +
        (if(count>1) " (${occurrence+1} of $count)" else "")
    fun encode() = "ui:"+JSONObject().apply {
        if(id.isNotEmpty())put("id",id)
        if(text.isNotEmpty())put("text",text)
        if(description.isNotEmpty())put("description",description)
        if(role.isNotEmpty())put("role",role)
        if(scope.isNotEmpty())put("scope",scope)
        if(count>1){put("occurrence",occurrence);put("count",count)}
    }.toString()
    companion object {
        fun decode(value:String):ElementSelector? {
            if(!value.startsWith("ui:"))return null
            val j=JSONObject(value.removePrefix("ui:"))
            return ElementSelector(j.optString("id"),j.optString("text"),j.optString("description"),j.optString("role"),
                j.optString("scope"),j.optInt("occurrence",0),j.optInt("count",1))
        }
        /** Only offered as an explicit alternative: matching a stable ID
         * may intentionally operate a control whose description changes. */
        fun byResource(nodes:List<ElementIdentity>,index:Int):ElementSelector? {
            val n=nodes[index]
            if(n.id.isBlank())return null
            val base=ElementSelector(id=n.id,role=n.role)
            return (listOf(base)+n.context.distinct().map { base.copy(scope=it) }).firstOrNull { it.resolve(nodes)==index }
        }
        fun choose(nodes:List<ElementIdentity>,index:Int):ElementSelector? {
            val n=nodes[index]
            // Prefer the accessibility description (often the action/state)
            // over secondary text such as a changing counter. Keep an exact
            // text variant for distinguishing otherwise identical elements.
            val primary=runCatching { ElementSelector(n.id,if(n.description.isEmpty())n.text else "",n.description,n.role) }.getOrNull()
            val exact=runCatching { ElementSelector(n.id,n.text,n.description,n.role) }.getOrNull()
            val candidates=buildList {
                for(base in listOfNotNull(primary,exact).distinct()) {
                    add(base)
                    for(scope in n.context.distinct())add(base.copy(scope=scope))
                }
                if(primary==null)for(scope in n.context.distinct()) {
                    runCatching { ElementSelector(n.id,n.text,n.description,n.role,scope) }.getOrNull()?.let { add(it) }
                }
            }
            candidates.firstOrNull { it.resolve(nodes)==index }?.let { return it }
            val candidate=candidates.minByOrNull { s->nodes.count { s.matches(it) } } ?: return null
            val group=nodes.indices.filter { candidate.matches(nodes[it]) }
            if(index !in group)return null
            return candidate.copy(occurrence=group.indexOf(index),count=group.size)
        }
    }
}
internal fun validateTarget(target:String) {
    require(target.none(Char::isISOControl)) { "Invalid UI target" }
    if(target.startsWith("ui:")) {
        require(target.length<=1600) { "UI selector too large" }
        ElementSelector.decode(target)
    } else require(target.length<=180) { "Invalid UI target" }
}
