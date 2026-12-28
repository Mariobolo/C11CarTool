/*
 * QCarCam JNI 实现 [v0.3.38 → 2026-12-16 B 四路同时]
 *
 * 设计要点：
 *  1. 全部通过 dlopen/dlsym 动态加载 libais_client.so，不产生编译期依赖
 *  2. 所有 AIS 调用做空指针检查，任何一步失败返回负错误码
 *  3. 帧回调通过 JNI 调用 Java 层 dispatchFrame
 *  4. [2026-12-16 B] 从全局单句柄改为每路独立槽位 QcCamStream g_cam[QC_MAX_STREAMS]：
 *     - 每路独立 qcarcam_open 句柄、独立 ION fd/VA/buffers、独立采集线程
 *     - 回调 dispatchFrame 传【真实 inputId】（旧实现写死 0）
 *     - 保持原 Java 无参签名（open(id)/setBuffers(n)/start()/stop()/close()）不变，
 *       这样 Java safeStart/safeStartMulti 无需改调用方式
 *     - 新增 lastFrameAgeMs(inputId) 供 Java 看门狗使用
 */

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <pthread.h>
#include <time.h>
#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#endif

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
 * AIS 函数指针类型（签名已实机标定）
 * ══════════════════════════════════════════════════════════ */
/* qcarcam_initialize 必须传配置结构体：v=0x40001, mm_id=0x406, extra=NULL */
typedef struct {
    int   v;
    int   mm_id;
    void* extra;
} qcarcam_init_cfg_t;

#define QCARCAM_INIT_V      0x40001
#define QCARCAM_INIT_MMID   0x406

/* qcarcam_open(int input_id) 返回 64 位 handle 指针（NULL=失败）；
 * start/stop/close/s_buffers/get_frame/release_frame 均以 handle 为第一参数。 */
typedef int  (*fn_qcarcam_initialize)(qcarcam_init_cfg_t* cfg);
typedef int  (*fn_qcarcam_uninitialize)(void);
typedef void* (*fn_qcarcam_open)(int input_id);
typedef int  (*fn_qcarcam_close)(void* handle);
typedef int  (*fn_qcarcam_start)(void* handle);
typedef int  (*fn_qcarcam_stop)(void* handle);
typedef int  (*fn_qcarcam_s_buffers)(void* handle, void* buffers, int count);
/* qcarcam_get_frame(handle, out_struct*, timeout_ns, flags) */
typedef int  (*fn_qcarcam_get_frame)(void* handle, void* out_frame,
                                     unsigned long long timeout_ns, unsigned int flags);
typedef int  (*fn_qcarcam_release_frame)(void* handle, unsigned int idx);

/* qcarcam 4.7 结构 */
typedef struct {
    unsigned int width;
    unsigned int height;
    unsigned int stride;
    unsigned int size;
    void*        p_buf;
} qcarcam_plane_t;

typedef struct {
    qcarcam_plane_t planes[3];
    unsigned int    n_planes;
} qcarcam_buffer_t;

typedef struct {
    unsigned int      color_fmt;
    qcarcam_buffer_t* buffers;
    unsigned int      n_buffers;
    unsigned int      flags;
} qcarcam_buffers_t;

#define QC_FRAME_W 1920
#define QC_FRAME_H 1300
#define QC_STRIDE  (QC_FRAME_W * 2)
#define QC_FRAME_SIZE ((size_t) QC_STRIDE * QC_FRAME_H)
#define QC_COLOR_FMT_UYVY 0x07080102u   /* xp_capture 实测用的 color_fmt */
#define QC_MAX_BUFS 12
#define QC_MAX_STREAMS 4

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
static jmethodID    g_dispatch_frame_direct = NULL;
static jmethodID    g_dispatch_error = NULL;
/* [D1 零拷贝] 1=帧就绪回调（Java 先 dequeue 编码器输入 buffer，再回调 native 直写）；
 * 0=旧 byte[] 回调（回退/A-B 对照）。 */
static volatile int g_direct_mode = 0;

