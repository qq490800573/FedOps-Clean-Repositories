package com.example.llamacppondevice.engine
import org.junit.Assert.*
import org.junit.Test
class TorchCpuSamplerTest {
    @Test fun matchesTorch28Permutation(){
        assertEquals(listOf(2,6,1,8,4,5,0,9,3,7),TorchCpuSampler(42).permutation(10))
        assertEquals(listOf(0,3,2,4,1,5),TorchCpuSampler(42).permutation(6))
        assertEquals(listOf(42,96,62,98,46,95,60,24,78,16,68,70),TorchCpuSampler(42).permutation(100).take(12))
    }
    @Test fun matchesSharedSplitAndConsecutiveDataLoaderEpochs(){
        val generator=TorchCpuSampler(42);val split=generator.permutation(10).take(6)
        assertEquals(listOf(4,6,2,8,1,5),generator.shuffledEpoch(6).map { split[it] })
        assertEquals(listOf(5,2,8,6,1,4),generator.shuffledEpoch(6).map { split[it] })
    }
    @Test fun seedIsNotHardcoded(){assertNotEquals(TorchCpuSampler(42).permutation(100),TorchCpuSampler(43).permutation(100))}
}
