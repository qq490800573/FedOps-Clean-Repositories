package com.example.llamacppondevice.federated.inference
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class LocalAgentBindingTest {
 private fun manifest()=JsonParser.parseString("""{"schemaVersion":"2.0.0","runtimeProviderId":"onnxruntime-training-cpu","serverId":"server","recipientAccountId":"account","deviceId":"device","taskId":"task","releaseId":"release","modelVersionId":"model","artifactSetId":"artifact","manifestSha256":"manifest","downloads":[{"role":"inference-model","path":"model/infer.onnx","sha256":"${"a".repeat(64)}"},{"role":"preprocessing-contract","path":"contracts/input.json","sha256":"${"b".repeat(64)}"},{"role":"parameter-mapping","path":"contracts/mapping.json","sha256":"${"c".repeat(64)}"}]}""").asJsonObject
 @Test fun bindingNeedsNoCampaignAndPinsModelAndDeclaredFiles(){val m=manifest();val training=m.getAsJsonArray("downloads")[2].deepCopy().asJsonObject;training.addProperty("path","contracts/training-mapping.json");m.getAsJsonArray("downloads").add(training);val b=localAgentBinding(m);assertEquals(2,b.getAsJsonArray("parameterMappings").size());assertEquals("model.predict",b.get("toolId").asString);verifyLocalAgentBinding(b,m)
  for(field in listOf("serverId","recipientAccountId","deviceId","taskId","releaseId","modelVersionId","artifactSetId","manifestSha256")){val wrong=m.deepCopy();wrong.addProperty(field,"other");try{verifyLocalAgentBinding(b,wrong);fail(field)}catch(_:IllegalStateException){}}
 }
 @Test fun changedGraphShaOrMissingPreprocessingCannotReuseAgent(){val m=manifest();val b=localAgentBinding(m);m.getAsJsonArray("downloads")[0].asJsonObject.addProperty("sha256","d".repeat(64));try{verifyLocalAgentBinding(b,m);fail()}catch(_:IllegalStateException){}
  m.getAsJsonArray("downloads").remove(1);try{localAgentBinding(m);fail()}catch(_:IllegalStateException){}
 }
}
