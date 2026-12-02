package com.example.llamacppondevice.federated.data
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile
/** Explicit image metadata, not Task/model-name dispatch. No guessed labels/resize/normalization. */
object ImageArchiveDataSource {
 fun supports(file:File)=ZipFile(file).use{it.getEntry("images.json")!=null}
 fun tensors(file:File,contract:JSONObject):String=ZipFile(file).use { zip ->
  require(zip.size()<=2048)
  val entry=checkNotNull(zip.getEntry("images.json"));require(entry.size in 1..1024*1024)
  val source=JSONObject(zip.getInputStream(entry).bufferedReader().use{it.readText()});require(source.getString("schemaVersion")=="1.0.0")
  com.fedops.data.RawTensorContractCapabilities.requireAutomaticSplit(contract)
  val data=contract.getJSONObject("data");val input=data.getJSONObject("input");require(input.getString("dtype")=="uint8"){"DATA_CONTRACT_MISMATCH: image adapter emits raw uint8"}
  val channels=source.getString("colorSpace");require(channels in setOf("RGB","GRAY"));val layout=source.getString("layout");require(layout in setOf("HW","HWC","CHW"))
  val axes=input.getJSONArray("axes").let{a->List(a.length()){a.getString(it)}}
  require(axes==when(layout){"HW"->listOf("height","width");"HWC"->listOf("height","width","channel");else->listOf("channel","height","width")}){"DATA_CONTRACT_MISMATCH: image axes"}
  val shape=input.getJSONArray("shape");val samples=source.getJSONArray("samples");require(samples.length() in 2..512)
  var valuesTotal=0L;val output=JSONArray()
  for(i in 0 until samples.length()) {
   val row=samples.getJSONObject(i);val name=row.getString("file");require(!name.startsWith('/') && name.split('/').none{it==".."})
   val image=checkNotNull(zip.getEntry(name));require(image.size in 1..8*1024*1024)
   val bytes=zip.getInputStream(image).use{it.readBytes()}
   val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
   require(bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=2000000)
   val c=if(channels=="RGB")3 else 1;require(layout!="HW" || c==1)
   val actual=when(layout){"HW"->listOf(bounds.outHeight,bounds.outWidth);"HWC"->listOf(bounds.outHeight,bounds.outWidth,c);else->listOf(c,bounds.outHeight,bounds.outWidth)}
   require(JSONArray(actual).toString()==shape.toString()){"DATA_CONTRACT_MISMATCH: image shape (no implicit resize)"}
   valuesTotal+=bounds.outWidth.toLong()*bounds.outHeight*c;require(valuesTotal<=2000000)
   val bitmap=checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size));val pixels=IntArray(bitmap.width*bitmap.height)
   try{bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)}finally{bitmap.recycle()}
   fun value(pixel:Int,channel:Int):Int {val r=pixel ushr 16 and 255;val g=pixel ushr 8 and 255;val b=pixel and 255;if(c==1)require(r==g && g==b){"DATA_CONTRACT_MISMATCH: grayscale conversion must be declared, not guessed"};return when(channel){0->r;1->g;else->b}}
   val values=JSONArray();if(layout=="CHW")for(channel in 0 until c)for(p in pixels)values.put(value(p,channel))else for(p in pixels)for(channel in 0 until c)values.put(value(p,channel))
   output.put(JSONObject().put("values",values).put("target",row.get("target")))
  }
  com.fedops.data.RawTensorContractCapabilities.requireAutomaticSplit(contract)
  JSONObject().put("schemaVersion","1.0.0").put("dtype","uint8").put("shape",shape).put("samples",output).put("provenance",JSONObject().put("origin","user-selected-images-not-device-health-observations")).toString()
 }
}
