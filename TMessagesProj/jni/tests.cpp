#include <jni.h>
#include <cstdint>
#include <vector>
#include <string>

extern "C" uint32_t notrusted_tls_hello_write(const uint8_t *domain, uint32_t domain_len, uint8_t *out_buf, uint32_t out_cap);

static const size_t kHelloBufferSize = 8192;

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_telegram_tgnet_ConnectionsManager_nativeTestGenerateClientHello(JNIEnv *env, jclass, jstring domain) {
    const char *chars = env->GetStringUTFChars(domain, nullptr);
    std::string domainStr(chars != nullptr ? chars : "");
    if (chars != nullptr) {
        env->ReleaseStringUTFChars(domain, chars);
    }

    std::vector<uint8_t> buffer(kHelloBufferSize, 0);
    uint32_t size = notrusted_tls_hello_write(
            reinterpret_cast<const uint8_t *>(domainStr.data()),
            static_cast<uint32_t>(domainStr.size()),
            buffer.data(),
            static_cast<uint32_t>(buffer.size()));

    jbyteArray result = env->NewByteArray(static_cast<jsize>(size));
    if (result == nullptr) {
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(size),
                            reinterpret_cast<const jbyte *>(buffer.data()));
    return result;
}