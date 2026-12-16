/*
 * QCarCam JNI 实现骨架 [v0.3.38]
 *
 * 设计要点：
 *  1. 全部通过 dlopen/dlsym 动态加载 libais_client.so，不产生编译期依赖
 *     → 即使车机没有该库也能正常编译与安装（运行时降级）
 *  2. 所有 AIS 调用做空指针检查，任何一步失败返回负错误码
 *  3. 帧回调通过 JNI 调用 Java 层 dispatchFrame
 *
 * ⚠ 待实机标定项（已在代码中标注 TODO-CALIBRATE）：
 *   - AIS 结构体字段布局（ais_s_param / ais_s_buffers）
 *   - input 表返回格式与语义
 *   - 帧格式（UYVY / NV12）与 stride 计算
 *   - buffer 数量与内存类型
 */

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <time.h>

#define LOG_TAG "QCarCamJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* ══════════════════════════════════════════════════════════
 * 错误码
 * ══════════════════════════════════════════════════════════ */
#define QC_OK               0
#define QC_ERR_NOT_LOADED  -1
#define QC_ERR_NOT_INIT    -2
#define QC_ERR_NO_SYMBOL   -3
#define QC_ERR_CALL_FAIL   -4
#define QC_ERR_STATE       -5

/* ══════════════════════════════════════════════════════════
 * AIS 函数指针类型（⚠ 签名待实机标定，此处按 qcarcam_* 通用约定声明）
 * ══════════════════════════════════════════════════════════ */
/*
 * [v0.3.43 ★实机标定] qcarcam_initialize 必须传配置结构体，不能无参调用。
 *
 * 实测（2026-12-09 上机，cam_probe 探测结果）：
 *   initialize(v=0x40001) -> 0   ★ 成功
 *   initialize(v=0x40000) -> 4   失败
 *   initialize(v=0x30001) -> 4   失败
 *   initialize(无参)      -> 4   失败（旧实现）
 *
 * 结构体布局（反汇编 libais_client.so:0x46ec 得出）：
 *   +0x00 : int   v（首字段，实测 0x40001 可用）
 *   +0x04 : int   mm_id 高字节（ais_initialize 读此字段，
 *                 默认 0x406，用于 habmm_socket_open 构造 mm_id）
 *   +0x08 : void* 附加指针（默认 NULL）
 */
typedef struct {
    int   v;        /* 0x40001 = 可用值（实机验证） */
    int   mm_id;    /* 默认 0x406 */
    void* extra;    /* NULL */
} qcarcam_init_cfg_t;

/* 实测可用的初始化参数 */
#define QCARCAM_INIT_V      0x40001
#define QCARCAM_INIT_MMID   0x406

/* [2026-12-16 关键修复] 反汇编 cam_probe 确认：
 *   qcarcam_open(int input_id) 返回 **64 位 handle 指针**（不是 int 错误码）。
 *   例：xp_capture 成功日志 "Camera 0 started OK! (Handle: 0xa1500b4b)"。
 *   之前把 open 声明成 int，低 32 位被截断成负数（如 -1588589749 = 0xA1500B4B），
 *   于是永远误判为"open 失败"。
 *   并且 start/stop/close/s_buffers/get_frame/release_frame 全部以 handle 为第一参数。
 * 依据：libais_client.so 反汇编 ais_start(x0=handle)、ais_get_frame(x0=handle,x1=out,...)、
 *       cam_probe: open→(handle)→start(handle)/close(handle)/get_dqbuffer(handle,&buf)。 */
typedef int  (*fn_qcarcam_initialize)(qcarcam_init_cfg_t* cfg);
typedef int  (*fn_qcarcam_uninitialize)(void);
typedef void* (*fn_qcarcam_open)(int input_id);
typedef int  (*fn_qcarcam_close)(void* handle);
typedef int  (*fn_qcarcam_start)(void* handle);
typedef int  (*fn_qcarcam_stop)(void* handle);
typedef int  (*fn_qcarcam_s_buffers)(void* handle, void* buffers, int count);
typedef int  (*fn_qcarcam_get_frame)(void* handle, void* out_frame, void* a2, int a3);
typedef int  (*fn_qcarcam_release_frame)(void* handle, void* frame);

