package com.example.llamacppondevice.engine
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RegressionTensorDataProviderTest {
    private fun contract() = JSONObject("""{"schemaVersion":"1.2.0","scope":"pre-fl-compatibility","model":{"input":{"shape":[2]}},"data":{"input":{"shape":[2],"dtype":"float32"},"target":{"shape":[1],"dtype":"float32","semantic":"continuous","classes":[]},"preprocessing":[{"op":"identity"}],"batching":{"order":"sequential"}}}""")
    @Test fun continuousTargetsAreNotTruncatedToClassIndices() {
        val raw="""{"schemaVersion":"1.0.0","dtype":"float32","shape":[2],"samples":[{"values":[1,2],"target":[0.375]},{"values":[3,4],"target":[-1.625]}],"trainIndices":[0],"evalIndices":[1]}"""
        val source=JsonTensorDataProvider(raw,contract())
        assertArrayEquals(floatArrayOf(0.375f),source.samples("train").single().continuousTarget,0f)
        assertArrayEquals(floatArrayOf(-1.625f),source.samples("eval").single().continuousTarget,0f)
        try { JsonTensorDataProvider(raw.replace("[0.375]","[0.375,1.0]"),contract());fail("Wrong target shape accepted") } catch(expected:IllegalArgumentException){}
    }
}
