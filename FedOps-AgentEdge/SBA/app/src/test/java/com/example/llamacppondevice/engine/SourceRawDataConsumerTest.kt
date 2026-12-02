package com.example.llamacppondevice.engine

import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.io.DataOutputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import com.fedops.data.FileTensorSource
import com.example.llamacppondevice.federated.device.SourceDeliveryManifest
import com.google.gson.JsonParser

class SourceRawDataConsumerTest {
    private fun contract(decoder: String, mapping: String, shape: String, regression: Boolean): String {
        val target=if(regression) """{"shape":[1],"dtype":"float32","semantic":"continuous"}""" else """{"shape":[],"dtype":"int64","semantic":"class-index"}"""
        val input="""{"shape":$shape,"dtype":"float32"}"""
        val declaration="""{"protocol":"fedops.raw-source-declaration.v1","decoder":"$decoder","modelInput":$input,"target":$target,"mapping":$mapping}"""
        val digest=FileTensorSource.sha(SourceDeliveryManifest.canonical(JsonParser.parseString(declaration)).toByteArray(Charsets.UTF_8))
        val hash="a".repeat(64)
        val classes=if(regression) "[]" else "[0,1]"
        val targetData=target.dropLast(1)+",\"classes\":$classes}"
        return """{"schemaVersion":"1.2.0","scope":"pre-fl-compatibility","model":{"format":"fedops.main-python-derived:v1","input":$input},"training":{"sourceEvaluation":{}},"data":{"input":$input,"target":$targetData,"preprocessing":[{"op":"identity"}],"batching":{"order":"sequential"},"providerRequirement":"source-compatible-preprocessed-tensor-batch","sourceDataContractSha256":"$hash","rawSourceDeclaration":{"sourceDataContractSha256":"$hash","declaration":$declaration,"declarationDigest":"$digest","status":"PARITY_UNVERIFIED"}}}"""
    }
    private val split="""{"policy":"torch-random-split-v1","seed":42,"validationFraction":0.2,"testFraction":0.2}"""
    private val csvMapping="""{"profile":"fedops.raw-local-diagnostic.v1","split":$split,"features":[{"column":"a","trim":true,"lowercase":true,"categories":{"x":1,"y":0},"operators":[]},{"column":"b","trim":true,"lowercase":false,"categories":null,"operators":[{"operation":"divide","argument":10.0}]}],"targetColumn":{"column":"z","trim":true,"lowercase":false,"categories":null,"operators":[]}}"""
    private fun csv(block:(File)->Unit){val f=File.createTempFile("raw-test",".csv");try{f.writeText("a,b,z\n X ,10,2\ny,20,3\nx,30,4\ny,40,5\nx,50,6\n");block(f)}finally{f.delete()}}
    @Test fun csvMappingAndPartitionBinding(){csv { f ->
        val c=contract("csv",csvMapping,"[2]",true)
        val raw=SourceRawDataConsumer.convert(f,c)
        val j=JSONObject(raw)
        assertEquals(1.0,j.getJSONArray("samples").getJSONObject(0).getJSONArray("values").getDouble(0),0.0)
        assertEquals(1.0,j.getJSONArray("samples").getJSONObject(0).getJSONArray("values").getDouble(1),0.0)
        assertEquals(2.0,j.getJSONArray("samples").getJSONObject(0).getJSONArray("target").getDouble(0),0.0)
        val p=JsonTensorDataProvider(raw,JSONObject(c));p.requireSourceDiagnosticPartitions(JSONObject(c))
        assertEquals(3,p.samples("train").size);assertEquals(1,p.samples("eval").size);assertEquals(1,p.samples("test").size)
        assertEquals("PARITY_UNVERIFIED",j.getJSONObject("rawSourceEvidence").getString("parityStatus"))
    }}
    @Test fun wrongDigestAndMissingDeclarationRejected(){csv{ f ->
        val c=JSONObject(contract("csv",csvMapping,"[2]",true));val data=c.getJSONObject("data")
        data.getJSONObject("rawSourceDeclaration").put("declarationDigest","b".repeat(64))
        assertTrue(runCatching{SourceRawDataConsumer.convert(f,c.toString())}.isFailure)
        data.remove("rawSourceDeclaration");assertTrue(runCatching{SourceRawDataConsumer.convert(f,c.toString())}.isFailure)
    }}
    @Test fun unknownCategoryRejected(){csv{f->
        f.writeText(f.readText().replace(" X ","unknown"));assertTrue(runCatching{SourceRawDataConsumer.convert(f,contract("csv",csvMapping,"[2]",true))}.isFailure)
    }}
    @Test fun idxDeclaredEntriesAndPixelOperators(){
        val f=File.createTempFile("raw-idx",".zip")
        try{
            ZipOutputStream(f.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("pixels"));val d=DataOutputStream(z);d.writeInt(0x803);d.writeInt(5);d.writeInt(1);d.writeInt(2);repeat(5){d.writeByte(0);d.writeByte(255)};z.closeEntry()
                z.putNextEntry(ZipEntry("labels"));d.writeInt(0x801);d.writeInt(5);repeat(5){d.writeByte(it%2)};z.closeEntry()
            }
            val mapping="""{"profile":"fedops.raw-local-diagnostic.v1","split":$split,"idxInputEntry":"pixels","idxTargetEntry":"labels","layout":"prepend-single-channel","pixelOperators":[{"operation":"divide","argument":255},{"operation":"float32"},{"operation":"subtract","argument":0.5},{"operation":"divide","argument":0.5}]}"""
            val c=contract("idx-pair",mapping,"[1,1,2]",false);val raw=SourceRawDataConsumer.convert(f,c)
            val a=JSONObject(raw).getJSONArray("samples").getJSONObject(0).getJSONArray("values")
            assertEquals(-1.0,a.getDouble(0),0.0);assertEquals(1.0,a.getDouble(1),0.0)
            assertTrue(runCatching{SourceRawDataConsumer.convert(f,contract("idx-pair",mapping.replace("\"pixels\"","\"wrong\""),"[1,1,2]",false))}.isFailure)
        }finally{f.delete()}
    }
}
