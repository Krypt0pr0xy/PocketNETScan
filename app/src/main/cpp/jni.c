// JNI entry points for app.pocketnetscan.net.Native
#include <jni.h>
#include "icmp.h"

JNIEXPORT jintArray JNICALL
Java_app_pocketnetscan_net_Native_icmpProbe(JNIEnv *env, jclass cls, jint dst, jint ttl, jint payload, jboolean df,
                                           jint timeoutMs, jint seq, jlong netHandle, jboolean useNet) {
    (void)cls;
    struct icmp_result r;
    icmp_probe((uint32_t)dst, ttl, payload, df, timeoutMs, seq, (uint64_t)netHandle, useNet, &r);
    jint out[6] = { r.status, r.rtt_us, (jint)r.from, r.code, r.mtu, r.ttl };
    jintArray a = (*env)->NewIntArray(env, 6);
    if (a) (*env)->SetIntArrayRegion(env, a, 0, 6, out);
    return a;
}

JNIEXPORT jintArray JNICALL
Java_app_pocketnetscan_net_Native_icmpProbe6(JNIEnv *env, jclass cls, jbyteArray dst, jint scope, jint hops, jint payload, jboolean df,
                                            jint timeoutMs, jint seq, jlong netHandle, jboolean useNet) {
    (void)cls;
    uint8_t d[16];
    if ((*env)->GetArrayLength(env, dst) != 16) return NULL;
    (*env)->GetByteArrayRegion(env, dst, 0, 16, (jbyte *)d);
    struct icmp6_result r;
    icmp6_probe(d, (uint32_t)scope, hops, payload, df, timeoutMs, seq, (uint64_t)netHandle, useNet, &r);
    jint out[9] = { r.status, r.rtt_us, r.code, r.mtu, r.hops, 0, 0, 0, 0 };
    for (int i = 0; i < 4; i++)
        out[5 + i] = (jint)(((uint32_t)r.from[i * 4] << 24) | ((uint32_t)r.from[i * 4 + 1] << 16) | ((uint32_t)r.from[i * 4 + 2] << 8) | r.from[i * 4 + 3]);
    jintArray a = (*env)->NewIntArray(env, 9);
    if (a) (*env)->SetIntArrayRegion(env, a, 0, 9, out);
    return a;
}

JNIEXPORT jbyteArray JNICALL
Java_app_pocketnetscan_net_Native_icmpSweep6(JNIEnv *env, jclass cls, jbyteArray dst, jint scope, jint timeoutMs, jlong netHandle, jboolean useNet) {
    (void)cls;
    uint8_t d[16];
    if ((*env)->GetArrayLength(env, dst) != 16) return NULL;
    (*env)->GetByteArrayRegion(env, dst, 0, 16, (jbyte *)d);
    static const int MAX = 256;
    uint8_t out[256 * 20];
    int n = icmp6_sweep(d, (uint32_t)scope, timeoutMs, (uint64_t)netHandle, useNet, out, MAX);
    if (n < 0) n = 0;
    jbyteArray a = (*env)->NewByteArray(env, n * 20);
    if (a && n > 0) (*env)->SetByteArrayRegion(env, a, 0, n * 20, (const jbyte *)out);
    return a;
}
