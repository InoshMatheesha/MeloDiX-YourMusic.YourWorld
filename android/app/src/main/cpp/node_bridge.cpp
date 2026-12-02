// Starts the Melodix backend (Node.js, from nodejs-mobile's libnode.so)
// inside the app process, and sends its stdout/stderr to logcat.
//
// libnode.so is opened with dlopen at run time, so this library builds without
// Node's headers or the library itself; Kotlin loads libnode.so first.

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {

const char *kTag = "MelodixNode";

using NodeStartFn = int (*)(int, char **);

int g_pipe_out[2] = {-1, -1};
int g_pipe_err[2] = {-1, -1};

void *pump(void *arg) {
    const int *pfd = static_cast<int *>(arg);
    const int fd = *pfd;
    const int prio = (pfd == &g_pipe_err[0]) ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    char buf[2048];
    std::string line;
    ssize_t n;
    while ((n = read(fd, buf, sizeof(buf))) > 0) {
        line.append(buf, static_cast<size_t>(n));
        size_t pos;
        while ((pos = line.find('\n')) != std::string::npos) {
            __android_log_write(prio, kTag, line.substr(0, pos).c_str());
            line.erase(0, pos + 1);
        }
        if (line.size() > 4000) {  // logcat line limit
            __android_log_write(prio, kTag, line.c_str());
            line.clear();
        }
    }
    return nullptr;
}

void redirect_stdio() {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    setvbuf(stderr, nullptr, _IONBF, 0);
    if (pipe(g_pipe_out) == 0 && pipe(g_pipe_err) == 0) {
        dup2(g_pipe_out[1], STDOUT_FILENO);
        dup2(g_pipe_err[1], STDERR_FILENO);
        pthread_t t1, t2;
        if (pthread_create(&t1, nullptr, pump, &g_pipe_out[0]) == 0) pthread_detach(t1);
        if (pthread_create(&t2, nullptr, pump, &g_pipe_err[0]) == 0) pthread_detach(t2);
    }
}

std::string to_string(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_io_github_inoshmatheesha_melodix_NodeBridge_setEnv(JNIEnv *env, jclass, jstring key, jstring value) {
    const std::string k = to_string(env, key);
    const std::string v = to_string(env, value);
    if (!k.empty()) setenv(k.c_str(), v.c_str(), 1);
}

// Blocks until Node's event loop ends, so it runs on its own thread.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_inoshmatheesha_melodix_NodeBridge_startNode(JNIEnv *env, jclass, jobjectArray args) {
    void *lib = dlopen("libnode.so", RTLD_NOW);
    if (!lib) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dlopen libnode.so failed: %s", dlerror());
        return -1;
    }
    auto start = reinterpret_cast<NodeStartFn>(dlsym(lib, "_ZN4node5StartEiPPc"));
    if (!start) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "node::Start not found: %s", dlerror());
        return -1;
    }

    // libuv expects all argv strings in one contiguous block.
    const jsize argc = env->GetArrayLength(args);
    std::vector<std::string> parts;
    size_t total = 0;
    for (jsize i = 0; i < argc; i++) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(args, i));
        parts.push_back(to_string(env, s));
        env->DeleteLocalRef(s);
        total += parts.back().size() + 1;
    }
    char *block = static_cast<char *>(calloc(total, 1));
    std::vector<char *> argv(argc + 1, nullptr);
    char *p = block;
    for (jsize i = 0; i < argc; i++) {
        memcpy(p, parts[i].c_str(), parts[i].size());
        argv[i] = p;
        p += parts[i].size() + 1;
    }

    redirect_stdio();
    __android_log_write(ANDROID_LOG_INFO, kTag, "starting node");
    const int code = start(argc, argv.data());
    __android_log_print(ANDROID_LOG_WARN, kTag, "node exited with code %d", code);
    return code;
}
