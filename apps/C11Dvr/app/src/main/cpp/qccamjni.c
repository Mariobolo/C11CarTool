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
/* [2026-12-16] qcarcam_get_frame(hndl, p_frame_info, timeout_ns(u64), flags(u32))
 * 之前把第3参传了 NULL（timeout=0 非阻塞）→ 没新帧立刻返 47，再 sleep20ms 重试。
 * 正确用法：第3参是 timeout（纳秒），第4参是 flags。 */
typedef int  (*fn_qcarcam_get_frame)(void* handle, void* out_frame,
                                     unsigned long long timeout_ns, unsigned int flags);
typedef int  (*fn_qcarcam_release_frame)(void* handle, unsigned int idx);

/* [2026-12-16] qcarcam 4.7 结构（公开 qcarcam_types.h，与 libais_client.so 反汇编吻合）：
 *   qcarcam_plane_t   {uint width,height,stride,size; void* p_buf;}       24 B
 *   qcarcam_buffer_t  {qcarcam_plane_t planes[3]; uint n_planes;}        80 B
 *   qcarcam_buffers_t {uint color_fmt; qcarcam_buffer_t* buffers; uint n_buffers; uint flags;}
 * 反汇编 ais_s_buffers 校验：读 [arg+0x10] 作为 n_buffers(≤12)，按 n_buffers*80 拷贝描述符数组。 */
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
/* [2026-12-16] s_buffers 用的缓冲区（0 字节初始化；must 保持有效直到 close）
 * ★ 关键发现（xp_capture 反汇编）：描述符 +0x10（planes[0].p_buf 位置）放的是
 *   **ION 申请的 fd**（不是 VA）。ais_conn_export_hv 会拿它去 mmap(fd,...) 再 habmm_export。
 *   之前填 malloc 指针 → mmap(fd=低32位指针) 失败 → habmm_export EINVAL(-22)。
 *   xp_capture 的 ION：open("/dev/ion", O_RDONLY|O_CLOEXEC) → ioctl(0xc0184900)
 *   struct { u64 len; u32 heap_id_mask(1<<25); u32 flags(1); int handle/fd; } */
