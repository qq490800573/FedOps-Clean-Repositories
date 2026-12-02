package com.example.healthcollector.fedops
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

class BusinessProviderTest {
    private class Fake(private val id:String, private val legacy:String="") : DatasetProvider {
        var calls=0
        override fun owns(datasetId:String)=datasetId==id
        override fun descriptors()=JSONArray().put(JSONObject().put("datasetId",id))
        override fun supportsLegacy(protocol:String)=legacy.isNotEmpty() && protocol==legacy
        override fun legacyCapabilities()=if(legacy.isEmpty()) JSONArray() else JSONArray().put(JSONObject().put("dataType",legacy))
        override fun export(protocol:String,request:JSONObject):File { calls++; return File(id) }
    }
    @Test fun arbitraryProvidersDiscoverAndRouteWithoutFallback(){
        val a=Fake("new-source-a"); val b=Fake("new-source-b","legacy-format")
        val registry=DatasetProviderRegistry(listOf(a,b))
        assertEquals(2,registry.descriptors().length());assertEquals(1,registry.legacyCapabilities().length())
        assertEquals(File("new-source-a"),registry.export("tensor-contract-v1",JSONObject().put("datasetId","new-source-a")))
        assertEquals(File("new-source-b"),registry.export("legacy-format",JSONObject()))
        try {registry.export("tensor-contract-v1",JSONObject().put("datasetId","missing"));fail("unknown routed")}catch(_:IllegalArgumentException){}
        assertEquals(1,a.calls);assertEquals(1,b.calls)
    }
    @Test fun duplicateProviderIdentityFailsClosed(){
        val r=DatasetProviderRegistry(listOf(Fake("duplicate"),Fake("duplicate")))
        try {r.descriptors();fail("collision accepted")}catch(_:IllegalArgumentException){}
        try {r.export("tensor-contract-v1",JSONObject().put("datasetId","duplicate"));fail("collision routed")}catch(_:IllegalArgumentException){}
    }
    @Test fun exactDeploymentPinOnlyInDebug(){
        val pin="a".repeat(64); val pkg="com.example.llamacppondevice"
        assertTrue(PinnedCallerPolicy.allows(pkg,true,pin,listOf(pin)))
        assertFalse(PinnedCallerPolicy.allows(pkg,false,pin,listOf(pin)))
        assertFalse(PinnedCallerPolicy.allows(pkg,true,"",listOf(pin)))
        assertFalse(PinnedCallerPolicy.allows(pkg,true,pin,listOf("b".repeat(64))))
        assertFalse(PinnedCallerPolicy.allows(pkg,true,pin,listOf(pin,pin)))
        assertFalse(PinnedCallerPolicy.allows("other.app",true,pin,listOf(pin)))
    }
}
