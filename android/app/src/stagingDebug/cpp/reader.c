#include <jni.h>
#include <stdint.h>

extern int64_t core6529_reader_v2(int64_t operation, int32_t action);
typedef struct { uint8_t bytes[224]; } Core6529RouteV1;
extern int32_t core6529_reader_matches_v1(int64_t operation, Core6529RouteV1 route);

JNIEXPORT jboolean JNICALL Java_com_core6529_app_StageWaveReader_matchesRoute(
    JNIEnv *env, jclass cls, jlong operation, jbyteArray frame) {
    (void)cls;
    Core6529RouteV1 route;
    if (operation < 1 || !frame || (*env)->GetArrayLength(env, frame) != (jsize)sizeof route)
        return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, frame, 0, (jsize)sizeof route, (jbyte *)route.bytes);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    return core6529_reader_matches_v1(operation, route) == 1 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL Java_com_core6529_app_StageWaveReader_reader(
    JNIEnv *env, jclass cls, jlong operation, jint action) {
    (void)env;
    (void)cls;
    if (operation < 1 || action < 0 || action > 3) return -1;
    return core6529_reader_v2(operation, action);
}
