package com.example.llamacppondevice.federated.device
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
class PublishedModelCatalogTest {
 private fun catalog()=JsonParser.parseString("""{"schemaVersion":"1.0.0","taskId":"task","currentPublishedReleaseId":"release-new","items":[{"releaseId":"release-new","revision":2,"modelVersionId":"bbbbbbbbbbbbbbbbbbbbbbbb","status":"published","publishedAt":"2026-01-02T00:00:00Z","artifacts":[],"availability":"WAITING_OWNER_ARTIFACT_PUBLICATION"},{"releaseId":"release-old","revision":1,"modelVersionId":"cccccccccccccccccccccccc","status":"deprecated","publishedAt":"2026-01-01T00:00:00Z","artifacts":[],"availability":"WAITING_OWNER_ARTIFACT_PUBLICATION"}]}""").asJsonObject
 @Test fun currentAndHistoricalRemainDistinctWithoutCampaignOrInstallation(){val rows=PublishedModelCatalog.parse(catalog(),"task");assertTrue(rows[0].current);assertFalse(rows[1].current);assertEquals("release-old",rows[1].releaseId);assertTrue(rows[1].artifacts.isEmpty())}
 @Test fun wrongTaskUnpublishedAndDuplicateIdentityAreRejected(){
  try{PublishedModelCatalog.parse(catalog(),"different-task");fail()}catch(_:IllegalStateException){}
  for(status in listOf("candidate","withdrawn","ready")){val j=catalog();j.getAsJsonArray("items")[0].asJsonObject.addProperty("status",status);try{PublishedModelCatalog.parse(j,"task");fail()}catch(_:IllegalStateException){}}
  val j=catalog();j.getAsJsonArray("items").add(j.getAsJsonArray("items")[0].deepCopy());try{PublishedModelCatalog.parse(j,"task");fail()}catch(_:IllegalStateException){}
 }
}