static struct {
    void* handle;
    fn_qcarcam_initialize     initialize;
    fn_qcarcam_uninitialize   uninitialize;
    fn_qcarcam_open           open;
    fn_qcarcam_close          close;
    fn_qcarcam_start          start;
    fn_qcarcam_stop           stop;
    fn_qcarcam_s_buffers      s_buffers;
    fn_qcarcam_get_frame      get_frame;
    fn_qcarcam_release_frame  release_frame;
} g_ais;

/* ══════════════════════════════════════════════════════════
 * 全局状态
 * ══════════════════════════════════════════════════════════ */
static JavaVM*      g_vm = NULL;
static jobject      g_callback_obj = NULL;   /* 全局引用，指向 QCarCamJni 类 */
static jmethodID    g_dispatch_frame = NULL;
static jmethodID    g_dispatch_error = NULL;

static volatile int g_initialized = 0;
static volatile int g_opened = 0;
static volatile int g_running = 0;
static volatile int g_last_error = 0;
/* [2026-12-16] qcarcam_open 返回的 64 位 handle（之前被 int 截断误判失败） */
static void* g_handle = NULL;

static pthread_t    g_capture_thread;
static int          g_thread_started = 0;

/* ══════════════════════════════════════════════════════════
 * 工具
 * ══════════════════════════════════════════════════════════ */
static void throw_java(JNIEnv* env, const char* msg) {
    jclass cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (cls) (*env)->ThrowNew(env, cls, msg);
}

static void call_dispatch_error(JNIEnv* env, int code, const char* msg) {
    if (!g_callback_obj || !g_dispatch_error) return;
    jstring js = (*env)->NewStringUTF(env, msg ? msg : "");
    (*env)->CallStaticVoidMethod(env, g_callback_obj, g_dispatch_error,
                                 (jint) code, js);
    if (js) (*env)->DeleteLocalRef(env, js);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void call_dispatch_frame(JNIEnv* env, int inputId, const void* data,
                                int w, int h, int stride, long long tsNanos,
                                long long seq) {
    if (!g_callback_obj || !g_dispatch_frame) return;
    int size = stride * h;
    if (size <= 0) return;
    jbyteArray arr = (*env)->NewByteArray(env, size);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, size, (const jbyte*) data);
    (*env)->CallStaticVoidMethod(env, g_callback_obj, g_dispatch_frame,
                                 (jint) inputId, arr, (jint) w, (jint) h,
                                 (jint) stride, (jlong) tsNanos, (jlong) seq);
    (*env)->DeleteLocalRef(env, arr);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

/* ══════════════════════════════════════════════════════════
 * 采集线程
 * ══════════════════════════════════════════════════════════ */
static void* capture_loop(void* arg) {
    JNIEnv* env = NULL;
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
        LOGE("AttachCurrentThread failed");
        return NULL;
    }

    LOGI("capture_loop started");
    long long seq = 0;

    /* [2026-12-15 离线修正] 帧尺寸采用实机实测值（报告 240）：
     * 1920×1300×2 = 4,992,000 B/帧（334,464,000 B ÷ 67 帧实测，
     * 推翻车友口述的 4,988,672）。RecordConfig 已用同一实测值。 */
    const int FRAME_W = 1920;
    const int FRAME_H = 1300;
    const int STRIDE  = FRAME_W * 2;   /* UYVY: 2 字节/像素 */
    size_t bufSize = (size_t) STRIDE * FRAME_H;
    unsigned char* frameBuf = (unsigned char*) malloc(bufSize);

    if (!frameBuf) {
        LOGE("malloc frame buffer failed");
        call_dispatch_error(env, QC_ERR_CALL_FAIL, "帧缓冲分配失败");
        (*g_vm)->DetachCurrentThread(g_vm);
        return NULL;
    }

    /* [2026-12-16] get_frame 真签名: (handle, out_struct*, a2, timeout_ms)
     * 反汇编 ais_get_frame: 输出结构 48 字节（3 个 qword×2），第一个字段是帧数据指针。
     * 结构其余字段（宽/高/stride/时间戳）待上机标定 → 先按 qword 打印一次。 */
    unsigned long long frame_struct[8];
    int logged_struct = 0;
    while (g_running) {
        if (g_ais.get_frame && g_handle) {
            memset(frame_struct, 0, sizeof(frame_struct));
            int r = g_ais.get_frame(g_handle, frame_struct, NULL, 500 /*ms 超时*/);
            if (r == 0) {
                if (!logged_struct) {
                    logged_struct = 1;
                    LOGI("frame struct: [0]=%p [1]=%p [2]=%p [3]=%p [4]=%p [5]=%p",
                         (void*) frame_struct[0], (void*) frame_struct[1],
                         (void*) frame_struct[2], (void*) frame_struct[3],
                         (void*) frame_struct[4], (void*) frame_struct[5]);
                }
                unsigned char* data = (unsigned char*) frame_struct[0];
                if (!data) { g_last_error = -100; continue; }
                struct timespec ts;
                clock_gettime(CLOCK_MONOTONIC, &ts);
                long long nanos = (long long) ts.tv_sec * 1000000000LL + ts.tv_nsec;
                call_dispatch_frame(env, 0, data, FRAME_W, FRAME_H,
                                    STRIDE, nanos, seq++);
            } else {
                /* 超时/无帧，继续等待 */
                g_last_error = r;
            }
        } else {
            /* 没有 get_frame 符号：说明该库不支持拉模式
             * ⚠ TODO-CALIBRATE: 可能需要改用回调模式（ais_s_buffers 注册回调） */
            call_dispatch_error(env, QC_ERR_NO_SYMBOL,
                                "libais_client.so 缺少 qcarcam_get_frame，需改用回调模式");
            break;
        }
    }

    free(frameBuf);
    LOGI("capture_loop exit, frames=%lld", seq);
    (*g_vm)->DetachCurrentThread(g_vm);
    return NULL;
}

