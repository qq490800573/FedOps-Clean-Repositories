package com.fedops.data
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Raw-to-model conversion capability; Schema is parsed, not equated to Task version.
 * Main-derived model-input profiles require separately bound preprocessing and explicit partitions.
 */
object RawTensorContractCapabilities {
 fun requireAutomaticSplit(contract:JSONObject) {
  val data=contract.getJSONObject("data")
  val version=contract.optString("schemaVersion")
  val supported=when(version) {
   "1.1.0"->true
   "1.2.0"->contract.optString("scope")!="pre-fl-compatibility" && contract.getJSONObject("model").optString("format")=="fedops.declarative-torch-graph:v1"
   else->false
  }
  require(supported){"DATA_CONTRACT_CAPABILITY_UNAVAILABLE: raw adapter cannot satisfy this input stage/schema"}
  val split=data.optJSONObject("split")?:error("DATA_CONTRACT_MISMATCH: explicit split declaration required")
  val batch=data.getJSONObject("batching")
  require(split.getString("policy")=="torch-random-split-v1" && split.getString("generatorSharing")=="split-and-training" && split.getString("evalPartition")=="validation" && split.getInt("minimumPartitionSize")==1 && batch.getString("order")=="torch-dataloader-v1" && !batch.getBoolean("dropLast") && split.getLong("seed")==batch.getLong("seed")){"DATA_CONTRACT_CAPABILITY_UNAVAILABLE: split/batch policy"}
  val vf=split.getDouble("validationFraction");val tf=split.getDouble("testFraction")
  require(vf>0 && tf>0 && vf+tf<1){"DATA_CONTRACT_MISMATCH: split fractions"}
 }
}
interface GenericDataSourceProvider : AutoCloseable {
 fun discoverSources():List<String>
 fun listDatasets():List<JSONObject>
 fun describeDataset(datasetId:String):JSONObject
 fun validateContract(datasetId:String,contract:JSONObject):JSONObject
 fun openTensorBatch(datasetId:String,contract:JSONObject):String
 override fun close() {}
}
/** File-format adapters produce raw tensors; the existing runtime owns declared preprocessing. */
class FileTensorSource(private val file:File,private val sourceId:String,private val datasetId:String) : GenericDataSourceProvider {
 override fun discoverSources()=listOf(sourceId)
 override fun listDatasets()=if(file.isFile)listOf(describeDataset(datasetId))else emptyList()
 private fun requireDataset(id:String){require(id==datasetId && file.isFile){"MISSING_LOCAL_SAMPLES"};require(file.length()<=128L*1024*1024){"DATA_SOURCE_TOO_LARGE"}}
 override fun describeDataset(datasetId:String):JSONObject {
  requireDataset(datasetId)
  val d=JSONObject().put("sourceId",sourceId).put("datasetId",datasetId).put("contractVersion","1.0.0")
   .put("provenance",JSONObject().put("origin","user-imported-file-not-device-collected").put("sha256",fileSha(file)))
   .put("preprocessing","requires-task-contract").put("supportedTaskTypes",JSONArray().put("declarative-tensor-contract")).put("shape",JSONObject.NULL).put("dtype",JSONObject.NULL).put("labelSchema",JSONObject.NULL)
  if(file.extension.lowercase()=="csv") {
   val rows=csv(file.readText());d.put("dataModality","tabular").put("inputNames",JSONArray(rows.first())).put("sampleCount",rows.size-1)
  }else if(file.extension.lowercase()=="zip") {
   val pair=idx();d.put("dataModality","image").put("inputNames",JSONArray().put("IDX tensor")).put("shape",JSONArray(pair.first)).put("dtype","uint8").put("sampleCount",pair.second.length()).put("labelSchema","IDX class index")
  }else {
   val j=JSONObject(file.readText());d.put("dataModality","tensor").put("inputNames",JSONArray().put("raw tensor")).put("shape",j.getJSONArray("shape")).put("dtype",j.getString("dtype")).put("sampleCount",j.getJSONArray("samples").length())
  }
  return d
 }
 override fun validateContract(datasetId:String,contract:JSONObject):JSONObject {
  val raw=JSONObject(openTensorBatch(datasetId,contract))
  validateTensors(raw,contract)
  return describeDataset(datasetId).put("contractStatus","COMPATIBLE").put("shape",raw.getJSONArray("shape")).put("dtype",raw.getString("dtype"))
 }
 /** Export model-ready CSV tensors without changing the consumer's declared partition policy. */
 fun openPreparedCsv(datasetId:String,contract:JSONObject):String {
  require(file.extension.equals("csv",ignoreCase=true)){"PREPARED_CSV_REQUIRED"}
  require(!contract.has("scope")){"PREPARED_TENSORS_REQUIRE_FORMAL_CONTRACT"}
  RawTensorContractCapabilities.requireAutomaticSplit(contract)
  val data=contract.getJSONObject("data")
  val mapping=data.getJSONObject("sourceMapping")
  require(mapping.getString("datasetId")==datasetId){"DATA_CONTRACT_MISMATCH: dataset binding"}
  val steps=data.getJSONArray("preprocessing")
  val binding=if(isPreparedRegressionContract(contract)) preparedRegressionDataBinding(contract) else null
  if(binding!=null) {
   require(mapping.getJSONArray("featureColumns").toString()==binding.getJSONArray("featureOrder").toString()){
    "DATA_CONTRACT_MISMATCH: prepared feature order"
   }
  } else {
   require(steps.length()==0 || (steps.length()==1 && steps.getJSONObject(0).getString("op")=="identity")){
    "PREPARED_TENSOR_REQUIRES_IDENTITY_CONSUMER"
   }
  }
  val raw=JSONObject(openTensorBatch(datasetId,contract,strictCsvCategories=true))
  if(binding!=null) raw.put("dataBinding",binding)
  validateTensors(raw,contract)
  return raw.toString().also { require(it.toByteArray(Charsets.UTF_8).size<=8*1024*1024){"PREPARED_TENSOR_EXPORT_TOO_LARGE"} }
 }
 private fun validateTensors(raw:JSONObject,contract:JSONObject) {
  val data=contract.getJSONObject("data");val input=data.getJSONObject("input")
  require(raw.getJSONArray("shape").toString()==input.getJSONArray("shape").toString() && raw.getString("dtype")==input.getString("dtype")){"DATA_CONTRACT_MISMATCH: input"}
  val shape=input.getJSONArray("shape");val width=(0 until shape.length()).fold(1){n,i->Math.multiplyExact(n,shape.getInt(i).also{require(it>0)})};val rows=raw.getJSONArray("samples")
  require(rows.length()>1 && width.toLong()*rows.length()<=2000000){"MISSING_LOCAL_SAMPLES or data budget exceeded"}
  for(i in 0 until rows.length()) {val row=rows.getJSONObject(i);val values=row.getJSONArray("values");require(values.length()==width){"DATA_CONTRACT_MISMATCH: sample shape"}
   for(k in 0 until values.length()){require(values.get(k) is Number);val v=values.getDouble(k);require(v.isFinite());if(input.getString("dtype")!="float32")require(v%1.0==0.0);if(input.getString("dtype")=="uint8")require(v in 0.0..255.0)}
   val target=data.getJSONObject("target")
   if(target.optString("semantic")=="continuous") {
    require(target.getString("dtype")=="float32" && (target.optJSONArray("classes")?.length()?:0)==0){"DATA_CONTRACT_MISMATCH: continuous target"}
    val ts=target.getJSONArray("shape");val tw=(0 until ts.length()).fold(1){n,k->Math.multiplyExact(n,ts.getInt(k).also{require(it>0)})}
    val ys=row.getJSONArray("target");require(tw in 1..65536 && ys.length()==tw)
    for(k in 0 until ys.length()){require(ys.get(k) is Number && ys.getDouble(k).toFloat().isFinite())}
   }else{
    require(row.get("target") is Int || row.get("target") is Long);val y=row.getLong("target")
    val classes=target.getJSONArray("classes");require(classes.length()>0 && y in 0 until classes.length().toLong()){"DATA_CONTRACT_MISMATCH: class index"}
   }
  }
 }
 override fun openTensorBatch(datasetId:String,contract:JSONObject):String =
  openTensorBatch(datasetId,contract,strictCsvCategories=false)