static volatile int g_initialized = 0;
static volatile int g_last_error = 0;

/* ══════════════════════════════════════════════════════════
 * 每路独立状态（B: 4 路同时）
 *
 * s_buffers 用的缓冲区（must 保持有效直到 close）：
 *  描述符 planes[0].p_buf 放的是 **ION fd**（不是 VA）；ais_conn_export_hv 会拿它
 *  mmap 再 habmm_export。我们自己 mmap 一份 va 读帧（同一块物理内存）。
 * 每路各有一套 fd/va/desc/bufs，互不共享。
 * ══════════════════════════════════════════════════════════ */
typedef struct {
    void* handle;               /* qcarcam_open 返回句柄；NULL=槽位空闲 */
    int   inputId;              /* 槽位 = input id (0..3) */
    int   opened;
    qcarcam_buffer_t  desc[QC_MAX_BUFS];
    int               fd[QC_MAX_BUFS];    /* ION fd */
    unsigned char*    va[QC_MAX_BUFS];    /* 本进程 mmap 的读帧地址 */
    unsigned int      bufCount;
    qcarcam_buffers_t bufs;
    pthread_t         thread;
    int               threadStarted;
    int               started;            /* qcarcam_start 已成功 */
    volatile int      running;            /* 采集线程循环条件 */
    long long         seq;                /* 已 dispatch 帧数 */
    volatile long long lastFrameNs;       /* 最近一次成功取帧的 CLOCK_MONOTONIC ns */
    volatile int      lastErr;
    /* [D1] 当前正在 dispatch 的帧（仅本路采集线程在 dispatch 期间写入/清除；
     * Java 在本线程回调里再调 nativeConvertFrameToNv12 时读取，帧尚未 release）。 */
    volatile unsigned char* curVa;
    volatile int      curActive;
    int               curW;
    int               curH;
    int               curStride;
} QcCamStream;

static QcCamStream g_cam[QC_MAX_STREAMS];
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

#define QC_ION_IOC_ALLOC 0xc0184900UL
#define QC_ION_HEAP_MASK (1u << 25)   /* xp_capture 实测值 */

static int qc_ion_alloc_fd(unsigned int len) {
    int ionfd = open("/dev/ion", O_RDONLY | O_CLOEXEC);
    if (ionfd < 0) {
        LOGE("open /dev/ion failed: %s", strerror(errno));
        return -1;
    }
    struct {
        unsigned long long len;
        unsigned int heap_id_mask;
        unsigned int flags;
        int handle;
        int pad;
    } req;
    memset(&req, 0, sizeof(req));
    req.len = len;
    req.heap_id_mask = QC_ION_HEAP_MASK;
    req.flags = 1;
    int r = ioctl(ionfd, QC_ION_IOC_ALLOC, &req);
    int e = errno;
    close(ionfd);
    if (r < 0) {
        LOGE("ION_IOC_ALLOC(len=%u) failed: %s (errno=%d)", len, strerror(e), e);
        return -1;
    }
    LOGI("ION alloc OK: len=%u fd=%d", len, req.handle);
    return req.handle;
}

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

/* [D1 零拷贝] 帧就绪通知：不再分配/拷贝 3.7MB byte[]；只把 16×16 亮度采样（256B）
 * 传给 Java 做运动检测。Java 在回调返回前 dequeue 编码器输入 buffer 并回调
 * nativeConvertFrameToNv12() 直写，native 返回后才 release_frame。 */
static void call_dispatch_frame_direct(JNIEnv* env, int inputId, int w, int h,
                                       int stride, long long tsNanos,
                                       long long seq, const unsigned char* grid) {
    if (!g_callback_obj || !g_dispatch_frame_direct) return;
    jbyteArray arr = (*env)->NewByteArray(env, 256);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, 256, (const jbyte*) grid);
    (*env)->CallStaticVoidMethod(env, g_callback_obj, g_dispatch_frame_direct,
                                 (jint) inputId, (jint) w, (jint) h, (jint) stride,
                                 (jlong) tsNanos, (jlong) seq, arr);
    (*env)->DeleteLocalRef(env, arr);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

