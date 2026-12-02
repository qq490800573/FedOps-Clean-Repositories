package com.example.llamacppondevice.engine

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object BoundedCheckpointFixture {
    private fun fixture(n: Int, bad: Float? = null, step: Long = 1L): ByteArray {
        val a=ByteBuffer.allocate(1024+2*(4+n*4)).order(ByteOrder.LITTLE_ENDIAN)
        fun i(p:Int,v:Int){a.putInt(p,v)}
        fun l(p:Int,v:Long){a.putLong(p,v)}
        fun table(p:Int,fields:List<Int>){val v=p-24;a.putShort(v,(4+2*fields.size).toShort());a.putShort(v+2,24.toShort());fields.forEachIndexed { j,f->a.putShort(v+4+2*j,f.toShort()) };i(p,24)}
        fun ref(p:Int,t:Int){i(p,t-p)}
        fun vec(p:Int,vararg v:Int){i(p,v.size);v.forEachIndexed {j,t->ref(p+4+j*4,t)}}
        fun str(p:Int,s:String){i(p,s.length);s.toByteArray().forEachIndexed {j,b->a.put(p+4+j,b)}}
        i(0,40);"ODTC".toByteArray().forEachIndexed {j,b->a.put(4+j,b)}
        table(40,listOf(4,0,8));i(44,2);ref(48,64);vec(64,112)
        table(112,listOf(0,4,0,12));l(116,step);ref(124,144);vec(144,192)
        table(192,listOf(4,8));ref(196,216);str(216,"w");ref(200,232);vec(232,288,384)
        val one=1024;val two=one+4+n*4
        fun moment(p:Int,name:String,data:Int,value:Float){table(p,listOf(4,0,8,12,16,0,0));ref(p+4,p+32);str(p+32,name);ref(p+8,p+48);i(p+48,1);l(p+52,n.toLong());i(p+12,1);ref(p+16,data);i(data,n*4);repeat(n){j->a.putFloat(data+4+j*4,if(j==n-1 && bad!=null && name=="momentum1") bad else value)}}
        moment(288,"momentum0",one,0.1f);moment(384,"momentum1",two,0.001f)
        return a.array()
    }
    private fun <T> withBytes(bytes:ByteArray, action:(File)->T):T {val f=File.createTempFile("fedops-parity-", ".bin");try{f.writeBytes(bytes);return action(f)}finally{f.delete()}}
    private fun checkRejected(action:()->Unit){try{action()}catch(e:IllegalArgumentException){return};error("unsafe evidence accepted")}
    fun fresh(){withBytes(fixture(1,step=0L)){CheckpointOptimizerParity.withFile(it){p->p.requireFresh()}};checkRejected{withBytes(fixture(1)){CheckpointOptimizerParity.withFile(it){p->p.requireFresh()}}}}
    private fun parity(n:Int,bad:Float?=null, truncate:Boolean=false){
        val expected=(1.0*(1.0-0.001*0.0001)-0.001*(0.1f.toDouble()/(1.0-0.9))/(kotlin.math.sqrt(0.001f.toDouble()/(1.0-0.999))+1e-8)).toFloat()
        val before=FlowerParameters(listOf(FlowerTensor("w",intArrayOf(n),FloatArray(n){1f})))
        val after=FlowerParameters(listOf(FlowerTensor("w",intArrayOf(n),FloatArray(n){expected})))
        val bytes=fixture(n,bad);withBytes(if(truncate)bytes.copyOf(bytes.size-4) else bytes){file->check(CheckpointOptimizerParity.withFile(file){it.verifyFirstAdamWStep(before,after)}<1e-6)}
    }
    fun acrossWindows(){parity(20000)}
    fun nonfinite(){checkRejected{parity(20000,Float.NaN)}}
    fun negative(){checkRejected{parity(20000,-1f)}}
    fun truncated(){checkRejected{parity(20000,truncate=true)}}
    fun budget(){val estimate=RuntimeVerificationBudget.check(128,3199106L,784L,176853352L);check(estimate<=176853352L*0.75);checkRejected{RuntimeVerificationBudget.check(128,3199106L,784L,32L*1024*1024)};checkRejected{RuntimeVerificationBudget.check(129,3199106L,784L,512L*1024*1024)}}
}

class BoundedCheckpointParityTest {
 @org.junit.Test fun freshState()=BoundedCheckpointFixture.fresh()
 @org.junit.Test fun acrossWindows()=BoundedCheckpointFixture.acrossWindows()
 @org.junit.Test fun nonfinite()=BoundedCheckpointFixture.nonfinite()
 @org.junit.Test fun negative()=BoundedCheckpointFixture.negative()
 @org.junit.Test fun truncated()=BoundedCheckpointFixture.truncated()
 @org.junit.Test fun resourceBudget()=BoundedCheckpointFixture.budget()
}
