package com.example.llamacppondevice.federated.flower
import com.example.llamacppondevice.flwr.Parameters
import com.google.protobuf.ByteString
import org.junit.Assert.*
import org.junit.Test
class FlowerParameterCodecBoundaryTest {
 private fun parameters()=FlowerParameters(listOf(FlowerTensor("weight",intArrayOf(2),floatArrayOf(1f,2f))))
 @Test fun unsupportedTypesAndNonfiniteValuesCannotReachTrainingOrAggregation() {
  val proto=FlowerParameterCodec.toProto(parameters())
  assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.fromProto(proto.toBuilder().setTensorType("pickle").build(),listOf(FlowerTensorLayout("weight",intArrayOf(2))))}
  val bad=parameters();bad.tensors[0].values[0]=Float.NaN
  assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.toProto(bad)}
  val bytes=proto.getTensors(0).toByteArray();val i=bytes.size-4
  bytes[i]=0;bytes[i+1]=0;bytes[i+2]=(-64).toByte();bytes[i+3]=127
  val corrupt=proto.toBuilder().setTensors(0,ByteString.copyFrom(bytes)).build()
  assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.fromProto(corrupt,listOf(FlowerTensorLayout("weight",intArrayOf(2))))}
 }
 @Test fun overflowingOrNegativeShapesFailBeforeAllocation() {
  for(shape in listOf(intArrayOf(-1),intArrayOf(65536,65536),intArrayOf(Int.MAX_VALUE,2)))
   assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.toProto(FlowerParameters(listOf(FlowerTensor("weight",shape,floatArrayOf()))))}
 }
 @Test fun fortranOrderCannotBeHiddenByAnUnrelatedFalseField() {
  val header="{'descr': '<f4', 'fortran_order': True, 'unused': False, 'shape': (2,), }\n".toByteArray()
  val bytes=byteArrayOf(0x93.toByte(),78,85,77,80,89,1,0,header.size.toByte(),0)+header+ByteArray(8)
  val proto=Parameters.newBuilder().setTensorType("numpy.ndarray").addTensors(ByteString.copyFrom(bytes)).build()
  assertThrows(IllegalArgumentException::class.java){FlowerParameterCodec.fromProto(proto,listOf(FlowerTensorLayout("weight",intArrayOf(2))))}
 }
}
