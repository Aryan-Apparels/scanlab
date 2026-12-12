#include <jni.h>
#include <stdint.h>
#include <zbar.h>

static void fail(JNIEnv *env, const char *message)
{
    jclass exception = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (exception != NULL)
        (*env)->ThrowNew(env, exception, message);
}

JNIEXPORT jlong JNICALL Java_qr_lab_ZbarDecoder_createScanner(JNIEnv *env, jobject self)
{
    zbar_image_scanner_t *scanner = zbar_image_scanner_create();
    if (scanner == NULL) {
        fail(env, "Could not create the ZBar scanner");
        return 0;
    }
    if (zbar_image_scanner_set_config(scanner, ZBAR_NONE, ZBAR_CFG_ENABLE, 0) ||
        zbar_image_scanner_set_config(scanner, ZBAR_QRCODE, ZBAR_CFG_ENABLE, 1)) {
        zbar_image_scanner_destroy(scanner);
        fail(env, "Could not configure the ZBar QR scanner");
        return 0;
    }
    return (jlong)(intptr_t)scanner;
}

JNIEXPORT void JNICALL Java_qr_lab_ZbarDecoder_destroyScanner(JNIEnv *env, jobject self, jlong handle)
{
    zbar_image_scanner_destroy((zbar_image_scanner_t *)(intptr_t)handle);
}

JNIEXPORT jbyteArray JNICALL Java_qr_lab_ZbarDecoder_scan(
    JNIEnv *env, jobject self, jlong handle, jbyteArray luma, jint width, jint height)
{
    zbar_image_scanner_t *scanner = (zbar_image_scanner_t *)(intptr_t)handle;
    zbar_image_t *image = zbar_image_create();
    if (image == NULL) {
        fail(env, "Could not allocate a ZBar image");
        return NULL;
    }

    jsize length = (*env)->GetArrayLength(env, luma);
    jbyte *pixels = (*env)->GetByteArrayElements(env, luma, NULL);
    if (pixels == NULL) {
        zbar_image_destroy(image);
        return NULL;
    }
    zbar_image_set_format(image, zbar_fourcc('Y', '8', '0', '0'));
    zbar_image_set_size(image, width, height);
    zbar_image_set_data(image, pixels, length, NULL);
    int count = zbar_scan_image(scanner, image);
    zbar_image_set_data(image, NULL, 0, NULL);
    (*env)->ReleaseByteArrayElements(env, luma, pixels, JNI_ABORT);

    jbyteArray result = NULL;
    if (count < 0) {
        fail(env, "ZBar could not scan the luma frame");
    } else if (count > 0) {
        const zbar_symbol_t *symbol = zbar_image_first_symbol(image);
        for (; symbol != NULL; symbol = zbar_symbol_next(symbol)) {
            if (zbar_symbol_get_type(symbol) != ZBAR_QRCODE)
                continue;
            jsize size = zbar_symbol_get_data_length(symbol);
            result = (*env)->NewByteArray(env, size);
            if (result != NULL)
                (*env)->SetByteArrayRegion(env, result, 0, size,
                    (const jbyte *)zbar_symbol_get_data(symbol));
            break;
        }
    }
    zbar_image_destroy(image);
    return result;
}