/* ══════════════════════════════════════════════════════════
 * [D1] UYVY → NV12（NEON），直接写入调用方给的地址（编码器输入 buffer 的 direct 地址）
 *
 * 源：UYVY 4:2:2，每 2 像素 4 字节 [U0 Y0 V0 Y1]，行 stride 3840（有效宽 1280）。
 * 目标：NV12 紧凑布局，Y 平面 w*h（每行 w 字节）+ UV 交错平面 w*h/2（每行 w 字节）。
 * 语义与旧 Java uyvyToNv12Locked 完全一致：Y 取奇数位；UV 只取偶数行的 U/V（垂直下采样）。
 * 每次处理 16 像素：vld2q_u8 解交织出 16 个 Y 和 8 对 U/V → 存 16B Y + 16B UV。
 * ══════════════════════════════════════════════════════════ */
static void qc_uyvy_to_nv12(const unsigned char* src, int srcStride,
                            unsigned char* dst, int w, int h) {
    unsigned char* yPlane = dst;
    unsigned char* uvPlane = dst + (size_t) w * (size_t) h;
    for (int row = 0; row < h; row++) {
        const unsigned char* s = src + (size_t) row * (size_t) srcStride;
        unsigned char* dy = yPlane + (size_t) row * (size_t) w;
        int col = 0;
        if ((row & 1) == 0) {
            unsigned char* duv = uvPlane + (size_t) (row >> 1) * (size_t) w;
#if defined(__aarch64__) || defined(__ARM_NEON)
            for (; col + 16 <= w; col += 16) {
                /* vld2q_u8 把 32 字节解交织：val[0]=偶数字节 U,V,U,V...；val[1]=奇数字节 Y0..Y15 */
                uint8x16x2_t v = vld2q_u8(s + col * 2);
                vst1q_u8(dy + col, v.val[1]);
                /* val[0] = [U0 V0 U1 V1 ... U7 V7]：vuzp1 取 U0..U7，vuzp2 取 V0..V7 */
                /* val[0] = [U0 V0 U1 V1 ... U7 V7]（16B）
                 * vuzp1q 取偶数字节 → 前 8 字节 = U0..U7；vuzp2q 取奇数字节 → 前 8 字节 = V0..V7 */
                uint8x16_t uz = vuzp1q_u8(v.val[0], v.val[0]);
                uint8x16_t vz = vuzp2q_u8(v.val[0], v.val[0]);
                uint8x8x2_t uv;
                uv.val[0] = vget_low_u8(uz);
                uv.val[1] = vget_low_u8(vz);
                vst2_u8(duv + col, uv);       /* 写 [U0 V0 U1 V1 ... U7 V7] 共 16B */
            }
#endif
            for (; col + 2 <= w; col += 2) {
                const unsigned char* p = s + col * 2;
                dy[col]     = p[1];
                dy[col + 1] = p[3];
                duv[col]     = p[0];
                duv[col + 1] = p[2];
            }
        } else {
#if defined(__aarch64__) || defined(__ARM_NEON)
            for (; col + 16 <= w; col += 16) {
                uint8x16x2_t v = vld2q_u8(s + col * 2);
                vst1q_u8(dy + col, v.val[1]);
            }
#endif
            for (; col + 2 <= w; col += 2) {
                const unsigned char* p = s + col * 2;
                dy[col]     = p[1];
                dy[col + 1] = p[3];
            }
        }
    }
}

static long long qc_now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long) ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void qc_free_stream_buffers(QcCamStream* s) {
    if (!s) return;
    for (unsigned int i = 0; i < s->bufCount; i++) {
        if (s->va[i]) { munmap(s->va[i], QC_FRAME_SIZE); s->va[i] = NULL; }
        if (s->fd[i] >= 0) { close(s->fd[i]); s->fd[i] = -1; }
    }
    s->bufCount = 0;
}

/* ══════════════════════════════════════════════════════════
 * 采集线程：每个槽位一个线程，只操作自己的 handle / ION 缓冲
 * ══════════════════════════════════════════════════════════ */
