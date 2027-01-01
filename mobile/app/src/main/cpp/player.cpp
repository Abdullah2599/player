// Bridge between libmpv and Mpv.kt. The approach follows mpv-android's jni folder (MIT).
// Text crosses as UTF-8 bytes: JNI's own strings are "modified UTF-8", which breaks on emoji.
#include <jni.h>
#include <android/log.h>
#include <locale.h>
#include <pthread.h>
#include <atomic>
#include <string>
#include <vector>
#include <mpv/client.h>
extern "C" {
#include <libavcodec/jni.h>
}

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_boobplayer_Mpv_##name

static JavaVM *vm;
static mpv_handle *mpv;
static jclass mpv_class;
static jmethodID on_event;
static jobject surface;
static pthread_t thread;
static std::atomic<bool> quit(false);

static jbyteArray to_java(JNIEnv *env, const char *s)
{
    if (!s)
        return nullptr;
    jsize n = (jsize)strlen(s);
    jbyteArray a = env->NewByteArray(n);
    if (a)
        env->SetByteArrayRegion(a, 0, n, (const jbyte *)s);
    return a;
}

static std::string from_java(JNIEnv *env, jbyteArray a)
{
    std::string s(env->GetArrayLength(a), '\0');
    env->GetByteArrayRegion(a, 0, (jsize)s.size(), (jbyte *)&s[0]);
    return s;
}

static void send(JNIEnv *env, int id, const char *name, const char *value)
{
    jbyteArray n = to_java(env, name), v = to_java(env, value);
    env->CallStaticVoidMethod(mpv_class, on_event, (jint)id, n, v);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
    env->DeleteLocalRef(n);
    env->DeleteLocalRef(v);
}

static void *event_loop(void *)
{
    JNIEnv *env = nullptr;
    if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK)
        return nullptr;
    while (true) {
        mpv_event *ev = mpv_wait_event(mpv, -1);
        if (quit)
            break;
        switch (ev->event_id) {
        case MPV_EVENT_NONE:
            break;
        case MPV_EVENT_LOG_MESSAGE: {
            auto *m = (mpv_event_log_message *)ev->data;
            __android_log_print(m->log_level <= MPV_LOG_LEVEL_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO,
                                "mpv", "[%s] %s", m->prefix, m->text);
            break;
        }
        case MPV_EVENT_PROPERTY_CHANGE: {
            auto *p = (mpv_event_property *)ev->data;
            send(env, ev->event_id, p->name, p->format == MPV_FORMAT_STRING ? *(char **)p->data : nullptr);
            break;
        }
        case MPV_EVENT_END_FILE: {
            auto *e = (mpv_event_end_file *)ev->data;
            const char *why = e->reason == MPV_END_FILE_REASON_EOF ? "eof" :
                              e->reason == MPV_END_FILE_REASON_ERROR ? "error" : "stop";
            send(env, ev->event_id, why, e->reason == MPV_END_FILE_REASON_ERROR ? mpv_error_string(e->error) : nullptr);
            break;
        }
        default:
            send(env, ev->event_id, nullptr, nullptr);
        }
    }
    vm->DetachCurrentThread();
    return nullptr;
}

FN(jboolean, create)(JNIEnv *env, jclass cls, jobject context)
{
    if (mpv)
        return true;
    setlocale(LC_NUMERIC, "C");
    if (!mpv_class) { // once per process
        env->GetJavaVM(&vm);
        av_jni_set_java_vm(vm, nullptr);
        av_jni_set_android_app_ctx(env->NewGlobalRef(context), nullptr);
        mpv_class = (jclass)env->NewGlobalRef(cls);
        on_event = env->GetStaticMethodID(cls, "onEvent", "(I[B[B)V");
    }
    mpv = mpv_create();
    if (mpv)
        mpv_request_log_messages(mpv, "info");
    return mpv != nullptr;
}

FN(jint, init)(JNIEnv *, jclass)
{
    int r = mpv_initialize(mpv);
    if (r >= 0) {
        quit = false;
        pthread_create(&thread, nullptr, event_loop, nullptr);
    }
    return r;
}

FN(void, destroy)(JNIEnv *, jclass)
{
    if (!mpv)
        return;
    quit = true;
    mpv_wakeup(mpv);
    pthread_join(thread, nullptr);
    mpv_terminate_destroy(mpv);
    mpv = nullptr;
}

FN(jint, attach)(JNIEnv *env, jclass, jobject s)
{
    jobject old = surface;
    surface = s ? env->NewGlobalRef(s) : nullptr;
    int64_t wid = (int64_t)(intptr_t)surface;
    int r = mpv_set_option(mpv, "wid", MPV_FORMAT_INT64, &wid);
    if (old)
        env->DeleteGlobalRef(old);
    return r;
}

FN(jint, command)(JNIEnv *env, jclass, jobjectArray args)
{
    if (!mpv)
        return MPV_ERROR_UNINITIALIZED;
    std::vector<std::string> strings;
    for (jsize i = 0, n = env->GetArrayLength(args); i < n; i++) {
        auto a = (jbyteArray)env->GetObjectArrayElement(args, i);
        strings.push_back(from_java(env, a));
        env->DeleteLocalRef(a);
    }
    std::vector<const char *> argv;
    for (auto &s : strings)
        argv.push_back(s.c_str());
    argv.push_back(nullptr);
    return mpv_command(mpv, argv.data());
}

FN(jint, set)(JNIEnv *env, jclass, jbyteArray name, jbyteArray value)
{
    if (!mpv)
        return MPV_ERROR_UNINITIALIZED;
    return mpv_set_property_string(mpv, from_java(env, name).c_str(), from_java(env, value).c_str());
}

FN(jbyteArray, get)(JNIEnv *env, jclass, jbyteArray name)
{
    if (!mpv)
        return nullptr;
    char *s = mpv_get_property_string(mpv, from_java(env, name).c_str());
    jbyteArray a = to_java(env, s);
    mpv_free(s);
    return a;
}

FN(void, observe)(JNIEnv *env, jclass, jbyteArray name)
{
    mpv_observe_property(mpv, 0, from_java(env, name).c_str(), MPV_FORMAT_STRING);
}
