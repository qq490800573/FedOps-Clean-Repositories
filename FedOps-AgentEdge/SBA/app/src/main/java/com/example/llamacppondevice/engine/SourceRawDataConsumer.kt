package com.example.llamacppondevice.engine

import com.fedops.data.DeclaredNumericOperators as Ops
import com.fedops.data.FileTensorSource
import com.fedops.data.IdxPairDecoder
import com.fedops.data.RawImportFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Source-declared local diagnostic conversion, not a parity attestation or execution grant. */
internal object SourceRawDataConsumer {
    fun supports(contract: JSONObject): Boolean = contract.optString("schemaVersion") == "1.2.0" &&
        contract.optString("scope") == "pre-fl-compatibility" &&
        contract.getJSONObject("model").optString("format") == "fedops.main-python-derived:v1"

    private fun keys(o: JSONObject, vararg names: String) {
        require(o.keys().asSequence().toSet() == names.toSet()) { "RAW_MAPPING_FIELDS_UNSUPPORTED" }
    }
    private fun array(a: JSONArray): List<Any> = List(a.length()) { a.get(it) }
    private fun integer(v: Any): Int {
        require(v is Int || v is Long) { "RAW_INTEGER_REQUIRED" }
        return Math.toIntExact((v as Number).toLong())
    }
    private fun number(v: Any): Double {
        require(v is Number && v.toDouble().isFinite()) { "RAW_NUMBER_REQUIRED" }
        return v.toDouble()
    }
    private fun steps(a: JSONArray): List<Ops.Step> = array(a).map { v ->
        val o = v as JSONObject
        require(o.keys().asSequence().toSet() in setOf(setOf("operation"),setOf("operation","argument"))) { "RAW_OPERATOR_FIELDS_UNSUPPORTED" }
        Ops.Step(o.getString("operation"), if(o.has("argument")) number(o.get("argument")) else null)
    }.also { require(it.size <= 32) }
    private data class Column(val name: String,val trim: Boolean,val lowercase: Boolean,val categories: Map<String,Double>?,val ops: List<Ops.Step>,val aliases: List<String>,val strictMinimum: Double?) {
        fun value(s: String): Float {
            val x=Ops.encode(s,categories,trim,lowercase)
            require(strictMinimum==null || x>strictMinimum) { "RAW_STRICT_MINIMUM" }
            return Ops.transform(x,ops)
        }
        fun read(row: List<String>, indices: List<Int>): Float = value(indices.asSequence().map { row[it] }.firstOrNull { it.isNotEmpty() } ?: error("RAW_REQUIRED_VALUE_MISSING"))
    }
    private fun column(o: JSONObject, extended: Boolean): Column {
        if(extended) keys(o,"column","trim","lowercase","categories","operators","aliases","strictMinimum") else keys(o,"column","trim","lowercase","categories","operators")
        require(o.get("trim") is Boolean && o.get("lowercase") is Boolean)
        val cats=if(o.isNull("categories")) null else o.getJSONObject("categories").let { c ->
            c.keys().asSequence().associateWith { number(c.get(it)) }.also { require(it.isNotEmpty() && it.size<=1024) }
        }
        val name=o.getString("column").also { require(it.isNotBlank()) }
        val aliases=if(extended) array(o.getJSONArray("aliases")).map { it as String } else listOf(name)
        require(aliases.size in 1..32 && aliases.first()==name && aliases.distinct()==aliases && aliases.all { it.isNotBlank() })
        val minimum=if(extended && !o.isNull("strictMinimum")) number(o.get("strictMinimum")) else null
        return Column(name,o.getBoolean("trim"),o.getBoolean("lowercase"),cats,steps(o.getJSONArray("operators")),aliases,minimum)
    }
    fun compact(file: File, contractText: String): GenericTensorDataProvider {
        val contract=JSONObject(contractText)
        require(supports(contract)) { "RAW_SOURCE_PROFILE_UNSUPPORTED" }
        val binding=sourceDiagnosticDataBinding(contract)
        val data=contract.getJSONObject("data")
        val evidence=data.optJSONObject("rawSourceDeclaration") ?: error("RAW_SOURCE_DECLARATION_REQUIRED")
        keys(evidence,"sourceDataContractSha256","declaration","declarationDigest","status")
        require(evidence.getString("status")=="PARITY_UNVERIFIED" && evidence.getString("sourceDataContractSha256")==data.getString("sourceDataContractSha256")) { "RAW_SOURCE_IDENTITY_MISMATCH" }
        val declared=evidence.getJSONObject("declaration")
        val rawDeclaration=com.google.gson.JsonParser.parseString(contractText).asJsonObject.getAsJsonObject("data").getAsJsonObject("rawSourceDeclaration").getAsJsonObject("declaration")
        val canonical=com.example.llamacppondevice.federated.device.SourceDeliveryManifest.canonical(rawDeclaration)
        require(FileTensorSource.sha(canonical.toByteArray(Charsets.UTF_8))==evidence.getString("declarationDigest")) { "RAW_SOURCE_DECLARATION_DIGEST_MISMATCH" }
        keys(declared,"protocol","decoder","modelInput","target","mapping")
        require(declared.getString("protocol")=="fedops.raw-source-declaration.v1")
        val input=data.getJSONObject("input");val target=data.getJSONObject("target")
        val expectedInput=JSONObject().put("shape",input.getJSONArray("shape")).put("dtype",input.getString("dtype"))
        val expectedTarget=JSONObject().put("shape",target.getJSONArray("shape")).put("dtype",target.getString("dtype")).put("semantic",target.getString("semantic"))
        require(tensorContractDigest(expectedInput)==tensorContractDigest(declared.getJSONObject("modelInput")) && tensorContractDigest(expectedTarget)==tensorContractDigest(declared.getJSONObject("target"))) { "RAW_SOURCE_TENSOR_MISMATCH" }
        val shape=array(input.getJSONArray("shape")).map(::integer)
        val width=shape.fold(1){ n,d -> require(d>0); Math.multiplyExact(n,d) }
        require(width in 1..65536)
        val mapping=declared.getJSONObject("mapping")
        val profile=mapping.getString("profile")
        val extended=profile=="fedops.raw-local-diagnostic.v2"
        require(profile=="fedops.raw-local-diagnostic.v1" || (extended && declared.getString("decoder")=="csv")) { "RAW_MAPPING_PROFILE_UNSUPPORTED" }
        val split=mapping.getJSONObject("split")
        if(split.has("epochOrder")) {
            keys(split,"policy","seed","validationFraction","testFraction","epochOrder")
            require(split.getString("epochOrder")=="torch-dataloader-shared-generator-v1") { "RAW_EPOCH_ORDER_UNSUPPORTED" }
        } else keys(split,"policy","seed","validationFraction","testFraction")
        require(split.getString("policy")=="torch-random-split-v1")
        val seed=integer(split.get("seed")).toLong()
        val vf=number(split.get("validationFraction"));val tf=number(split.get("testFraction"))
        val regression=target.getString("semantic")=="continuous"
        val classes=target.getJSONArray("classes").length()
        require(declared.getString("decoder")=="idx-pair" && !regression && classes>0)
        keys(mapping,"profile","split","idxInputEntry","idxTargetEntry","pixelOperators","layout")
        require(target.getString("semantic")=="class-index" && target.getString("dtype")=="int64" && target.getJSONArray("shape").length()==0)
        require(RawImportFormat.detect(file)==RawImportFormat.Kind.ZIP)
        val before=FileTensorSource.fileSha(file)
        val rows=com.fedops.data.CompactIdxRows.openZip(file,mapping.getString("idxInputEntry"),mapping.getString("idxTargetEntry"))
        val expectedShape=when(mapping.getString("layout")){"identity"->rows.shape;"prepend-single-channel"->listOf(1)+rows.shape;else->error("RAW_IDX_LAYOUT_UNSUPPORTED")}
        require(expectedShape==shape && tensorContractDigest(contract.getJSONObject("model").getJSONObject("input").let { JSONObject().put("shape",it.getJSONArray("shape")).put("dtype",it.getString("dtype")) })==tensorContractDigest(expectedInput)) { "RAW_IDX_MODEL_SHAPE" }
        val ops=steps(mapping.getJSONArray("pixelOperators"))
        // Validate every possible uint8 value before marking the snapshot readable.
        for(i in 0..255) Ops.transform(i.toDouble(),ops)
        for(i in 0 until rows.size) require(rows.label(i) in 0 until classes) { "RAW_IDX_LABEL_RANGE" }
        val p=DeclaredSourceSplit.create(rows.size,seed,vf,tf)
        require(FileTensorSource.fileSha(file)==before) { "RAW_SOURCE_CHANGED_DURING_READ" }
        return CompactSourceTensorProvider(rows,ops,p,contract,if(split.has("epochOrder")) DeclaredEpochSampler.resume(rows.size,seed,vf,tf,p.train,p.validation,p.test) else null)
    }
    fun isCompactIdx(contract: JSONObject): Boolean = supports(contract) &&
        contract.getJSONObject("data").optJSONObject("rawSourceDeclaration")?.optJSONObject("declaration")?.optString("decoder")=="idx-pair"
    fun convert(file: File, contractText: String): String {
        val contract=JSONObject(contractText)
        require(supports(contract)) { "RAW_SOURCE_PROFILE_UNSUPPORTED" }
        val binding=sourceDiagnosticDataBinding(contract)
        val data=contract.getJSONObject("data")
        val evidence=data.optJSONObject("rawSourceDeclaration") ?: error("RAW_SOURCE_DECLARATION_REQUIRED")
        keys(evidence,"sourceDataContractSha256","declaration","declarationDigest","status")
        require(evidence.getString("status")=="PARITY_UNVERIFIED" && evidence.getString("sourceDataContractSha256")==data.getString("sourceDataContractSha256")) { "RAW_SOURCE_IDENTITY_MISMATCH" }
        val declared=evidence.getJSONObject("declaration")
        val rawDeclaration=com.google.gson.JsonParser.parseString(contractText).asJsonObject.getAsJsonObject("data").getAsJsonObject("rawSourceDeclaration").getAsJsonObject("declaration")
        val canonical=com.example.llamacppondevice.federated.device.SourceDeliveryManifest.canonical(rawDeclaration)
        require(FileTensorSource.sha(canonical.toByteArray(Charsets.UTF_8))==evidence.getString("declarationDigest")) { "RAW_SOURCE_DECLARATION_DIGEST_MISMATCH" }
        keys(declared,"protocol","decoder","modelInput","target","mapping")
        require(declared.getString("protocol")=="fedops.raw-source-declaration.v1")
        val input=data.getJSONObject("input");val target=data.getJSONObject("target")
        val expectedInput=JSONObject().put("shape",input.getJSONArray("shape")).put("dtype",input.getString("dtype"))
        val expectedTarget=JSONObject().put("shape",target.getJSONArray("shape")).put("dtype",target.getString("dtype")).put("semantic",target.getString("semantic"))
        require(tensorContractDigest(expectedInput)==tensorContractDigest(declared.getJSONObject("modelInput")) && tensorContractDigest(expectedTarget)==tensorContractDigest(declared.getJSONObject("target"))) { "RAW_SOURCE_TENSOR_MISMATCH" }
        val shape=array(input.getJSONArray("shape")).map(::integer)
        val width=shape.fold(1){ n,d -> require(d>0); Math.multiplyExact(n,d) }
        require(width in 1..65536)
        val mapping=declared.getJSONObject("mapping")
        val profile=mapping.getString("profile")
        val extended=profile=="fedops.raw-local-diagnostic.v2"
        require(profile=="fedops.raw-local-diagnostic.v1" || (extended && declared.getString("decoder")=="csv")) { "RAW_MAPPING_PROFILE_UNSUPPORTED" }
        val split=mapping.getJSONObject("split")
        if(split.has("epochOrder")) {
            keys(split,"policy","seed","validationFraction","testFraction","epochOrder")
            require(split.getString("epochOrder")=="torch-dataloader-shared-generator-v1") { "RAW_EPOCH_ORDER_UNSUPPORTED" }
        } else keys(split,"policy","seed","validationFraction","testFraction")
        require(split.getString("policy")=="torch-random-split-v1")
        val seed=integer(split.get("seed")).toLong()
        val vf=number(split.get("validationFraction"));val tf=number(split.get("testFraction"))
        val regression=target.getString("semantic")=="continuous"
        val classes=target.getJSONArray("classes").length()
        val rows=JSONArray()
        fun append(values: FloatArray, y: Float) {
            require(values.size==width && values.all(Float::isFinite) && y.isFinite())
            require(rows.length()<100000 && (rows.length()+1L)*width<=2000000) { "RAW_DATA_CAPACITY_EXCEEDED" }
            val label: Any=if(regression) {
                require(target.getString("dtype")=="float32" && target.getJSONArray("shape").toString()=="[1]" && classes==0)
                JSONArray().put(y.toDouble())
            } else {
                require(target.getString("semantic")=="class-index" && target.getString("dtype")=="int64" && target.getJSONArray("shape").length()==0 && y.toDouble()%1.0==0.0 && y>=0 && y<classes)
                y.toInt()
            }
            rows.put(JSONObject().put("values",JSONArray(values.map{it.toDouble()})).put("target",label))
        }
        require(file.isFile && file.length() in 1..(128L*1024*1024))
        val originalSha=FileTensorSource.fileSha(file)
        when(declared.getString("decoder")) {
            "csv" -> {
                if(extended) keys(mapping,"profile","split","features","targetColumn","minimumRows") else keys(mapping,"profile","split","features","targetColumn")
                require(RawImportFormat.detect(file)==RawImportFormat.Kind.CSV && file.length()<=8L*1024*1024)
                val feature=array(mapping.getJSONArray("features")).map { column(it as JSONObject,extended) }
                val label=column(mapping.getJSONObject("targetColumn"),extended)
                val names=(feature+label).flatMap { it.aliases }
                require(feature.size==width && names.distinct().size==names.size)
                val records=FileTensorSource.csv(file.readText().removePrefix("\uFEFF"));val header=records.first()
                require(header.distinct().size==header.size) { "RAW_DUPLICATE_HEADER" }
                fun indices(c: Column)=c.aliases.map { header.indexOf(it) }.filter { it>=0 }.also { require(it.isNotEmpty()) }
                val ix=feature.map(::indices);val yi=indices(label)
                for(row in records.drop(1)) { require(row.size==header.size);append(FloatArray(width){i->feature[i].read(row,ix[i])},label.read(row,yi)) }
                if(extended) { val min=integer(mapping.get("minimumRows"));require(min in 3..100000 && rows.length()>=min) { "RAW_MINIMUM_ROWS" } }
            }
            "idx-pair" -> {
                keys(mapping,"profile","split","idxInputEntry","idxTargetEntry","pixelOperators","layout")
                require(!regression && RawImportFormat.detect(file)==RawImportFormat.Kind.ZIP)
                val pair=IdxPairDecoder.read(file)
                require(pair.inputEntry==mapping.getString("idxInputEntry") && pair.targetEntry==mapping.getString("idxTargetEntry"))
                val expectedShape=when(mapping.getString("layout")){"identity"->pair.shape;"prepend-single-channel"->listOf(1)+pair.shape;else->error("RAW_IDX_LAYOUT_UNSUPPORTED")}
                require(shape==expectedShape)
                val ops=steps(mapping.getJSONArray("pixelOperators"))
                pair.images.forEachIndexed { i,x -> append(FloatArray(width){j->Ops.transform(x[j].toDouble(),ops)},pair.labels[i].toFloat()) }
            }
            else -> error("RAW_SOURCE_DECODER_UNSUPPORTED")
        }
        require(FileTensorSource.fileSha(file)==originalSha) { "RAW_SOURCE_CHANGED_DURING_READ" }
        val p=DeclaredSourceSplit.create(rows.length(),seed,vf,tf)
        val result=JSONObject().put("schemaVersion","1.0.0").put("dtype","float32").put("shape",input.getJSONArray("shape"))
            .put("samples",rows).put("trainIndices",JSONArray(p.train)).put("evalIndices",JSONArray(p.validation)).put("testIndices",JSONArray(p.test))
            .put("dataBinding",binding).put("rawSourceEvidence",JSONObject().put("sourceFileSha256",originalSha).put("declarationDigest",evidence.getString("declarationDigest")).put("parityStatus","PARITY_UNVERIFIED"))
            .toString()
        require(result.toByteArray(Charsets.UTF_8).size<=8*1024*1024) { "RAW_DATA_SERIALIZED_CAPACITY_EXCEEDED" }
        // Validate with the real consumer, including coverage and exact tensor binding.
        JsonTensorDataProvider(result,contract).requireSourceDiagnosticPartitions(contract)
        return result
    }
}
