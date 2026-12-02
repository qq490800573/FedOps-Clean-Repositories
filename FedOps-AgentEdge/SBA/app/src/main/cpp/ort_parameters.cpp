#include <jni.h>
#include <dlfcn.h>
#include <cmath>
#include <stdexcept>
#include <string>
#include <vector>
#include "onnxruntime_training_c_api.h"

namespace {
struct Api {
  const OrtApi* ort;
  const OrtTrainingApi* training;
  Api() {
    void* library = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) throw std::runtime_error("ORT native library unavailable");
    auto entry = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(library, "OrtGetApiBase"));
    if (!entry) throw std::runtime_error("ORT API entry unavailable");
    const auto* base = entry();
    if (std::string(base->GetVersionString()) != "1.19.2") throw std::runtime_error("ORT bridge requires 1.19.2");
    ort = base->GetApi(ORT_API_VERSION);
    if (!ort || !(training = ort->GetTrainingApi(ORT_API_VERSION))) throw std::runtime_error("ORT training API unavailable");
  }
  void check(OrtStatus* status) const {
    if (!status) return;
    std::string message = ort->GetErrorMessage(status);
    ort->ReleaseStatus(status);
    throw std::runtime_error(message);
  }
};
Api& api() {static Api value; return value;}
void error(JNIEnv* env, const char* message) {
  if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
// JNI field lookup is pinned to the exact packaged 1.19.2 Java wrapper. Never accept caller-supplied pointers.
OrtCheckpointState* checkpoint(JNIEnv* env, jobject session) {
  if (!session) throw std::runtime_error("ORT session is null");
  jclass cls = env->GetObjectClass(session);
  jfieldID closed = env->GetFieldID(cls, "closed", "Z");
  if (!closed || env->ExceptionCheck()) throw std::runtime_error("ORT wrapper ABI mismatch");
  if (env->GetBooleanField(session, closed)) throw std::runtime_error("ORT session closed");
  jfieldID field = env->GetFieldID(cls, "checkpoint", "Lai/onnxruntime/OrtTrainingSession$OrtCheckpointState;");
  if (!field || env->ExceptionCheck()) throw std::runtime_error("ORT checkpoint wrapper ABI mismatch");
  jobject state = env->GetObjectField(session, field);
  if (!state) throw std::runtime_error("ORT checkpoint unavailable");
  jfieldID handle = env->GetFieldID(env->GetObjectClass(state), "nativeHandle", "J");
  if (!handle || env->ExceptionCheck()) throw std::runtime_error("ORT checkpoint handle ABI mismatch");
  auto ptr = reinterpret_cast<OrtCheckpointState*>(env->GetLongField(state, handle));
  if (!ptr) throw std::runtime_error("ORT checkpoint released");
  return ptr;
}
std::string name(JNIEnv* env, jstring text) {
  if (!text) throw std::runtime_error("Parameter name is null");
  const char* chars = env->GetStringUTFChars(text, nullptr);
  if (!chars) throw std::runtime_error("Parameter name unavailable");
  std::string result(chars); env->ReleaseStringUTFChars(text, chars);
  if (result.empty()) throw std::runtime_error("Parameter name is empty");
  return result;
}
struct Shape {
  std::vector<int64_t> dimensions;
  size_t count = 0;
  Shape(OrtCheckpointState* state, const char* parameter, const std::vector<int64_t>& expected) {
    auto& a = api(); OrtTensorTypeAndShapeInfo* info = nullptr;
    a.check(a.training->GetParameterTypeAndShape(state, parameter, &info));
    try {
      ONNXTensorElementDataType dtype; size_t rank;
      a.check(a.ort->GetTensorElementType(info, &dtype));
      a.check(a.ort->GetDimensionsCount(info, &rank));
      dimensions.resize(rank);
      a.check(a.ort->GetDimensions(info, dimensions.data(), rank));
      a.check(a.ort->GetTensorShapeElementCount(info, &count));
      if (dtype != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || dimensions != expected || count > 10000000)
        throw std::runtime_error("ORT named parameter shape/dtype mismatch");
    } catch (...) {a.ort->ReleaseTensorTypeAndShapeInfo(info); throw;}
    a.ort->ReleaseTensorTypeAndShapeInfo(info);
  }
};
std::vector<int64_t> shape(JNIEnv* env, jlongArray array) {
  if (!array) throw std::runtime_error("Parameter shape missing");
  jsize count = env->GetArrayLength(array);
  if (count < 1 || count > 8) throw std::runtime_error("Parameter rank invalid");
  std::vector<jlong> raw(count); env->GetLongArrayRegion(array, 0, count, raw.data());
  std::vector<int64_t> result(raw.begin(), raw.end());
  for (auto d : result) if (d < 1) throw std::runtime_error("Parameter dimension invalid");
  return result;
}
}
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_llamacppondevice_engine_OrtNamedParameters_read(JNIEnv* env, jobject, jobject session, jstring parameter, jlongArray expected) {
  try {
    auto& a = api(); auto* state = checkpoint(env, session); auto n = name(env, parameter);
    Shape spec(state, n.c_str(), shape(env, expected));
    OrtAllocator* allocator = nullptr; a.check(a.ort->GetAllocatorWithDefaultOptions(&allocator));
    OrtValue* value = nullptr; a.check(a.training->GetParameter(state, n.c_str(), allocator, &value));
    try {
      float* data = nullptr; a.check(a.ort->GetTensorMutableData(value, reinterpret_cast<void**>(&data)));
      for (size_t i = 0; i < spec.count; ++i) if (!std::isfinite(data[i])) throw std::runtime_error("Nonfinite ORT parameter");
      jfloatArray result = env->NewFloatArray(static_cast<jsize>(spec.count));
      if (result) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(spec.count), data);
      a.ort->ReleaseValue(value); return result;
    } catch (...) {a.ort->ReleaseValue(value); throw;}
  } catch (const std::exception& e) {error(env, e.what()); return nullptr;}
}
extern "C" JNIEXPORT void JNICALL
Java_com_example_llamacppondevice_engine_OrtNamedParameters_write(JNIEnv* env, jobject, jobject session, jstring parameter, jlongArray expected, jfloatArray input) {
  try {
    auto& a = api(); auto* state = checkpoint(env, session); auto n = name(env, parameter);
    Shape spec(state, n.c_str(), shape(env, expected));
    if (!input || static_cast<size_t>(env->GetArrayLength(input)) != spec.count) throw std::runtime_error("Parameter length mismatch");
    OrtAllocator* allocator = nullptr; a.check(a.ort->GetAllocatorWithDefaultOptions(&allocator));
    OrtValue* value = nullptr;
    a.check(a.ort->CreateTensorAsOrtValue(allocator, spec.dimensions.data(), spec.dimensions.size(), ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &value));
    try {
      float* data = nullptr; a.check(a.ort->GetTensorMutableData(value, reinterpret_cast<void**>(&data)));
      env->GetFloatArrayRegion(input, 0, static_cast<jsize>(spec.count), data);
      if (env->ExceptionCheck()) throw std::runtime_error("Parameter array read failed");
      for (size_t i = 0; i < spec.count; ++i) if (!std::isfinite(data[i])) throw std::runtime_error("Nonfinite incoming parameter");
      a.check(a.training->UpdateParameter(state, n.c_str(), value));
    } catch (...) {a.ort->ReleaseValue(value); throw;}
    a.ort->ReleaseValue(value);
  } catch (const std::exception& e) {error(env, e.what());}
}
