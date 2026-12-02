package com.example.llamacppondevice.engine
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.File
class ProducerConsumerContractTest {
    @Test fun realProducerEnvelope() {
        val contract = """{"data":{"batching":{"order":"sequential"},"input":{"dtype":"float32","shape":[2]},"preprocessing":[{"op":"identity"}],"providerRequirement":"source-compatible-preprocessed-tensor-batch","rawSourceDeclaration":{"declaration":{"decoder":"csv","mapping":{"features":[{"categories":{"a":1,"b":0},"column":"group","lowercase":true,"operators":[],"trim":true},{"categories":null,"column":"measurement","lowercase":false,"operators":[{"argument":10,"operation":"divide"}],"trim":true}],"profile":"fedops.raw-local-diagnostic.v1","split":{"policy":"torch-random-split-v1","seed":42,"testFraction":0.2,"validationFraction":0.2},"targetColumn":{"categories":null,"column":"result","lowercase":false,"operators":[],"trim":true}},"modelInput":{"dtype":"float32","shape":[2]},"protocol":"fedops.raw-source-declaration.v1","target":{"dtype":"float32","semantic":"continuous","shape":[1]}},"declarationDigest":"c7235ea8c310e58fe0a33bd7a0f00d8f402f953a6669b5eee2a189faf98fb9df","sourceDataContractSha256":"e651708dcf2a19f7d9f140380979110fb15f994f3600dfc6389fabbc52f2d926","status":"PARITY_UNVERIFIED"},"sourceDataContractSha256":"e651708dcf2a19f7d9f140380979110fb15f994f3600dfc6389fabbc52f2d926","target":{"classes":[],"dtype":"float32","semantic":"continuous","shape":[1]}},"model":{"format":"fedops.main-python-derived:v1","input":{"dtype":"float32","shape":[2]}},"schemaVersion":"1.2.0","scope":"pre-fl-compatibility","training":{"sourceEvaluation":{}}}"""
        val f = File.createTempFile("producer-wire", ".csv")
        try {
            f.writeText("group,measurement,result\n" + (0..9).joinToString("\n") { i -> "${if(i%2==0) "a" else "b"},${10*i},${i+1}" }+"\n")
            val j = JSONObject(SourceRawDataConsumer.convert(f, contract))
            val samples=j.getJSONArray("samples")
            assertEquals(10,samples.length())
            for(i in 0..9) {
                val row=samples.getJSONObject(i)
                assertEquals(if(i%2==0)1.0 else 0.0,row.getJSONArray("values").getDouble(0),0.0)
                assertEquals(i.toDouble(),row.getJSONArray("values").getDouble(1),0.0)
                assertEquals(i+1.0,row.getJSONArray("target").getDouble(0),0.0)
            }
            // Independent torch.randperm(10, generator=torch.Generator().manual_seed(42)) reference.
            assertEquals("[2,6,1,8,4,5]",j.getJSONArray("trainIndices").toString())
            assertEquals("[0,9]",j.getJSONArray("evalIndices").toString())
            assertEquals("[3,7]",j.getJSONArray("testIndices").toString())
            assertEquals("PARITY_UNVERIFIED",j.getJSONObject("rawSourceEvidence").getString("parityStatus"))
        } finally { f.delete() }
    }
}
