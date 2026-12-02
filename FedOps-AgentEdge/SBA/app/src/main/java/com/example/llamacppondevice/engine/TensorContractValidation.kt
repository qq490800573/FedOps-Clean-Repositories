package com.example.llamacppondevice.engine
import org.json.JSONArray

/** Bound allocations before converting dimensions or multiplying them. Scalars have one element. */
internal fun checkedElementCount(shape:IntArray,limit:Int=16000000):Int {
 var count=1
 for(d in shape){require(d>0 && count<=limit/d){"TENSOR_SHAPE_INVALID_OR_TOO_LARGE"};count*=d}
 return count
}
internal fun checkedTensorShape(value:JSONArray):IntArray {
 val shape=IntArray(value.length()){i->val raw=value.get(i)
  require(raw is Int || raw is Long){"TENSOR_DIMENSION_MUST_BE_INTEGER"}
  val d=(raw as Number).toLong();require(d in 1..16000000);d.toInt()
 }
 checkedElementCount(shape);return shape
}