static qcarcam_buffer_t  g_buf_desc[QC_MAX_BUFS];
static int               g_buf_fd[QC_MAX_BUFS];   /* ION fd（每个缓冲区一个） */
static unsigned char*    g_buf_va[QC_MAX_BUFS];   /* 我们自己 mmap 的 VA（读帧用） */
static unsigned int      g_buf_count = 0;
static qcarcam_buffers_t g_bufs;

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

    /* [2026-12-16 实测修正] 缓冲区 1920×1300(4,992,000B) 但实际有效画面只有
     * **1280×960**：raw dump 显示每行 0..2559 字节有数据（=1280 px UYVY），
     * 行 stride 仍是 3840（1920*2），rows 960..1299 和 cols 1280..1919 全 0（纯绿）。
     * 之前按 1920×1300 送编码器 → 画面左上角 1280×960、右下纯绿。
     * 现在：传给 Java 的宽高用有效值 1280×960，stride 保持 3840。 */
    const int FRAME_W = 1280;
    const int FRAME_H = 960;
    const int STRIDE  = 3840;   /* 1920*2：行 stride 仍是 3840（不是 FRAME_W*2） */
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
            /* [2026-12-16] 第3参=timeout(纳秒)，第4参=flags。之前误把 timeout 传 NULL→0 非阻塞→每帧一次 47 */
            int r = g_ais.get_frame(g_handle, frame_struct, 100000000ULL /*100ms*/, 0);
            if (r == 0) {
                if (!logged_struct) {
                    logged_struct = 1;
                    LOGI("frame struct: [0]=0x%llx [1]=0x%llx [2]=0x%llx [3]=0x%llx [4]=0x%llx [5]=0x%llx",
                         frame_struct[0], frame_struct[1], frame_struct[2],
                         frame_struct[3], frame_struct[4], frame_struct[5]);
                }
                /* [2026-12-16] frame_info = qcarcam_frame_info_t (48B):
                 *   [0] low32=idx, high32=flags; [1] low32=seq_no;
                 *   [2] timestamp; [3] timestamp_system; [4] sof_qtimestamp; [5] field_type
                 * 数据在 qcarcam_buffers_t.buffers[idx] 的 ION 内存里 → 用我们 mmap 的 g_buf_va[idx] */
                unsigned int idx = (unsigned int) (frame_struct[0] & 0xffffffffULL);
                unsigned char* data = (idx < g_buf_count) ? g_buf_va[idx] : NULL;
                if (!data) {
                    g_last_error = -100;
                    if (g_ais.release_frame && idx < 16) g_ais.release_frame(g_handle, idx);
                    continue;
                }
                /* [2026-12-16 debug] 首帧 dump 原始 UYVY，分析实际分辨率/stride 布局 */
                {
                    static int s_dumped = 0;
                    if (!s_dumped) {
                        s_dumped = 1;
                        FILE* df = fopen("/storage/emulated/0/Android/data/com.c11.dvr/files/recordings/raw_0.uyvy", "wb");
                        if (df) { fwrite(data, 1, QC_FRAME_SIZE, df); fclose(df); LOGI("raw dump written (%zu B)", (size_t) QC_FRAME_SIZE); }
                        else LOGE("raw dump fopen failed: %s", strerror(errno));
                    }
                }
                struct timespec ts;
                clock_gettime(CLOCK_MONOTONIC, &ts);
                long long nanos = (long long) ts.tv_sec * 1000000000LL + ts.tv_nsec;
                call_dispatch_frame(env, 0, data, FRAME_W, FRAME_H,
                                    STRIDE, nanos, seq++);
                if (g_ais.release_frame) g_ais.release_frame(g_handle, idx);
            } else {
                /* 超时/无帧，继续等待；[2026-12-16] 加 20ms 退避防止错误刷屏 */
                g_last_error = r;
                usleep(20000);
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
    /* [2026-12-16] 按 qcarcam_buffers_t 真实结构实现：
     *   color_fmt + buffers* + n_buffers + flags
     *   qcarcam_buffer_t = 3×plane + n_planes（80B）
     *   plane = {width,height,stride,size,p_buf}
     * count 由 Java 侧传入（实际 4）。 */
    int n = count;
    if (n < 1) n = 1;
    if (n > QC_MAX_BUFS) n = QC_MAX_BUFS;

    for (unsigned int i = 0; i < g_buf_count; i++) {
        if (g_buf_fd[i] >= 0) { close(g_buf_fd[i]); g_buf_fd[i] = -1; }
    }
    g_buf_count = 0;

    for (int i = 0; i < n; i++) {
        int fd = qc_ion_alloc_fd((unsigned int) QC_FRAME_SIZE);
        if (fd < 0) {
            LOGE("setBuffers: ION alloc failed at %d", i);
            for (int k = 0; k < i; k++) { close(g_buf_fd[k]); g_buf_fd[k] = -1; }
            return QC_ERR_CALL_FAIL;
        }
        g_buf_fd[i] = fd;
        /* 自己 mmap 一份读帧（与库 export 的同一块物理内存） */
        void* va = mmap(NULL, QC_FRAME_SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (va == MAP_FAILED) {
            LOGE("setBuffers: mmap(fd=%d) failed: %s", fd, strerror(errno));
            close(fd); g_buf_fd[i] = -1;
            for (int k = 0; k < i; k++) { close(g_buf_fd[k]); g_buf_fd[k] = -1; }
            return QC_ERR_CALL_FAIL;
        }
        madvise(va, QC_FRAME_SIZE, MADV_SEQUENTIAL);
        g_buf_va[i] = (unsigned char*) va;
        qcarcam_buffer_t* b = &g_buf_desc[i];
        memset(b, 0, sizeof(*b));
        b->n_planes = 1;
        b->planes[0].width  = QC_FRAME_W;
        b->planes[0].height = QC_FRAME_H;
        b->planes[0].stride = QC_STRIDE;
        b->planes[0].size   = (unsigned int) QC_FRAME_SIZE;
        b->planes[0].p_buf  = (void*) (unsigned long) fd;   /* ★ ION fd，不是 VA */
    }
    memset(&g_bufs, 0, sizeof(g_bufs));
    g_bufs.color_fmt = QC_COLOR_FMT_UYVY;
    g_bufs.buffers   = g_buf_desc;
    g_bufs.n_buffers = (unsigned int) n;
    g_bufs.flags     = 0;

    int r = g_ais.s_buffers(g_handle, &g_bufs, 0);
    LOGI("qcarcam_s_buffers(handle=%p, n=%d, color_fmt=0x%x, fd0=%d) returned %d",
         g_handle, n, g_bufs.color_fmt, g_buf_fd[0], r);
    if (r != 0) {
        g_last_error = r;
        return QC_ERR_CALL_FAIL;
    }
    g_buf_count = (unsigned int) n;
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
            /* [2026-12-16] 修正签名：Java 的是 dispatchFrame(int,byte[],int,int,int,long,long)
             * = (I[BIIIJJ)V；旧代码多写了一个 I → NoSuchMethodError → JNI abort 崩溃 */
            g_dispatch_frame = (*env)->GetStaticMethodID(env, c, "dispatchFrame",
                "(I[BIIIJJ)V");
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
    for (unsigned int i = 0; i < g_buf_count; i++) {
        if (g_buf_va[i]) { munmap(g_buf_va[i], QC_FRAME_SIZE); g_buf_va[i] = NULL; }
        if (g_buf_fd[i] >= 0) { close(g_buf_fd[i]); g_buf_fd[i] = -1; }
    }
    g_buf_count = 0;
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