 private fun openTensorBatch(datasetId:String,contract:JSONObject,strictCsvCategories:Boolean):String {
  requireDataset(datasetId)
  val data=contract.getJSONObject("data");val input=data.getJSONObject("input");val shape=input.getJSONArray("shape");val dtype=input.getString("dtype")
  val samples:JSONArray
  if(file.extension.lowercase() in setOf("zip","csv"))RawTensorContractCapabilities.requireAutomaticSplit(contract)
  if(file.extension.lowercase()=="zip") {
   val mapping=data.optJSONObject("sourceMapping")?:error("DATA_CONTRACT_MISMATCH: explicit IDX entry mapping required")
   val pair=IdxPairDecoder.read(file)
   require(pair.inputEntry==mapping.getString("idxInputEntry") && pair.targetEntry==mapping.getString("idxTargetEntry")){"DATA_CONTRACT_MISMATCH: declared IDX entries differ"}
   require(dtype=="uint8" && JSONArray(pair.shape).toString()==shape.toString()){"DATA_CONTRACT_MISMATCH: IDX input shape/dtype"};samples=idxRows(pair)
  }else if(file.extension.lowercase()=="csv") {
   val rows=csv(file.readText());val header=rows.first();val mapping=data.optJSONObject("sourceMapping")?:error("DATA_CONTRACT_MISMATCH: explicit CSV sourceMapping required")
   val columns=mapping.getJSONArray("featureColumns");val target=mapping.getString("targetColumn")
   val width=(0 until shape.length()).fold(1){n,i->Math.multiplyExact(n,shape.getInt(i))};require(columns.length()==width){"DATA_CONTRACT_MISMATCH: explicit feature order/shape"}
   val featureNames=List(columns.length()){columns.getString(it)}
   val operators=if(mapping.has("numericOperators")) mapping.getJSONObject("numericOperators") else null
   val columnRules=mapping.optJSONObject("columnRules")
   require(!mapping.has("columnRules") || columnRules!=null){"PREPARED_COLUMN_RULES_INVALID"}
   val preparedColumns=columnRules?.let { rules ->
    require(strictCsvCategories && operators==null && !mapping.has("categoricalMaps") && dtype=="float32"){
     "PREPARED_COLUMN_RULES_REQUIRE_PROVIDER"
    }
    require(rules.keys().asSequence().toSet()==(featureNames+target).toSet()){
     "PREPARED_COLUMN_RULES_MISMATCH"
    }
    val minimum=mapping.getInt("minimumRows")
    require(minimum in 3..100000 && rows.size-1>=minimum){"PREPARED_MINIMUM_ROWS"}
    (featureNames+target).associateWith { PreparedCsvColumn.parse(it,header,rules.getJSONObject(it)) }
   }
   val indices=if(preparedColumns==null) (featureNames+target).associateWith { column ->
    header.indexOf(column).also { require(it>=0){"DATA_CONTRACT_MISMATCH: CSV column missing"} }
   } else emptyMap()
   if(operators!=null) {
    require(dtype=="float32") {"DATA_CONTRACT_CAPABILITY_UNAVAILABLE: numeric operators require float32"}
    val steps=data.getJSONArray("preprocessing")
    require((steps.length()==0 && (strictCsvCategories || isPreparedRegressionContract(contract))) || (steps.length()==1 && steps.getJSONObject(0).getString("op")=="identity")) {"DATA_CONTRACT_CAPABILITY_UNAVAILABLE: avoid double preprocessing"}
    val features=(0 until columns.length()).map { columns.getString(it) }.toSet()
    require(operators.keys().asSequence().all { it in features || (it==target && data.getJSONObject("target").optString("semantic")=="continuous") }) {"DATA_CONTRACT_MISMATCH: operator column"}
   }
   val plans=operators?.let { o -> o.keys().asSequence().associateWith { column ->
    val a=o.getJSONArray(column); require(a.length()<=32)
    List(a.length()) { k -> val step=a.getJSONObject(k);require(step.keys().asSequence().all { it=="operation" || it=="argument" });
     DeclaredNumericOperators.Step(step.getString("operation"),if(step.has("argument")) (step.get("argument") as? Number ?: error("INVALID_OPERATOR_ARGUMENT")).toDouble() else null)
    }
   } } ?: emptyMap()
   samples=JSONArray()
   require(rows.size-1<=100000 && width.toLong()*(rows.size-1)<=2000000){"DATA_SOURCE_BATCH_CAPACITY_EXCEEDED: no samples truncated"}
   for(row in rows.drop(1)) {
    require(row.size==header.size){"DATA_CONTRACT_MISMATCH: CSV row width"}
    fun numeric(column:String,value:String):Number {
     val categories=mapping.optJSONObject("categoricalMaps")?.optJSONObject(column)
     val mapped=categories?.opt(value)
     if(strictCsvCategories && categories!=null) require(mapped is Number){"UNKNOWN_CATEGORY"}
     val number=(mapped as? Number)?.toDouble()?:value.toDoubleOrNull()?:error("DATA_CONTRACT_MISMATCH: explicit encoding needed for $column")
     require(number.isFinite());return plans[column]?.let { DeclaredNumericOperators.transform(number,it).toDouble() } ?: number
    }
    fun read(column:String):Double = preparedColumns?.getValue(column)?.read(row)?.toDouble()
      ?: numeric(column,row[indices.getValue(column)]).toDouble()
    val values=JSONArray();featureNames.forEach { values.put(read(it)) }
    val targetValue=read(target)
    val targetSpec=data.getJSONObject("target")
    val y:Any=if(targetSpec.optString("semantic")=="continuous"){
     val ts=targetSpec.getJSONArray("shape");require(targetSpec.getString("dtype")=="float32" && ts.length()==1 && ts.getInt(0)==1){"DATA_CONTRACT_CAPABILITY_UNAVAILABLE: scalar CSV target mapping"}
     require(targetValue.toFloat().isFinite());JSONArray().put(targetValue)
    }else {require(targetSpec.getString("dtype").startsWith("int") && targetValue%1.0==0.0 && targetValue>=0 && targetValue<targetSpec.getJSONArray("classes").length());targetValue.toLong()}
    samples.put(JSONObject().put("values",values).put("target",y))
   }
  }else {
   val j=JSONObject(file.readText());require(j.getString("dtype")==dtype && j.getJSONArray("shape").toString()==shape.toString()){"DATA_CONTRACT_MISMATCH: tensor schema"}
   return file.readText() // Preserve explicit source split; existing contract validator checks every value.
  }
  require(samples.length()>1){"MISSING_LOCAL_SAMPLES"}
  RawTensorContractCapabilities.requireAutomaticSplit(contract)
  return JSONObject().put("schemaVersion","1.0.0").put("dtype",dtype).put("shape",shape).put("samples",samples).put("provenance",describeWithoutReading()).toString()
 }
 private fun describeWithoutReading()=JSONObject().put("sourceId",sourceId).put("datasetId",datasetId).put("origin","user-imported-offline-dataset-not-device-collected")
 private fun idxRows(pair:IdxPairDecoder.PairData)=JSONArray().apply {
  pair.images.forEachIndexed { i,row->put(JSONObject().put("values",JSONArray(row.toList())).put("target",pair.labels[i])) }
 }
 private fun idx():Pair<List<Int>,JSONArray> {
  val pair=IdxPairDecoder.read(file)
  return pair.shape to idxRows(pair)
 }
 companion object {
  fun fileSha(file:File):String {val d=MessageDigest.getInstance("SHA-256");file.inputStream().use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}};return d.digest().joinToString(""){"%02x".format(it)}}
  fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
  fun csv(raw:String):List<List<String>> {
   require(raw.length<=8*1024*1024){"DATA_SOURCE_TOO_LARGE"};val rows=mutableListOf<List<String>>();var row=mutableListOf<String>();val value=StringBuilder();var quoted=false;var i=0
   while(i<raw.length){val c=raw[i++];when {c=='"'->{if(quoted&&i<raw.length&&raw[i]=='"'){value.append('"');i++}else quoted=!quoted};c==','&&!quoted->{row.add(value.toString());value.setLength(0)};c=='\n'&&!quoted->{row.add(value.toString().trimEnd('\r'));if(row.any{it.isNotBlank()})rows.add(row);row=mutableListOf();value.setLength(0)};else->value.append(c)}}
   require(!quoted){"DATA_CONTRACT_MISMATCH: malformed CSV"};if(value.isNotEmpty()||row.isNotEmpty()){row.add(value.toString().trimEnd('\r'));rows.add(row)};require(rows.size>1 && rows.first().distinct().size==rows.first().size);return rows
  }
 }
}
