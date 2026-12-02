package com.example.llamacppondevice.federated.device
import com.example.llamacppondevice.federated.fedops.*
import com.example.llamacppondevice.federated.flower.*
import com.example.llamacppondevice.federated.runtime.*
import com.example.llamacppondevice.federated.web.*
import com.example.llamacppondevice.flwr.ClientMessage
import org.junit.Assert.*
import org.junit.Test

class MeasuredFlowerResponseTest {
 private val parameters=FlowerParameters(listOf(FlowerTensor("weight",intArrayOf(2),floatArrayOf(.1f,.2f))))
 private fun manager():FedOpsClientManager {
  val runtime=object:FederatedTrainingRuntime {
   override val parameterLayout=listOf(FlowerTensorLayout("weight",intArrayOf(2)))
   override fun validate(parameters:FlowerParameters) {}
   override suspend fun fit(parameters:FlowerParameters,config:FitConfig):FitExecutionResult=error("No training in protocol test")
   override suspend fun evaluate(parameters:FlowerParameters):EvaluateExecutionResult=error("No evaluation in protocol test")
  }
  val api=FedOpsWebApiClient(FedOpsServerProfile.MAIN,true)
  return FedOpsClientManager("isolated",FedOpsHttpClient({"isolated"},{"release"},api),runtime)
 }
 private fun response(name:String,value:Any):ClientMessage {
  val method=FedOpsClientManager::class.java.getDeclaredMethod(name,value.javaClass,MainRunProtocol::class.java)
  method.isAccessible=true
  return method.invoke(manager(),value,null) as ClientMessage
 }
 @Test fun productionBuildersPreserveMeasuredRegressionAndClassificationResults() {
  for(additional in listOf(emptyMap<String,Double>(),mapOf("mae" to .25,"rmse" to .5))) {
   val fit=response("buildFitResponse",FitExecutionResult(parameters,7,.4f,.75f,additionalMetrics=additional))
   val eval=response("buildEvaluateResponse",EvaluateExecutionResult(7,.4f,.75f,additionalMetrics=additional))
   val a=ClientMessage.parseFrom(fit.toByteArray()).fitRes
   val b=ClientMessage.parseFrom(eval.toByteArray()).evaluateRes
   assertEquals(7L,a.numExamples);assertEquals(7L,b.numExamples);assertEquals(.4f,b.loss)
   assertEquals(.75,a.metricsMap.getValue("accuracy").double,0.0)
   additional.forEach{(k,v)->assertEquals(v,a.metricsMap.getValue(k).double,0.0);assertEquals(v,b.metricsMap.getValue(k).double,0.0)}
   val decoded=FlowerParameterCodec.fromProto(a.parameters,listOf(FlowerTensorLayout("weight",intArrayOf(2))))
   assertArrayEquals(parameters.tensors.single().values,decoded.tensors.single().values,0f)
  }
 }
 @Test fun invalidMeasuredResultCannotBecomeSuccessfulResponse() {
  for(value in listOf(FitExecutionResult(parameters,0,.1f,null),FitExecutionResult(parameters,1,Float.NaN,null),EvaluateExecutionResult(0,.1f,null),EvaluateExecutionResult(1,Float.POSITIVE_INFINITY,null))) {
   val method=if(value is FitExecutionResult) "buildFitResponse" else "buildEvaluateResponse"
   val failure=runCatching{response(method,value)}.exceptionOrNull()
   assertTrue(failure is java.lang.reflect.InvocationTargetException)
   assertTrue(failure!!.cause is IllegalArgumentException)
  }
 }
}
