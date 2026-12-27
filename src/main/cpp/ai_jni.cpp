#include <jni.h>

#include <exception>
#include <memory>
#include <string>

#include "diffusion/diffusion.hpp"
#include "diffusion/sana_llm.hpp"

using namespace MNN;
using namespace MNN::DIFFUSION;

namespace {
jboolean fail(JNIEnv* env, const char* message) {
    jclass exception = env->FindClass("java/lang/IllegalStateException");
    if (exception != nullptr) env->ThrowNew(exception, message);
    return JNI_FALSE;
}
}  // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_example_mycamera_LocalPhotoAi_generateNative(
        JNIEnv* env,
        jobject,
        jstring model_path,
        jstring input_path,
        jstring output_path,
        jstring prompt) {
    const char* model_path_chars = env->GetStringUTFChars(model_path, nullptr);
    const char* input_path_chars = env->GetStringUTFChars(input_path, nullptr);
    const char* output_path_chars = env->GetStringUTFChars(output_path, nullptr);
    const char* prompt_chars = env->GetStringUTFChars(prompt, nullptr);
    if (!model_path_chars || !input_path_chars || !output_path_chars || !prompt_chars) {
        if (model_path_chars) env->ReleaseStringUTFChars(model_path, model_path_chars);
        if (input_path_chars) env->ReleaseStringUTFChars(input_path, input_path_chars);
        if (output_path_chars) env->ReleaseStringUTFChars(output_path, output_path_chars);
        if (prompt_chars) env->ReleaseStringUTFChars(prompt, prompt_chars);
        return JNI_FALSE;
    }

    const std::string model(model_path_chars);
    const std::string input(input_path_chars);
    const std::string output(output_path_chars);
    const std::string instruction(prompt_chars);
    env->ReleaseStringUTFChars(model_path, model_path_chars);
    env->ReleaseStringUTFChars(input_path, input_path_chars);
    env->ReleaseStringUTFChars(output_path, output_path_chars);
    env->ReleaseStringUTFChars(prompt, prompt_chars);

    try {
        SanaLlm text_encoder(model + "/llm");
        VARP prompt_embeds = text_encoder.process(instruction, false);
        if (prompt_embeds.get() == nullptr) return fail(env, "Sana не смогла прочитать запрос");

        std::unique_ptr<Diffusion> diffusion(
                Diffusion::createDiffusion(model, SANA_DIFFUSION, MNN_FORWARD_OPENCL, 0));
        if (!diffusion) return fail(env, "Не удалось создать движок Sana");
        if (!diffusion->load()) return fail(env, "Не удалось загрузить модель Sana");

        const bool generated = diffusion->run(
                prompt_embeds,
                "img2img",
                input,
                output,
                512,
                512,
                8,
                42,
                false,
                4.5f,
                nullptr);
        prompt_embeds = nullptr;
        return generated ? JNI_TRUE : fail(env, "Sana не смогла создать изображение");
    } catch (const std::exception& error) {
        return fail(env, error.what());
    } catch (...) {
        return fail(env, "Неизвестная ошибка локальной генерации");
    }
}
