package com.example.llamacppondevice.engine

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GenericTensorDataProviderTest {
    private fun contract(shape:String, steps:String, inputShape:String=shape)=JSONObject("""{"model":{"input":{"shape":$shape}},"data":{"input":{"shape":$inputShape,"dtype":"float32"},"target":{"classes":["a","b","c"]},"preprocessing":$steps}}""")
    private fun dataset(shape:String)="""{"schemaVersion":"1.0.0","dtype":"float32","shape":$shape,"samples":[{"values":[0,2,4,6],"target":0},{"values":[2,4,6,8],"target":1},{"values":[4,6,8,10],"target":2}],"trainIndices":[0,1],"evalIndices":[2]}"""
    @Test fun sameProviderLoadsDifferentTensorLayoutsAndPreprocessing() {
        val a=JsonTensorDataProvider(dataset("[4]"),contract("[4]","[{\"op\":\"normalize\",\"scale\":2}]"))
        assertArrayEquals(floatArrayOf(0f,1f,2f,3f),a.samples("train")[0].values,0f)
        val b=JsonTensorDataProvider(dataset("[2,2]"),contract("[2,2]","[{\"op\":\"transpose\",\"axes\":[1,0]}]"))
        assertArrayEquals(floatArrayOf(0f,4f,2f,6f),b.samples("train")[0].values,0f)
        assertEquals(2,a.samples("train").size);assertEquals(1,b.samples("eval").size)
    }
    @Test fun unknownDtypeIsRejectedInsteadOfSilentlyCasting() {
        val c=contract("[4]","[]")
        c.getJSONObject("data").getJSONObject("input").put("dtype","float64")
        assertThrows(IllegalArgumentException::class.java) {
            JsonTensorDataProvider(dataset("[4]").replace("float32","float64"),c)
        }
    }
    @Test fun perSampleStandardizationIsDeclarative() {
        val p=JsonTensorDataProvider(dataset("[4]"),contract("[4]","[{\"op\":\"standardize\",\"mode\":\"per-sample\",\"epsilon\":0.000001}]"))
        assertEquals(0f,p.samples("train")[0].values.average().toFloat(),0.000001f)
    }
    @Test fun overlappingSplitAndFractionalLabelsFailClosed() {
        val c=contract("[4]","[]")
        for(raw in listOf(dataset("[4]").replace("\"evalIndices\":[2]","\"evalIndices\":[1]"),dataset("[4]").replace("\"target\":0","\"target\":0.5"))) {
            try {JsonTensorDataProvider(raw,c);fail("Invalid data accepted")}catch(expected:IllegalArgumentException) { }
        }
    }
    @Test fun fractionalShapeOrSplitIndexIsRejectedBeforeTraining() {
        val c=contract("[4]","[]")
        assertThrows(IllegalArgumentException::class.java) {
            JsonTensorDataProvider(dataset("[4]").replace("[0,1]","[0.5,1]"),c)
        }
        assertThrows(IllegalArgumentException::class.java) {
            JsonTensorDataProvider(dataset("[2.5,2]"),contract("[2.5,2]","[]"))
        }
    }

}
