#include <jni.h>
#include <exception>
#include <string>
#include "ReadBarcode.h"

extern "C" JNIEXPORT jbyteArray JNICALL Java_qr_lab_ZxingDecoder_scan(
    JNIEnv* env, jobject, jbyteArray luma, jint width, jint height)
{
    jbyte* pixels = env->GetByteArrayElements(luma, nullptr);
    if (!pixels)
        return nullptr;
    std::string text;
    try {
        const auto options = ZXing::ReaderOptions().formats(ZXing::BarcodeFormat::QRCode);
        const auto codes = ZXing::ReadBarcodes(
            {reinterpret_cast<const uint8_t*>(pixels), width, height, ZXing::ImageFormat::Lum}, options);
        if (codes.empty()) {
            env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
            return nullptr;
        }
        text = codes.front().text();
    } catch (const std::exception& error) {
        env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
        if (jclass exception = env->FindClass("java/lang/IllegalStateException"))
            env->ThrowNew(exception, error.what());
        return nullptr;
    }
    env->ReleaseByteArrayElements(luma, pixels, JNI_ABORT);
    const auto size = static_cast<jsize>(text.size());
    jbyteArray result = env->NewByteArray(size);
    if (result)
        env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(text.data()));
    return result;
}