/* ══════════════════════════════════════════════════════════
 * JNI 方法
 * ══════════════════════════════════════════════════════════ */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

/* 辅助：从 libDir 加载库并解析符号 */
static int load_lib(const char* libDir) {
    if (g_ais.handle) return QC_OK;

    char path[512];
    int loaded = 0;

    /*
     * [v0.3.43 ★关键修复] 必须优先用【裸库名】加载！
     *
     * 上机实测（2026-12-09）：
     *   dlopen("/storage/.../libais_client.so") 失败：
     *     "is not accessible for the namespace classloader-namespace"
     *   ⇒ Android 7+ 的 linker namespace 禁止 App 从外部路径 dlopen .so
     *
     * 正确做法：把库放到 app/src/main/jniLibs/arm64-v8a/，
     * 随 APK 安装进 /data/app/<pkg>/lib/arm64/，
     * 该目录在 classloader-namespace 内，可用【裸库名】dlopen。
     */
    const char* bareNames[] = {
        "libais_client.so",          /* ★ jniLibs 安装后的裸名加载 */
        "libqcarcam_client.so",
        NULL
    };
    for (int i = 0; bareNames[i]; i++) {
        g_ais.handle = dlopen(bareNames[i], RTLD_NOW | RTLD_GLOBAL);
        if (g_ais.handle) {
            LOGI("loaded (bare) %s", bareNames[i]);
            loaded = 1;
            break;
        }
        LOGW("dlopen bare %s failed: %s", bareNames[i], dlerror());
    }

    /* 回退：显式路径（仅当裸名失败，兼容旧部署方式） */
    if (!loaded && libDir) {
        for (int i = 0; bareNames[i]; i++) {
            snprintf(path, sizeof(path), "%s/%s", libDir, bareNames[i]);
            g_ais.handle = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
            if (g_ais.handle) {
                LOGI("loaded (path) %s", path);
                loaded = 1;
                break;
            }
            LOGW("dlopen %s failed: %s", path, dlerror());
        }
    }
    if (!loaded) return QC_ERR_NOT_LOADED;

    /* 解析符号（缺失不算致命，运行时判断） */
    g_ais.initialize    = (fn_qcarcam_initialize)    dlsym(g_ais.handle, "qcarcam_initialize");
    g_ais.uninitialize  = (fn_qcarcam_uninitialize)  dlsym(g_ais.handle, "qcarcam_uninitialize");
    g_ais.open          = (fn_qcarcam_open)          dlsym(g_ais.handle, "qcarcam_open");
    g_ais.close         = (fn_qcarcam_close)         dlsym(g_ais.handle, "qcarcam_close");
    g_ais.start         = (fn_qcarcam_start)         dlsym(g_ais.handle, "qcarcam_start");
    g_ais.stop          = (fn_qcarcam_stop)          dlsym(g_ais.handle, "qcarcam_stop");
    g_ais.s_buffers     = (fn_qcarcam_s_buffers)     dlsym(g_ais.handle, "qcarcam_s_buffers");
    g_ais.get_frame     = (fn_qcarcam_get_frame)     dlsym(g_ais.handle, "qcarcam_get_frame");
    g_ais.release_frame = (fn_qcarcam_release_frame) dlsym(g_ais.handle, "qcarcam_release_frame");

    LOGI("symbols: init=%p open=%p start=%p get_frame=%p",
         (void*) g_ais.initialize, (void*) g_ais.open,
         (void*) g_ais.start, (void*) g_ais.get_frame);
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_initialize(JNIEnv* env, jclass clazz, jstring libDir) {
    if (!libDir) { throw_java(env, "libDir is null"); return QC_ERR_CALL_FAIL; }

    const char* dir = (*env)->GetStringUTFChars(env, libDir, NULL);
    if (!dir) return QC_ERR_CALL_FAIL;

    int r = load_lib(dir);
    (*env)->ReleaseStringUTFChars(env, libDir, dir);

    if (r != QC_OK) {
        g_last_error = r;
        return r;
    }
    if (!g_ais.initialize) {
        g_last_error = QC_ERR_NO_SYMBOL;
        return QC_ERR_NO_SYMBOL;
    }

    /* [v0.3.43] 传配置结构体（实测 v=0x40001 才成功，无参调用必失败） */
    qcarcam_init_cfg_t cfg;
    cfg.v = QCARCAM_INIT_V;
    cfg.mm_id = QCARCAM_INIT_MMID;
    cfg.extra = NULL;
    r = g_ais.initialize(&cfg);
    if (r != 0) {
        LOGE("qcarcam_initialize(v=0x%x) returned %d", QCARCAM_INIT_V, r);
        g_last_error = r;
        return QC_ERR_CALL_FAIL;
    }

    g_initialized = 1;
    g_last_error = 0;
    LOGI("initialize OK");
    return QC_OK;
}

JNIEXPORT jintArray JNICALL
Java_com_c11_dvr_rec_QCarCamJni_queryInputs(JNIEnv* env, jclass clazz) {
    /* ⚠ TODO-CALIBRATE: 需要 qcarcam_query_inputs，返回结构未知。
     * 当前返回空数组，实机标定后补全。 */
    jintArray arr = (*env)->NewIntArray(env, 0);
    LOGW("queryInputs: not calibrated yet, returning empty");
    return arr;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_open(JNIEnv* env, jclass clazz, jint inputId) {
    if (!g_initialized) return QC_ERR_NOT_INIT;
    if (!g_ais.open) { g_last_error = QC_ERR_NO_SYMBOL; return QC_ERR_NO_SYMBOL; }

    /* [2026-12-16] open 返回 64 位 handle（NULL=失败） */
    void* h = g_ais.open((int) inputId);
    if (h == NULL) {
        LOGE("qcarcam_open(%d) returned NULL", inputId);
        g_last_error = QC_ERR_CALL_FAIL;
        return QC_ERR_CALL_FAIL;
    }
    g_handle = h;
    g_opened = 1;
    LOGI("open(%d) OK, handle=%p", inputId, h);
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_setBuffers(JNIEnv* env, jclass clazz, jint count) {
    if (!g_initialized) return QC_ERR_NOT_INIT;
    if (!g_ais.s_buffers) {
        /* ⚠ 部分实现不需要显式设置 buffer，缺失不视为致命 */
        LOGW("qcarcam_s_buffers not found, skip");
        return QC_OK;
    }
    /* [2026-12-16] 真签名是 (handle, buffers_struct, count)；buffers 结构未标定，
     * 暂时跳过（返回 OK）并记录，待上机用真实结构补。 */
    LOGW("setBuffers: skipped (buffers struct 未标定, count=%d)", count);
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_start(JNIEnv* env, jclass clazz) {
    if (!g_opened) return QC_ERR_STATE;
    if (!g_ais.start) { g_last_error = QC_ERR_NO_SYMBOL; return QC_ERR_NO_SYMBOL; }

    /* [2026-12-16] start 需要传 handle */
    int r = g_ais.start(g_handle);
    if (r != 0) {
        LOGE("qcarcam_start(handle=%p) returned %d", g_handle, r);
        g_last_error = r;
        return QC_ERR_CALL_FAIL;
    }

    /* 建立回调全局引用 */
    if (!g_callback_obj) {
        jclass c = (*env)->FindClass(env, "com/c11/dvr/rec/QCarCamJni");
        if (c) {
            g_callback_obj = (jobject) (*env)->NewGlobalRef(env, c);
            g_dispatch_frame = (*env)->GetStaticMethodID(env, c, "dispatchFrame",
                "(I[BIIIIJJ)V");
            g_dispatch_error = (*env)->GetStaticMethodID(env, c, "dispatchError",
                "(ILjava/lang/String;)V");
            (*env)->DeleteLocalRef(env, c);
            if (!g_dispatch_frame || !g_dispatch_error) {
                LOGW("dispatch method id lookup failed");
            }
        }
    }

    g_running = 1;
    if (!g_thread_started) {
        if (pthread_create(&g_capture_thread, NULL, capture_loop, NULL) == 0) {
            g_thread_started = 1;
        } else {
            g_running = 0;
            LOGE("pthread_create failed");
            return QC_ERR_CALL_FAIL;
        }
    }

    LOGI("start OK");
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_stop(JNIEnv* env, jclass clazz) {
    g_running = 0;
    if (g_thread_started) {
        pthread_join(g_capture_thread, NULL);
        g_thread_started = 0;
    }
    if (g_ais.stop && g_handle) {
        int r = g_ais.stop(g_handle);
        if (r != 0) LOGW("qcarcam_stop(handle=%p) returned %d", g_handle, r);
    }
    LOGI("stop OK");
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_close(JNIEnv* env, jclass clazz) {
    if (g_ais.close && g_opened && g_handle) {
        int r = g_ais.close(g_handle);
        if (r != 0) LOGW("qcarcam_close(handle=%p) returned %d", g_handle, r);
    }
    g_handle = NULL;
    g_opened = 0;
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_uninitialize(JNIEnv* env, jclass clazz) {
    if (g_ais.uninitialize && g_initialized) {
        int r = g_ais.uninitialize();
        if (r != 0) LOGW("qcarcam_uninitialize returned %d", r);
    }
    g_initialized = 0;

    if (g_callback_obj) {
        (*env)->DeleteGlobalRef(env, g_callback_obj);
        g_callback_obj = NULL;
    }
    g_dispatch_frame = NULL;
    g_dispatch_error = NULL;
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_lastError(JNIEnv* env, jclass clazz) {
    return (jint) g_last_error;
}
