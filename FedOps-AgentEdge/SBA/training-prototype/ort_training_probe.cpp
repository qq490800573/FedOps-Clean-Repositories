// Diagnostic only: not registered as an Android full-model-training provider.
#include <onnxruntime_c_api.h>
#include <onnxruntime_training_c_api.h>
#include <nlohmann/json.hpp>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <limits>
#include <map>
#include <memory>
#include <set>
#include <vector>
using json = nlohmann::json;
namespace fs = std::filesystem;
static const OrtApi* api;
static const OrtTrainingApi* training;
static void check(OrtStatus* status) {
    if (!status) return;
    std::string message = api->GetErrorMessage(status); api->ReleaseStatus(status);
    throw std::runtime_error(message);
}
static void need(bool value, const char* message) { if (!value) throw std::runtime_error(message); }
struct Value {
    OrtValue* ptr = nullptr;
    ~Value() { if(ptr) api->ReleaseValue(ptr); }
};
struct State {
    OrtEnv* env = nullptr; OrtSessionOptions* options = nullptr;
    OrtCheckpointState* checkpoint = nullptr; OrtTrainingSession* session = nullptr;
    ~State() {
        if(session) training->ReleaseTrainingSession(session);
        if(checkpoint) training->ReleaseCheckpointState(checkpoint);
        if(options) api->ReleaseSessionOptions(options);
        if(env) api->ReleaseEnv(env);
    }
};
struct Buffer {
    std::vector<int64_t> shape;
    std::vector<float> floats;
    std::vector<int64_t> integers;
    ONNXTensorElementDataType type;
    size_t count = 1;
};
static Buffer read(const json& spec) {
    Buffer b; b.shape = spec.at("shape").get<std::vector<int64_t>>();
    for(auto dim : b.shape) {
        need(dim > 0 && b.count <= std::numeric_limits<size_t>::max() / static_cast<size_t>(dim), "Invalid/overflowing tensor shape");
        b.count *= dim;
    }
    const auto dtype = spec.at("dtype").get<std::string>();
    need(dtype == "float32" || dtype == "int64", "Unsupported tensor dtype");
    size_t width = dtype == "float32" ? sizeof(float) : sizeof(int64_t);
    need(b.count <= (512U * 1024U * 1024U) / width, "Tensor exceeds diagnostic memory limit");
    const fs::path path = spec.at("file").get<std::string>();
    need(fs::file_size(path) == b.count * width, "Tensor file byte count mismatch");
    std::ifstream stream(path, std::ios::binary); need(stream.good(), "Cannot open tensor file");
    if(dtype == "float32") {
        b.type = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT; b.floats.resize(b.count);
        stream.read(reinterpret_cast<char*>(b.floats.data()), b.count * width);
        for(auto x : b.floats) need(std::isfinite(x), "Nonfinite global/input tensor");
    } else {
        b.type = ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64; b.integers.resize(b.count);
        stream.read(reinterpret_cast<char*>(b.integers.data()), b.count * width);
    }
    need(stream.good(), "Truncated tensor file"); return b;
}
static void tensor(Buffer& buffer, OrtValue** value) {
    OrtAllocator* allocator = nullptr; check(api->GetAllocatorWithDefaultOptions(&allocator));
    check(api->CreateTensorAsOrtValue(allocator, buffer.shape.data(), buffer.shape.size(), buffer.type, value));
    void* data = nullptr; check(api->GetTensorMutableData(*value, &data));
    if(buffer.type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) std::copy(buffer.floats.begin(), buffer.floats.end(), static_cast<float*>(data));
    else std::copy(buffer.integers.begin(), buffer.integers.end(), static_cast<int64_t*>(data));
}
static void shape(const OrtTensorTypeAndShapeInfo* info, const Buffer& expected) {
    ONNXTensorElementDataType dtype; size_t rank = 0;
    check(api->GetTensorElementType(info, &dtype)); check(api->GetDimensionsCount(info, &rank));
    std::vector<int64_t> dimensions(rank); check(api->GetDimensions(info, dimensions.data(), rank));
    need(dtype == expected.type && dimensions == expected.shape, "Parameter dtype/shape mismatch");
}
int main(int argc, char** argv) {
    try {
        need(argc == 3, "Usage: fedops_ort_training_probe config.json NEW_OUTPUT_DIRECTORY");
        api = OrtGetApiBase()->GetApi(ORT_API_VERSION); need(api != nullptr, "ORT C API unavailable");
        training = api->GetTrainingApi(ORT_API_VERSION); need(training != nullptr, "ORT Training API unavailable");
        std::ifstream source(argv[1]); need(source.good(), "Cannot read probe configuration"); json config; source >> config;
        need(config.at("optimizerStatePolicy") == "reset-each-fit", "Prototype requires reset-each-fit optimizer state policy");
        const auto& parameterScope = config.at("parameterScope");
        need(parameterScope.is_object() && parameterScope.size() == 2 && parameterScope.at("mode") == "full-model", "Full-model parameter scope required");
        const auto orderedTrainableNames = parameterScope.at("trainableParameters").get<std::vector<std::string>>();
        need(!orderedTrainableNames.empty(), "Empty trainable parameter scope");
        fs::path output(argv[2]); need(fs::create_directory(output), "Output directory must be new");
        State state;
        check(api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "fedops-training-probe", &state.env));
        check(api->CreateSessionOptions(&state.options)); check(api->SetIntraOpNumThreads(state.options, 1));
        check(training->LoadCheckpoint(config.at("checkpoint").get<std::string>().c_str(), &state.checkpoint));
        const auto reset = (output / "reset-checkpoint").string();
        check(training->SaveCheckpoint(state.checkpoint, reset.c_str(), false));
        training->ReleaseCheckpointState(state.checkpoint); state.checkpoint = nullptr;
        check(training->LoadCheckpoint(reset.c_str(), &state.checkpoint));
        const auto train = config.at("trainingModel").get<std::string>();
        const auto eval = config.at("evalModel").get<std::string>();
        const auto optimizer = config.at("optimizerModel").get<std::string>();
        check(training->CreateTrainingSession(state.env, state.options, state.checkpoint, train.c_str(), eval.c_str(), optimizer.c_str(), &state.session));
        std::vector<std::pair<std::string, Buffer>> parameters;
        std::set<std::string> parameterNames; size_t elements = 0;
        for(const auto& spec : config.at("parameters")) {
            const auto name = spec.at("name").get<std::string>();
            need(parameterNames.insert(name).second, "Duplicate parameter name");
            auto buffer = read(spec); need(buffer.type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, "Prototype requires float32 full parameters");
            OrtTensorTypeAndShapeInfo* info = nullptr;
            check(training->GetParameterTypeAndShape(state.checkpoint, name.c_str(), &info));
            std::unique_ptr<OrtTensorTypeAndShapeInfo, decltype(api->ReleaseTensorTypeAndShapeInfo)> guard(info, api->ReleaseTensorTypeAndShapeInfo);
            shape(info, buffer); need(elements <= std::numeric_limits<size_t>::max() - buffer.count, "Parameter size overflow");
            elements += buffer.count; parameters.emplace_back(name, std::move(buffer));
        }
        std::vector<std::string> importedNames;
        for(const auto& item : parameters) importedNames.push_back(item.first);
        need(importedNames == orderedTrainableNames, "Reviewed trainable parameter scope/order mismatch");
        size_t all = 0, trainable = 0;
        check(training->GetParametersSize(state.session, &all, false)); check(training->GetParametersSize(state.session, &trainable, true));
        need(!parameters.empty() && elements == all && trainable == all, "Incomplete global parameters or frozen parameters: full-model scope required");
        // Validate the entire supplied contract before the first update.
        for(auto& item : parameters) { Value value; tensor(item.second, &value.ptr); check(training->UpdateParameter(state.checkpoint, item.first.c_str(), value.ptr)); }
        const float learningRate = config.at("learningRate").get<float>();
        need(std::isfinite(learningRate) && learningRate > 0, "Invalid learning rate");
        check(training->SetLearningRate(state.session, learningRate));
        OrtAllocator* allocator = nullptr; check(api->GetAllocatorWithDefaultOptions(&allocator));
        size_t inputCount = 0, outputCount = 0;
        check(training->TrainingSessionGetTrainingModelInputCount(state.session, &inputCount));
        check(training->TrainingSessionGetTrainingModelOutputCount(state.session, &outputCount));
        std::map<std::string, Buffer> inputBuffers;
        for(const auto& spec : config.at("inputs")) need(inputBuffers.emplace(spec.at("name").get<std::string>(), read(spec)).second, "Duplicate model input");
        need(inputBuffers.size() == inputCount, "Training input count mismatch");
        std::vector<std::unique_ptr<Value>> owners;
        std::vector<const OrtValue*> inputs;
        for(size_t i = 0; i < inputCount; ++i) {
            char* name = nullptr; check(training->TrainingSessionGetTrainingModelInputName(state.session, i, allocator, &name));
            const std::string key(name); check(api->AllocatorFree(allocator, name));
            need(inputBuffers.count(key) == 1, "Training input name mismatch");
            auto value = std::make_unique<Value>(); tensor(inputBuffers.at(key), &value->ptr);
            inputs.push_back(value->ptr); owners.push_back(std::move(value));
        }
        std::vector<OrtValue*> outputs(outputCount, nullptr);
        struct Outputs { std::vector<OrtValue*>& values; ~Outputs(){ for(auto* value:values) if(value) api->ReleaseValue(value); } } outputGuard{outputs};
        check(training->LazyResetGrad(state.session));
        check(training->TrainStep(state.session, nullptr, inputs.size(), inputs.data(), outputs.size(), outputs.data()));
        const size_t lossIndex = config.at("lossOutputIndex").get<size_t>(); need(lossIndex < outputs.size(), "Invalid loss output index");
        OrtTensorTypeAndShapeInfo* lossInfo = nullptr; check(api->GetTensorTypeAndShape(outputs[lossIndex], &lossInfo));
        std::unique_ptr<OrtTensorTypeAndShapeInfo, decltype(api->ReleaseTensorTypeAndShapeInfo)> lossGuard(lossInfo, api->ReleaseTensorTypeAndShapeInfo);
        size_t lossCount = 0; ONNXTensorElementDataType lossType;
        check(api->GetTensorShapeElementCount(lossInfo, &lossCount)); check(api->GetTensorElementType(lossInfo, &lossType));
        need(lossCount == 1 && lossType == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, "Loss must be a float32 scalar");
        float* loss = nullptr; check(api->GetTensorMutableData(outputs[lossIndex], reinterpret_cast<void**>(&loss))); need(std::isfinite(*loss), "Nonfinite training loss");
        check(training->OptimizerStep(state.session, nullptr)); check(training->LazyResetGrad(state.session));
        json result = {{"loss", *loss}, {"parameterCount", parameters.size()}, {"elements", elements}, {"optimizerStatePolicy", "reset-each-fit"}, {"parameterScope", parameterScope}, {"parameters",json::array()}};
        bool changed = false;
        for(size_t i = 0; i < parameters.size(); ++i) {
            auto& item = parameters[i]; Value value;
            check(training->GetParameter(state.checkpoint, item.first.c_str(), allocator, &value.ptr));
            float* data = nullptr; check(api->GetTensorMutableData(value.ptr, reinterpret_cast<void**>(&data)));
            for(size_t j = 0; j < item.second.count; ++j) { need(std::isfinite(data[j]), "Nonfinite updated parameter"); changed |= data[j] != item.second.floats[j]; }
            const auto file = "parameter-" + std::to_string(i) + ".f32";
            std::ofstream stream(output / file, std::ios::binary); stream.write(reinterpret_cast<const char*>(data), item.second.count*sizeof(float)); need(stream.good(), "Cannot export full parameter tensor");
            result["parameters"].push_back({{"name",item.first},{"shape",item.second.shape},{"dtype","float32"},{"file",file}});
        }
        need(changed, "No parameter changed after optimizer step");
        check(training->SaveCheckpoint(state.checkpoint, (output / "updated-checkpoint").string().c_str(), false));
        std::ofstream report(output / "result.json"); report << result.dump(2); need(report.good(), "Cannot write probe result");
        std::cout << "NATIVE_FORWARD_BACKWARD_OPTIMIZER_PASS " << result.at("parameterCount") << " full parameters\n";
        return 0;
    } catch(const std::exception& error) { std::cerr << "TRAINING_PROBE_FAILED: " << error.what() << '\n'; return 1; }
}