static void* capture_loop(void* arg) {
    int slotIdx = (int) (long) arg;
    if (slotIdx < 0 || slotIdx >= QC_MAX_STREAMS) return NULL;
    QcCamStream* s = &g_cam[slotIdx];
    const int camId = s->inputId;

    JNIEnv* env = NULL;
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
        LOGE("cam%d AttachCurrentThread failed", camId);
        s->running = 0;
        return NULL;
    }

    /* 缓冲 1920×1300(4,992,000B) 但有效画面只有 1280×960：
     * raw dump 显示每行 0..2559 字节有数据（1280 px UYVY），行 stride 仍是 3840；
     * rows 960..1299 和 cols 1280..1919 全 0。传给 Java 的宽高用有效值，
     * stride 保持 3840。 */
    const int FRAME_W = 1280;
    const int FRAME_H = 960;
    const int STRIDE  = 3840;

    LOGI("capture_loop started cam%d handle=%p", camId, s->handle);
    long long seq = 0;

    unsigned long long frame_struct[8];
    int logged_struct = 0;
    while (s->running) {
        if (g_ais.get_frame && s->handle) {
            memset(frame_struct, 0, sizeof(frame_struct));
            /* 第3参=timeout(纳秒)，第4参=flags。用阻塞 100ms 避免空转。 */
            int r = g_ais.get_frame(s->handle, frame_struct, 100000000ULL, 0);
            if (r == 0) {
                if (!logged_struct) {
                    logged_struct = 1;
                    LOGI("cam%d frame struct: [0]=0x%llx [1]=0x%llx [2]=0x%llx [3]=0x%llx [4]=0x%llx [5]=0x%llx",
                         camId, frame_struct[0], frame_struct[1], frame_struct[2],
                         frame_struct[3], frame_struct[4], frame_struct[5]);
                }
                /* frame_info = qcarcam_frame_info_t (48B):
                 *   [0] low32=idx, high32=flags; [1] low32=seq_no;
                 *   [2] timestamp; [3] timestamp_system; [4] sof_qtimestamp; [5] field_type
                 * 数据在 ION 内存里 → 用本槽位自己的 mmap VA[idx] */
                unsigned int idx = (unsigned int) (frame_struct[0] & 0xffffffffULL);
                unsigned char* data = (idx < s->bufCount) ? s->va[idx] : NULL;
                if (!data) {
                    s->lastErr = -100;
                    LOGW("cam%d frame idx=%u out of range (bufCount=%u)", camId, idx, s->bufCount);
                    if (g_ais.release_frame && idx < 16) g_ais.release_frame(s->handle, idx);
                    continue;
                }
                long long nanos = qc_now_ns();
                s->lastFrameNs = nanos;
                s->lastErr = 0;
                if (g_direct_mode && g_dispatch_frame_direct) {
                    /* [D1] 16×16 亮度采样（与旧 Java MotionDetector.sampleLuma 完全同坐标：
                     *  stepX=1280/16=80, stepY=960/16=60, 取 data[y*stride + x*2]）。
                     *  仅 256 字节栈数组，不再分配/拷贝 3.7MB。 */
                    unsigned char grid[256];
                    for (int gy = 0; gy < 16; gy++) {
                        const unsigned char* row = data + (size_t) (gy * (FRAME_H / 16)) * (size_t) STRIDE;
                        for (int gx = 0; gx < 16; gx++) {
                            grid[gy * 16 + gx] = row[(gx * (FRAME_W / 16)) * 2];
                        }
                    }
                    s->curVa = data;
                    s->curW = FRAME_W;
                    s->curH = FRAME_H;
                    s->curStride = STRIDE;
                    s->curActive = 1;
                    call_dispatch_frame_direct(env, camId, FRAME_W, FRAME_H,
                                               STRIDE, nanos, seq++, grid);
                    s->curActive = 0;
                    s->curVa = NULL;
                } else {
                    call_dispatch_frame(env, camId, data, FRAME_W, FRAME_H,
                                        STRIDE, nanos, seq++);
                }
                if (g_ais.release_frame) g_ais.release_frame(s->handle, idx);
            } else {
                /* 超时/无帧；加 20ms 退避防止错误刷屏 */
                s->lastErr = r;
                usleep(20000);
            }
        } else {
            call_dispatch_error(env, QC_ERR_NO_SYMBOL,
                                "libais_client.so 缺少 qcarcam_get_frame，需改用回调模式");
            break;
        }
    }
    s->seq = seq;

    LOGI("capture_loop exit cam%d, frames=%lld", camId, seq);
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
     * 必须优先用【裸库名】加载：Android 7+ linker namespace 禁止 App 从外部路径
     * dlopen .so；jniLibs 随 APK 安装后在 classloader-namespace 内可裸名加载。
     */
    const char* bareNames[] = {
        "libais_client.so",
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
    pthread_mutex_lock(&g_lock);
    if (g_initialized) { pthread_mutex_unlock(&g_lock); return QC_OK; }

    const char* dir = (*env)->GetStringUTFChars(env, libDir, NULL);
    if (!dir) { pthread_mutex_unlock(&g_lock); return QC_ERR_CALL_FAIL; }

    int r = load_lib(dir);
    (*env)->ReleaseStringUTFChars(env, libDir, dir);

    if (r != QC_OK) {
        g_last_error = r;
        pthread_mutex_unlock(&g_lock);
        return r;
    }
    if (!g_ais.initialize) {
        g_last_error = QC_ERR_NO_SYMBOL;
        pthread_mutex_unlock(&g_lock);
        return QC_ERR_NO_SYMBOL;
    }

    /* 传配置结构体（实测 v=0x40001 才成功） */
    qcarcam_init_cfg_t cfg;
    cfg.v = QCARCAM_INIT_V;
    cfg.mm_id = QCARCAM_INIT_MMID;
    cfg.extra = NULL;
    r = g_ais.initialize(&cfg);
    if (r != 0) {
        LOGE("qcarcam_initialize(v=0x%x) returned %d", QCARCAM_INIT_V, r);
        g_last_error = r;
        pthread_mutex_unlock(&g_lock);
        return QC_ERR_CALL_FAIL;
    }

    g_initialized = 1;
    g_last_error = 0;
    pthread_mutex_unlock(&g_lock);
    LOGI("initialize OK");
    return QC_OK;
}

