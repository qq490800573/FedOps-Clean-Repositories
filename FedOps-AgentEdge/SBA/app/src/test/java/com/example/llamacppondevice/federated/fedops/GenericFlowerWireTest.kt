package com.example.llamacppondevice.federated.fedops

import com.example.llamacppondevice.engine.JsonTensorDataProvider
import com.example.llamacppondevice.engine.runGenericFitBatches
import com.example.llamacppondevice.federated.runtime.FitConfig
import kotlinx.coroutines.runBlocking
import com.example.llamacppondevice.federated.flower.*
import com.example.llamacppondevice.flwr.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test

/** Real protobuf/NumPy codec over two descriptors and simulated updates, never native ORT evidence. */
class GenericFlowerWireTest {
 @Test fun twoTaskDescriptorsExchangeFitInsAndFitResThroughTheSameCodec()=runBlocking {
  for(shape in listOf(listOf(3),listOf(1,2,2))) {
   val width=shape.fold(1){a,b->a*b};val names=listOf("dense.weight","dense.bias")
   val layout=listOf(FlowerTensorLayout(names[0],intArrayOf(2,width)),FlowerTensorLayout(names[1],intArrayOf(2)))
   val declaration=JSONObject().put("model",JSONObject().put("input",JSONObject().put("shape",JSONArray(shape))))
    .put("data",JSONObject().put("input",JSONObject().put("shape",JSONArray(shape)).put("dtype","float32"))
      .put("target",JSONObject().put("classes",JSONArray(listOf("a","b")))).put("preprocessing",JSONArray()))
   val sample=JSONObject().put("values",JSONArray(List(width){it.toFloat()})).put("target",1)
   val dataset=JSONObject().put("schemaVersion","1.0.0").put("dtype","float32").put("shape",JSONArray(shape))
    .put("samples",JSONArray().put(sample).put(sample).put(sample)).put("trainIndices",JSONArray(listOf(0,1))).put("evalIndices",JSONArray(listOf(2)))
   val provider=JsonTensorDataProvider(dataset.toString(),declaration)
   var global=FlowerParameters(layout.map{FlowerTensor(it.name,it.shape,FloatArray(it.shape.fold(1){a,b->a*b}))})
   for(round in 1..2) {
    val ins=ServerMessage.newBuilder().setFitIns(ServerMessage.FitIns.newBuilder()
      .setParameters(FlowerParameterCodec.toProto(global)).putConfig("local_epochs",Scalar.newBuilder().setSint64(2).build())).build()
    val decoded=FlowerParameterCodec.fromProto(ServerMessage.parseFrom(ins.toByteArray()).fitIns.parameters,layout)
    val updated=FlowerParameters(decoded.tensors.map{FlowerTensor(it.name,it.shape,it.values.copyOf())})
    val fit=runGenericFitBatches(provider,FitConfig(2,1),false,{}){batch->
     // Backend updates are synthetic; the loop, provider, sample accounting and wire codec are real.
     updated.tensors.forEach{tensor->tensor.values.indices.forEach{i->tensor.values[i]+=round}}
     1f
    }
    val res=ClientMessage.newBuilder().setFitRes(ClientMessage.FitRes.newBuilder().setStatus(Status.newBuilder().setCode(Code.OK))
      .setParameters(FlowerParameterCodec.toProto(updated)).setNumExamples(fit.numExamples.toLong())).build()
    val result=ClientMessage.parseFrom(res.toByteArray()).fitRes
    assertEquals(2L,result.numExamples)
    global=FlowerParameterCodec.fromProto(result.parameters,layout)
    assertTrue(global.tensors.all{it.values.all{v->v.isFinite() && v>0}})
    val incompatible=listOf(FlowerTensorLayout(names[0],intArrayOf(2,width+1)),layout[1])
    assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.fromProto(result.parameters,incompatible)}
   }
  }
 }
}
