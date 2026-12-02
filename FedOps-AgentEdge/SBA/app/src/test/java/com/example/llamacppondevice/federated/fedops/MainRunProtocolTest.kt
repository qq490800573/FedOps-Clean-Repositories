package com.example.llamacppondevice.federated.fedops
import com.example.llamacppondevice.flwr.Scalar
import com.example.llamacppondevice.federated.flower.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class MainRunProtocolTest {
    private fun scope()=JSONObject("""{"runId":"run-a","sourceReleaseId":"source-r2","campaignKey":"key-a","baseModelVersionId":"base-a","targetModelVersionId":"target-a","requiredRounds":2}""")
    private val layout=listOf(FlowerTensorLayout("projection.weight",intArrayOf(2)))
    private val parameters=FlowerParameters(listOf(FlowerTensor("projection.weight",intArrayOf(2),floatArrayOf(1f,2f))))
    private fun session()=MainRunProtocol(scope(),"test-token-000000000000000000000000","/fedops/api/task-releases/python-discovery/"+"a".repeat(64)){}.also{it.expiresAt=System.currentTimeMillis()/1000+100}
    private fun config(s:MainRunProtocol)=s.response(parameters,layout)+mapOf("fedops_campaign_key" to Scalar.newBuilder().setString("key-a").build(),"fedops_round" to Scalar.newBuilder().setSint64(1).build())
    @Test fun roundTripAndReplayRejection(){val s=session();val c=config(s);s.validate(c,parameters,layout,true);s.completedFit();assertEquals(1,s.response(parameters,layout)["fedops_round"]!!.sint64.toInt());s.validate(c,parameters,layout,false);try{s.validate(c,parameters,layout,true);fail("Replay accepted")}catch(expected:IllegalArgumentException){}}
    @Test fun changedSourceOrBytesRejectedBeforeTraining(){
        for(change in listOf("source","parameters")){
            val s=session();var c=config(s)
            val values=if(change=="parameters") FlowerParameters(listOf(FlowerTensor("projection.weight",intArrayOf(2),floatArrayOf(2f,1f)))) else parameters
            if(change=="source")c=c+mapOf("fedops_source_release_id" to Scalar.newBuilder().setString("source-r1").build())
            try{s.validate(c,values,layout,true);fail("Mismatched Source/payload accepted")}catch(expected:IllegalArgumentException){}
        }
    }
    @Test fun expiredSessionCannotAdmit(){val s=session();val c=config(s);s.expiresAt=0;try{s.admission(c);fail("Expired session accepted")}catch(expected:IllegalArgumentException){}}
    @Test fun twoIndependentContractsCompleteMultipleRoundsWithoutReplay() {
        for (width in listOf(2, 5)) {
            var active=true
            val descriptor=listOf(FlowerTensorLayout("task_${width}.weight",intArrayOf(width)))
            var global=FlowerParameters(listOf(FlowerTensor(descriptor.single().name,intArrayOf(width),FloatArray(width){1f})))
            val run=MainRunProtocol(scope(),"fixture-only-participation-token","fixture") { check(active) { "Session revoked" } }
            run.expiresAt=System.currentTimeMillis()/1000+100
            for(round in 1..2) {
                val incoming=run.response(global,descriptor)+mapOf(
                    "fedops_campaign_key" to Scalar.newBuilder().setString("key-a").build(),
                    "fedops_round" to Scalar.newBuilder().setSint64(round.toLong()).build())
                run.validate(incoming,global,descriptor,true)
                // Simulated client updates and weighted FedAvg, never native ORT evidence.
                val android=global.tensors.single().values.map{it+1f}
                val python=global.tensors.single().values.map{it+3f}
                global=FlowerParameters(listOf(FlowerTensor(descriptor.single().name,intArrayOf(width),
                    FloatArray(width){(android[it]*2+python[it])/3f})))
                run.completedFit()
                assertEquals(round.toLong(),run.response(global,descriptor)["fedops_round"]!!.sint64)
                assertThrows(IllegalArgumentException::class.java){run.validate(incoming,global,descriptor,true)}
                assertThrows(IllegalArgumentException::class.java){run.completedFit()}
            }
            active=false
            assertThrows(IllegalStateException::class.java){run.response(global,descriptor)}
        }
    }
    @Test fun mixedClientsMustShareOrderedTensorContract() {
        val s=session();val incoming=config(s)
        val foreign=listOf(FlowerTensorLayout("different_task.weight",intArrayOf(2)))
        assertThrows(IllegalArgumentException::class.java){s.validate(incoming,parameters,foreign,true)}
        val changed=incoming+mapOf("fedops_target_model_id" to Scalar.newBuilder().setString("other-model").build())
        assertThrows(IllegalArgumentException::class.java){s.validate(changed,parameters,layout,true)}
    }

    @Test fun inflightDuplicateFailedRoundAndOversizedRoundAreRejected() {
        val run=session();val incoming=config(run)
        run.validate(incoming,parameters,layout,true)
        assertThrows(IllegalArgumentException::class.java){run.validate(incoming,parameters,layout,true)}
        run.failedFit()
        assertThrows(IllegalArgumentException::class.java){run.validate(incoming,parameters,layout,true)}
        assertThrows(IllegalArgumentException::class.java){run.completedFit()}
        val fresh=session()
        val overflow=config(fresh)+mapOf("fedops_round" to Scalar.newBuilder().setSint64(4294967297L).build())
        assertThrows(IllegalArgumentException::class.java){fresh.validate(overflow,parameters,layout,true)}
    }
    @Test fun revocationAfterLocalFitCannotCompleteRound() {
        var allowed=true
        val run=MainRunProtocol(scope(),"test-only","fixture"){check(allowed)}.also{it.expiresAt=System.currentTimeMillis()/1000+100}
        val incoming=config(run);run.validate(incoming,parameters,layout,true);allowed=false
        assertThrows(IllegalStateException::class.java){run.completedFit()}
    }

    @Test fun failedRoundCannotExportAResponseAndMixedNamesCannotBeRelabelled() {
        val failed=session();failed.failedFit()
        assertThrows(IllegalArgumentException::class.java){failed.response(parameters,layout)}
        val run=session();val incoming=config(run)
        val relabelled=FlowerParameters(listOf(FlowerTensor("foreign.weight",intArrayOf(2),floatArrayOf(1f,2f))))
        assertThrows(IllegalArgumentException::class.java){run.validate(incoming,relabelled,layout,true)}
        assertThrows(IllegalArgumentException::class.java){run.response(relabelled,layout)}
    }

}