JNIEXPORT jintArray JNICALL
Java_com_c11_dvr_rec_QCarCamJni_queryInputs(JNIEnv* env, jclass clazz) {
    jintArray arr = (*env)->NewIntArray(env, 0);
    LOGW("queryInputs: not calibrated yet, returning empty");
    return arr;
}

/* ── open(inputId)：把句柄存入该 inputId 对应的槽位（不覆盖其它路） ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_open(JNIEnv* env, jclass clazz, jint inputId) {
    if (!g_initialized) return QC_ERR_NOT_INIT;
    if (!g_ais.open) { g_last_error = QC_ERR_NO_SYMBOL; return QC_ERR_NO_SYMBOL; }
    int slot = (int) inputId;
    if (slot < 0 || slot >= QC_MAX_STREAMS) {
        LOGE("open: invalid inputId %d", slot);
        g_last_error = QC_ERR_STATE;
        return QC_ERR_STATE;
    }

    pthread_mutex_lock(&g_lock);
    QcCamStream* s = &g_cam[slot];
    if (s->handle != NULL) {
        LOGW("open(%d): slot already open (handle=%p), reject duplicate", slot, s->handle);
        g_last_error = QC_ERR_STATE;
        pthread_mutex_unlock(&g_lock);
        return QC_ERR_STATE;
    }
    memset(s, 0, sizeof(*s));
    s->inputId = slot;

    void* h = g_ais.open(slot);
    if (h == NULL) {
        LOGE("qcarcam_open(%d) returned NULL", slot);
        g_last_error = QC_ERR_CALL_FAIL;
        pthread_mutex_unlock(&g_lock);
        return QC_ERR_CALL_FAIL;
    }
    s->handle = h;
    s->opened = 1;
    g_last_error = 0;
    LOGI("open(%d) OK, handle=%p", slot, h);
    pthread_mutex_unlock(&g_lock);
    return QC_OK;
}

/* ── setBuffers(count)：为每个已打开槽位各自分配 ION 缓冲并注册 ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_setBuffers(JNIEnv* env, jclass clazz, jint count) {
    if (!g_initialized) return QC_ERR_NOT_INIT;
    int n = (int) count;
    if (n < 1) n = 1;
    if (n > QC_MAX_BUFS) n = QC_MAX_BUFS;

    pthread_mutex_lock(&g_lock);
    int any = 0;
    int ret = QC_OK;
    for (int slot = 0; slot < QC_MAX_STREAMS; slot++) {
        QcCamStream* s = &g_cam[slot];
        if (!s->handle) continue;
        any = 1;
        if (!g_ais.s_buffers) {
            LOGW("qcarcam_s_buffers not found, skip cam%d", slot);
            continue;
        }
        /* 先释放本槽位旧缓冲（重复调用 setBuffers 场景） */
        qc_free_stream_buffers(s);

        int allocOk = 1;
        for (int i = 0; i < n; i++) {
            int fd = qc_ion_alloc_fd((unsigned int) QC_FRAME_SIZE);
            if (fd < 0) {
                LOGE("cam%d setBuffers: ION alloc failed at %d", slot, i);
                allocOk = 0;
                break;
            }
            void* va = mmap(NULL, QC_FRAME_SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            if (va == MAP_FAILED) {
                LOGE("cam%d setBuffers: mmap(fd=%d) failed: %s", slot, fd, strerror(errno));
                close(fd);
                allocOk = 0;
                break;
            }
            madvise(va, QC_FRAME_SIZE, MADV_SEQUENTIAL);
            s->fd[i] = fd;
            s->va[i] = (unsigned char*) va;
            qcarcam_buffer_t* b = &s->desc[i];
            memset(b, 0, sizeof(*b));
            b->n_planes = 1;
            b->planes[0].width  = QC_FRAME_W;
            b->planes[0].height = QC_FRAME_H;
            b->planes[0].stride = QC_STRIDE;
            b->planes[0].size   = (unsigned int) QC_FRAME_SIZE;
            b->planes[0].p_buf  = (void*) (unsigned long) fd;   /* ★ ION fd，不是 VA */
            s->bufCount = (unsigned int) (i + 1);
        }
        if (!allocOk) {
            qc_free_stream_buffers(s);
            s->lastErr = QC_ERR_CALL_FAIL;
            g_last_error = QC_ERR_CALL_FAIL;
            ret = QC_ERR_CALL_FAIL;
            continue;
        }
        memset(&s->bufs, 0, sizeof(s->bufs));
        s->bufs.color_fmt = QC_COLOR_FMT_UYVY;
        s->bufs.buffers   = s->desc;
        s->bufs.n_buffers = s->bufCount;
        s->bufs.flags     = 0;

        int r = g_ais.s_buffers(s->handle, &s->bufs, 0);
        LOGI("qcarcam_s_buffers(cam%d handle=%p, n=%u, color_fmt=0x%x, fd0=%d) returned %d",
             slot, s->handle, s->bufCount, s->bufs.color_fmt, s->fd[0], r);
        if (r != 0) {
            s->lastErr = r;
            g_last_error = r;
            ret = QC_ERR_CALL_FAIL;
            /* 保留已分配缓冲，close 时统一释放 */
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (!any) return QC_ERR_STATE;
    return ret;
}

/* ── start()：为每个已打开槽位 qcarcam_start 并起各自的采集线程 ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_start(JNIEnv* env, jclass clazz) {
    if (!g_initialized) return QC_ERR_NOT_INIT;
    if (!g_ais.start) { g_last_error = QC_ERR_NO_SYMBOL; return QC_ERR_NO_SYMBOL; }

    /* 建立回调全局引用（只建一次） */
    if (!g_callback_obj) {
        jclass c = (*env)->FindClass(env, "com/c11/dvr/rec/QCarCamJni");
        if (c) {
            g_callback_obj = (jobject) (*env)->NewGlobalRef(env, c);
            g_dispatch_frame = (*env)->GetStaticMethodID(env, c, "dispatchFrame",
                "(I[BIIIJJ)V");
            g_dispatch_frame_direct = (*env)->GetStaticMethodID(env, c, "dispatchFrameDirect",
                "(IIIIJJ[B)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_dispatch_frame_direct = NULL;
                LOGW("dispatchFrameDirect not found, direct mode disabled");
            }
            g_dispatch_error = (*env)->GetStaticMethodID(env, c, "dispatchError",
                "(ILjava/lang/String;)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_dispatch_error = NULL;
            }
            (*env)->DeleteLocalRef(env, c);
            if (!g_dispatch_frame || !g_dispatch_error) {
                LOGW("dispatch method id lookup failed");
            }
            if (!g_dispatch_frame_direct) g_direct_mode = 0;
            LOGI("callbacks ready: frame=%p direct=%p error=%p directMode=%d",
                 (void*) g_dispatch_frame, (void*) g_dispatch_frame_direct,
                 (void*) g_dispatch_error, g_direct_mode);
        }
    }

    pthread_mutex_lock(&g_lock);
    int any = 0;
    int ret = QC_OK;
    for (int slot = 0; slot < QC_MAX_STREAMS; slot++) {
        QcCamStream* s = &g_cam[slot];
        if (!s->handle || s->started) continue;
        any = 1;
        if (s->bufCount == 0) LOGW("start: cam%d has no ION buffers (setBuffers failed?)", slot);

        int r = g_ais.start(s->handle);
        if (r != 0) {
            LOGE("qcarcam_start(cam%d handle=%p) returned %d", slot, s->handle, r);
            s->lastErr = r;
            g_last_error = r;
            ret = QC_ERR_CALL_FAIL;
            continue;
        }
        s->started = 1;
        s->running = 1;
        if (pthread_create(&s->thread, NULL, capture_loop, (void*) (long) slot) == 0) {
            s->threadStarted = 1;
            LOGI("cam%d start OK, capture thread created (handle=%p)", slot, s->handle);
        } else {
            s->running = 0;
            s->started = 0;
            s->lastErr = QC_ERR_CALL_FAIL;
            LOGE("cam%d pthread_create failed", slot);
            ret = QC_ERR_CALL_FAIL;
            continue;
        }
    }
    pthread_mutex_unlock(&g_lock);
    if (!any) return QC_ERR_STATE;
    g_last_error = (ret == QC_OK) ? 0 : g_last_error;
    return ret;
}

