package com.example.llamacppondevice.engine
import com.example.llamacppondevice.federated.runtime.FitConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class GenericFitMetrics(val numExamples:Int,val examplesProcessed:Int,val batches:Int,val loss:Float)
/** Shared by the native ORT backend and JVM contract tests; backend step still owns gradients/optimizer. */
internal suspend fun runGenericFitBatches(data:GenericTensorDataProvider,config:FitConfig,meanOfBatchMeans:Boolean,
 checkExecution:suspend()->Unit,step:(List<GenericTensorSample>)->Float):GenericFitMetrics {
 require(config.localEpochs in 1..100 && config.batchSize in 1..1024 && config.learningRate.isFinite() && config.learningRate>0)
 val count=data.samples("train").size;require(count>0){"MISSING_LOCAL_SAMPLES"}
 var seen=0;var batches=0;var loss=0.0
 repeat(config.localEpochs){
  val epoch=data.trainingEpoch();require(epoch.size==count){"TRAINING_SAMPLE_COUNT_CHANGED"}
  for(batch in epoch.asSequence().chunked(config.batchSize)){
   currentCoroutineContext().ensureActive();checkExecution()
   val value=step(batch);require(value.isFinite()){ "RUNTIME_LOSS_NONFINITE" }
   loss+=if(meanOfBatchMeans)value.toDouble() else value.toDouble()*batch.size
   seen+=batch.size;batches++
  }
 }
 currentCoroutineContext().ensureActive();checkExecution()
 val average=(loss/(if(meanOfBatchMeans)batches else seen)).toFloat();require(average.isFinite())
 return GenericFitMetrics(count,seen,batches,average)
}
