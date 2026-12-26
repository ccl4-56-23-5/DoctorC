#include <jni.h>
#include <sys/system_properties.h>

// Xiaomi publishes the retail name separately from the certification model.
JNIEXPORT jbyteArray JNICALL
Java_com_wirelessalien_zipxtract_lan_XiaomiMarketName_marketName(JNIEnv *env, jobject self) {
    (void)self;
    char value[PROP_VALUE_MAX];
    int size = __system_property_get("ro.product.marketname", value);
    if (size <= 0 || size >= PROP_VALUE_MAX) return NULL;
    jbyteArray bytes = (*env)->NewByteArray(env, size);
    if (bytes != NULL) (*env)->SetByteArrayRegion(env, bytes, 0, size, (const jbyte *)value);
    return bytes;
}