/* ── stop()：通知所有采集线程退出并 join，再逐路 qcarcam_stop ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_stop(JNIEnv* env, jclass clazz) {
    pthread_mutex_lock(&g_lock);
    for (int slot = 0; slot < QC_MAX_STREAMS; slot++) {
        g_cam[slot].running = 0;
    }
    pthread_mutex_unlock(&g_lock);

    for (int slot = 0; slot < QC_MAX_STREAMS; slot++) {
        QcCamStream* s = &g_cam[slot];
        if (s->threadStarted) {
            pthread_join(s->thread, NULL);
            s->threadStarted = 0;
            LOGI("cam%d capture thread joined (frames=%lld)", slot, s->seq);
        }
        if (s->started && g_ais.stop && s->handle) {
            int r = g_ais.stop(s->handle);
            if (r != 0) LOGW("qcarcam_stop(cam%d handle=%p) returned %d", slot, s->handle, r);
            s->started = 0;
        }
    }
    LOGI("stop OK");
    return QC_OK;
}

/* ── close()：逐路关闭句柄 + 释放该路 ION 缓冲 ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_close(JNIEnv* env, jclass clazz) {
    pthread_mutex_lock(&g_lock);
    for (int slot = 0; slot < QC_MAX_STREAMS; slot++) {
        QcCamStream* s = &g_cam[slot];
        if (s->handle == NULL && s->bufCount == 0) continue;
        if (g_ais.close && s->opened && s->handle) {
            int r = g_ais.close(s->handle);
            if (r != 0) LOGW("qcarcam_close(cam%d handle=%p) returned %d", slot, s->handle, r);
        }
        qc_free_stream_buffers(s);
        s->handle = NULL;
        s->opened = 0;
        s->started = 0;
        s->running = 0;
        LOGI("close cam%d done", slot);
    }
    pthread_mutex_unlock(&g_lock);
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_uninitialize(JNIEnv* env, jclass clazz) {
    pthread_mutex_lock(&g_lock);
    if (g_ais.uninitialize && g_initialized) {
        int r = g_ais.uninitialize();
        if (r != 0) LOGW("qcarcam_uninitialize returned %d", r);
    }
    g_initialized = 0;
    pthread_mutex_unlock(&g_lock);

    if (g_callback_obj) {
        (*env)->DeleteGlobalRef(env, g_callback_obj);
        g_callback_obj = NULL;
    }
    g_dispatch_frame = NULL;
    g_dispatch_frame_direct = NULL;
    g_dispatch_error = NULL;
    g_direct_mode = 0;
    return QC_OK;
}

JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_lastError(JNIEnv* env, jclass clazz) {
    return (jint) g_last_error;
}

/* ── 新增：某路距最近一次成功取帧的毫秒数；从未取到返回 -1（供 Java 看门狗） ── */
JNIEXPORT jlong JNICALL
Java_com_c11_dvr_rec_QCarCamJni_lastFrameAgeMs(JNIEnv* env, jclass clazz, jint inputId) {
    int slot = (int) inputId;
    if (slot < 0 || slot >= QC_MAX_STREAMS) return -1L;
    long long last = g_cam[slot].lastFrameNs;
    if (last <= 0) return -1L;
    long long ageNs = qc_now_ns() - last;
    if (ageNs < 0) ageNs = 0;
    return (jlong) (ageNs / 1000000LL);
}

/* ── [D1 零拷贝] 选择回调模式：true=帧就绪通知（native 直写编码器输入 buffer）；false=旧 byte[] 路径 ── */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_setDirectMode(JNIEnv* env, jclass clazz, jboolean enabled) {
    g_direct_mode = enabled ? 1 : 0;
    LOGI("setDirectMode(%d)", (int) g_direct_mode);
    return QC_OK;
}

/* ── [D1 零拷贝] 把当前正在 dispatch 的该路 UYVY 帧直接转换成 NV12 写入 dst（编码器输入 direct buffer）。
 * 只能由该路采集线程在 onFrameDirect() 回调内调用（此时帧尚未 release_frame）。
 * 返回 0=成功；负数=失败（invalid slot/无活动帧/尺寸不合法/非 direct 或容量不足）。 */
JNIEXPORT jint JNICALL
Java_com_c11_dvr_rec_QCarCamJni_nativeConvertFrameToNv12(JNIEnv* env, jclass clazz,
        jint inputId, jobject dst, jint width, jint height, jint stride) {
    int slot = (int) inputId;
    if (slot < 0 || slot >= QC_MAX_STREAMS) return -10;
    QcCamStream* s = &g_cam[slot];
    if (!s->curActive || !s->curVa) return -11;
    if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) return -12;
    if (width > s->curW || height > s->curH) return -13;
    if (stride < width * 2 || stride != s->curStride) return -15;
    if (!dst) return -16;
    unsigned char* out = (unsigned char*) (*env)->GetDirectBufferAddress(env, dst);
    jlong cap = (*env)->GetDirectBufferCapacity(env, dst);
    size_t need = (size_t) width * (size_t) height * 3 / 2;
    if (!out) return -17;                  /* 非 direct buffer → Java 侧走 directScratch 回退 */
    if (cap < 0 || (size_t) cap < need) return -18;
    qc_uyvy_to_nv12((const unsigned char*) s->curVa, (int) s->curStride, out, (int) width, (int) height);
    return QC_OK;
}
