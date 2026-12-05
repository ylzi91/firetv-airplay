/*
 * Ponte JNI fra la libreria di UxPlay e l'app Kotlin (classe NativeAirPlay).
 * Le funzioni di controllo vanno chiamate da un solo thread; le notifiche verso Kotlin
 * arrivano dai thread di UxPlay.
 */
#include <jni.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <android/log.h>

#include "dnssd.h"
#include "logger.h"
#include "raop.h"
#include "stream.h"

#define TAG "AirPlayNative"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static JavaVM *g_vm;
static pthread_key_t g_env_key;

static struct {
    jobject listener;
    jmethodID client, connection_opened, connection_closed, feedback, connection_lost, mirror_running,
        video_reset, video_format, video_data, video_paused, audio_format, audio_data, audio_flush, volume,
        show_pin, client_paired, is_paired;
} g_java;

static raop_t *g_raop;
static dnssd_t *g_dnssd;
static unsigned short g_port;
static volatile float g_volume; /* dB: 0 = massimo */

/* ---------- thread di UxPlay <-> JVM ---------- */

static void detach_thread(void *unused) {
    (void) unused;
    (*g_vm)->DetachCurrentThread(g_vm);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    g_vm = vm;
    pthread_key_create(&g_env_key, detach_thread);
    return JNI_VERSION_1_6;
}

static JNIEnv *thread_env(void) {
    JNIEnv *env = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **) &env, JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
        return NULL;
    }
    pthread_setspecific(g_env_key, env); /* si stacca da solo quando il thread finisce */
    return env;
}

static void clear_exception(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

#define NOTIFY(method, ...)                                                         \
    do {                                                                            \
        JNIEnv *env_ = thread_env();                                                \
        if (env_ && g_java.listener) {                                              \
            (*env_)->CallVoidMethod(env_, g_java.listener, g_java.method, ##__VA_ARGS__); \
            clear_exception(env_);                                                  \
        }                                                                           \
    } while (0)

static jbyteArray new_bytes(JNIEnv *env, const void *data, int length) {
    jbyteArray array = (*env)->NewByteArray(env, length);
    if (array && length > 0) {
        (*env)->SetByteArrayRegion(env, array, 0, length, (const jbyte *) data);
    }
    return array;
}

/* ---------- callback di UxPlay ---------- */

static void cb_log(void *cls, int level, const char *msg) {
    (void) cls;
    /* Fire OS scarta il livello DEBUG: quali messaggi arrivano qui lo decide già raop_set_log_level */
    int priority = level <= LOGGER_ERR ? ANDROID_LOG_ERROR
                 : level == LOGGER_WARNING ? ANDROID_LOG_WARN
                 : ANDROID_LOG_INFO;
    __android_log_write(priority, TAG, msg);
}

static void cb_report_client_request(void *cls, char *deviceid, char *model, char *name, bool *admit) {
    (void) cls;
    (void) deviceid;
    *admit = true;
    JNIEnv *env = thread_env();
    if (!env) return;
    /* byte grezzi: un nome con emoji non è valido per NewStringUTF */
    jbyteArray jname = new_bytes(env, name ? name : "", name ? (int) strlen(name) : 0);
    jbyteArray jmodel = new_bytes(env, model ? model : "", model ? (int) strlen(model) : 0);
    NOTIFY(client, jname, jmodel);
    (*env)->DeleteLocalRef(env, jname);
    (*env)->DeleteLocalRef(env, jmodel);
}

static void cb_conn_init(void *cls) { (void) cls; NOTIFY(connection_opened); }
static void cb_conn_destroy(void *cls) { (void) cls; NOTIFY(connection_closed); }
static void cb_conn_feedback(void *cls) { (void) cls; NOTIFY(feedback); }
static void cb_conn_reset(void *cls, int reason) { (void) cls; NOTIFY(connection_lost, (jint) reason); }
static void cb_video_reset(void *cls, reset_type_t type) { (void) cls; NOTIFY(video_reset, (jint) type); }
static void cb_video_pause(void *cls) { (void) cls; NOTIFY(video_paused, JNI_TRUE); }
static void cb_video_resume(void *cls) { (void) cls; NOTIFY(video_paused, JNI_FALSE); }
static void cb_audio_flush(void *cls) { (void) cls; NOTIFY(audio_flush); }
static void cb_video_flush(void *cls) { (void) cls; }

static void cb_mirror_running(void *cls, bool running) {
    (void) cls;
    NOTIFY(mirror_running, (jboolean) running);
}

static int cb_video_set_codec_and_size(void *cls, video_codec_t codec, unsigned short width_source,
                                       unsigned short height_source, unsigned short x_offset,
                                       unsigned short y_offset, unsigned short width, unsigned short height) {
    (void) cls;
    __android_log_print(ANDROID_LOG_INFO, TAG, "formato video: codec=%d sorgente=%dx%d offset=%d,%d immagine=%dx%d",
                        codec, width_source, height_source, x_offset, y_offset, width, height);
    bool h265 = codec == VIDEO_CODEC_H265;
    NOTIFY(video_format, (jboolean) h265, (jint) width_source, (jint) height_source, (jint) width, (jint) height);
    return h265 ? -1 : 0; /* H.265 non è annunciato e non è supportato */
}

static void cb_video_process(void *cls, raop_ntp_t *ntp, video_decode_struct *data) {
    (void) cls;
    (void) ntp;
    JNIEnv *env = thread_env();
    if (!env) return;
    jbyteArray bytes = new_bytes(env, data->data, data->data_len);
    if (!bytes) {
        clear_exception(env);
        return;
    }
    NOTIFY(video_data, bytes, (jlong) data->ntp_time_local);
    (*env)->DeleteLocalRef(env, bytes);
}

static void cb_audio_process(void *cls, raop_ntp_t *ntp, audio_decode_struct *data) {
    (void) cls;
    (void) ntp;
    JNIEnv *env = thread_env();
    if (!env) return;
    jbyteArray bytes = new_bytes(env, data->data, data->data_len);
    if (!bytes) {
        clear_exception(env);
        return;
    }
    NOTIFY(audio_data, bytes, (jint) data->ct, (jlong) data->ntp_time_local);
    (*env)->DeleteLocalRef(env, bytes);
}

static void cb_audio_get_format(void *cls, unsigned char *ct, unsigned short *spf, bool *usingScreen,
                                bool *isMedia, uint64_t *audioFormat) {
    (void) cls;
    __android_log_print(ANDROID_LOG_INFO, TAG, "formato audio: ct=%d spf=%d schermo=%d media=%d formato=0x%llx",
                        *ct, *spf, *usingScreen, *isMedia, (unsigned long long) *audioFormat);
    NOTIFY(audio_format, (jint) *ct, (jint) *spf, (jboolean) *usingScreen);
}

static double cb_audio_set_client_volume(void *cls) {
    (void) cls;
    return g_volume;
}

static void cb_audio_set_volume(void *cls, float volume) {
    (void) cls;
    g_volume = volume;
    NOTIFY(volume, (jfloat) volume);
}

/* ---------- PIN (stesso meccanismo di "uxplay -pin -reg") ---------- */

/* PIN e chiavi pubbliche in base64 sono ASCII: NewStringUTF è sicuro */
static void cb_display_pin(void *cls, char *pin) {
    (void) cls;
    JNIEnv *env = thread_env();
    if (!env) return;
    jstring jpin = (*env)->NewStringUTF(env, pin);
    NOTIFY(show_pin, jpin);
    (*env)->DeleteLocalRef(env, jpin);
}

static void cb_register_client(void *cls, const char *device_id, const char *public_key, const char *name) {
    (void) cls;
    (void) device_id;
    JNIEnv *env = thread_env();
    if (!env) return;
    jstring jkey = (*env)->NewStringUTF(env, public_key);
    jbyteArray jname = new_bytes(env, name ? name : "", name ? (int) strlen(name) : 0);
    NOTIFY(client_paired, jkey, jname);
    (*env)->DeleteLocalRef(env, jkey);
    (*env)->DeleteLocalRef(env, jname);
}

/* un dispositivo che torna è ammesso senza PIN solo se è fra quelli già abbinati */
static bool cb_check_register(void *cls, const char *public_key) {
    (void) cls;
    JNIEnv *env = thread_env();
    if (!env || !g_java.listener) return false;
    jstring jkey = (*env)->NewStringUTF(env, public_key);
    jboolean known = (*env)->CallBooleanMethod(env, g_java.listener, g_java.is_paired, jkey);
    if ((*env)->ExceptionCheck(env)) {
        clear_exception(env);
        known = JNI_FALSE;
    }
    (*env)->DeleteLocalRef(env, jkey);
    return known == JNI_TRUE;
}

/* ---------- controllo, chiamato da Kotlin ---------- */

static bool cache_listener(JNIEnv *env, jobject listener) {
    jclass cls = (*env)->GetObjectClass(env, listener);
#define METHOD(field, name, signature)                                      \
    if (!(g_java.field = (*env)->GetMethodID(env, cls, name, signature))) { \
        return false;                                                       \
    }
    METHOD(client, "onClient", "([B[B)V")
    METHOD(connection_opened, "onConnectionOpened", "()V")
    METHOD(connection_closed, "onConnectionClosed", "()V")
    METHOD(feedback, "onFeedback", "()V")
    METHOD(connection_lost, "onConnectionLost", "(I)V")
    METHOD(mirror_running, "onMirrorRunning", "(Z)V")
    METHOD(video_reset, "onVideoReset", "(I)V")
    METHOD(video_format, "onVideoFormat", "(ZIIII)V")
    METHOD(video_data, "onVideoData", "([BJ)V")
    METHOD(video_paused, "onVideoPaused", "(Z)V")
    METHOD(audio_format, "onAudioFormat", "(IIZ)V")
    METHOD(audio_data, "onAudioData", "([BIJ)V")
    METHOD(audio_flush, "onAudioFlush", "()V")
    METHOD(volume, "onVolume", "(F)V")
    METHOD(show_pin, "onShowPin", "(Ljava/lang/String;)V")
    METHOD(client_paired, "onClientPaired", "(Ljava/lang/String;[B)V")
    METHOD(is_paired, "isClientPaired", "(Ljava/lang/String;)Z")
#undef METHOD
    g_java.listener = (*env)->NewGlobalRef(env, listener);
    return g_java.listener != NULL;
}

static void release_all(JNIEnv *env) {
    if (g_raop) {
        raop_destroy(g_raop);
        g_raop = NULL;
    }
    if (g_dnssd) {
        dnssd_destroy(g_dnssd);
        g_dnssd = NULL;
    }
    if (g_java.listener) {
        (*env)->DeleteGlobalRef(env, g_java.listener);
        g_java.listener = NULL;
    }
    g_port = 0;
}

/* Restituisce la porta in ascolto, oppure un numero negativo che indica il passo fallito. */
JNIEXPORT jint JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_start(JNIEnv *env, jobject thiz, jbyteArray jname, jbyteArray jaddress,
                                              jstring jkeyfile, jobject listener, jboolean debug,
                                              jboolean require_pin) {
    (void) thiz;
    if (g_raop) return -1;

    char name[64] = {0};
    char address[6];
    int name_len = (*env)->GetArrayLength(env, jname);
    if (name_len >= (int) sizeof(name) || (*env)->GetArrayLength(env, jaddress) != sizeof(address)) return -2;
    (*env)->GetByteArrayRegion(env, jname, 0, name_len, (jbyte *) name);
    (*env)->GetByteArrayRegion(env, jaddress, 0, sizeof(address), (jbyte *) address);

    char device_id[18];
    const unsigned char *a = (const unsigned char *) address;
    snprintf(device_id, sizeof(device_id), "%02x:%02x:%02x:%02x:%02x:%02x", a[0], a[1], a[2], a[3], a[4], a[5]);

    if (!cache_listener(env, listener)) return -3;

    int error = 0;
    g_dnssd = dnssd_init(name, name_len, address, sizeof(address), require_pin ? 1 : 0, &error);
    if (!g_dnssd || error) {
        release_all(env);
        return -4;
    }

    raop_callbacks_t callbacks;
    memset(&callbacks, 0, sizeof(callbacks));
    callbacks.conn_init = cb_conn_init;
    callbacks.conn_destroy = cb_conn_destroy;
    callbacks.conn_reset = cb_conn_reset;
    callbacks.conn_feedback = cb_conn_feedback;
    callbacks.audio_process = cb_audio_process;
    callbacks.video_process = cb_video_process;
    callbacks.audio_flush = cb_audio_flush;
    callbacks.video_flush = cb_video_flush;
    callbacks.video_pause = cb_video_pause;
    callbacks.video_resume = cb_video_resume;
    callbacks.video_reset = cb_video_reset;
    callbacks.video_set_codec_and_size = cb_video_set_codec_and_size;
    callbacks.audio_set_client_volume = cb_audio_set_client_volume;
    callbacks.audio_set_volume = cb_audio_set_volume;
    callbacks.audio_get_format = cb_audio_get_format;
    callbacks.report_client_request = cb_report_client_request;
    callbacks.mirror_video_running = cb_mirror_running;
    callbacks.display_pin = cb_display_pin;
    callbacks.register_client = cb_register_client;
    callbacks.check_register = cb_check_register;

    g_raop = raop_init(&callbacks);
    if (!g_raop) {
        release_all(env);
        return -5;
    }
    raop_set_log_callback(g_raop, cb_log, NULL);
    raop_set_log_level(g_raop, debug ? LOGGER_DEBUG : LOGGER_INFO);

    const char *keyfile = (*env)->GetStringUTFChars(env, jkeyfile, NULL);
    /* nohold = 1: un nuovo dispositivo subentra a quello collegato */
    int failed = raop_init2(g_raop, 1, device_id, keyfile);
    (*env)->ReleaseStringUTFChars(env, jkeyfile, keyfile);
    if (failed) {
        release_all(env);
        return -6;
    }

    raop_set_plist(g_raop, "width", 1920);
    raop_set_plist(g_raop, "height", 1080);
    raop_set_plist(g_raop, "refreshRate", 60);
    raop_set_plist(g_raop, "maxFPS", 30);
    if (require_pin) {
        raop_set_plist(g_raop, "pin", 0); /* 0: un PIN casuale diverso a ogni richiesta */
    }

    g_port = raop_get_port(g_raop);
    if (raop_start_httpd(g_raop, &g_port) < 0 || !g_port) {
        release_all(env);
        return -7;
    }
    raop_set_port(g_raop, g_port);
    raop_set_dnssd(g_raop, g_dnssd);

    if (dnssd_register_raop(g_dnssd, g_port) || dnssd_register_airplay(g_dnssd, g_port)) {
        release_all(env);
        return -8;
    }
    return g_port;
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_txtRecord(JNIEnv *env, jobject thiz, jboolean raop) {
    (void) thiz;
    if (!g_dnssd) return (*env)->NewByteArray(env, 0);
    int length = 0;
    const char *txt = raop ? dnssd_get_raop_txt(g_dnssd, &length) : dnssd_get_airplay_txt(g_dnssd, &length);
    return new_bytes(env, txt, length);
}

JNIEXPORT void JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_disconnectClients(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    if (g_raop) raop_remove_known_connections(g_raop);
}

/* Come fa uxplay.cpp dopo una connessione persa. Restituisce la porta (di norma la stessa). */
JNIEXPORT jint JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_restartServer(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    if (!g_raop) return -1;
    raop_stop_httpd(g_raop);
    raop_remove_known_connections(g_raop);
    unsigned short port = g_port;
    if (raop_start_httpd(g_raop, &port) < 0) {
        port = 0; /* porta occupata: se ne prende un'altra */
        if (raop_start_httpd(g_raop, &port) < 0) {
            LOGE("impossibile riavviare il server");
            return -1;
        }
    }
    g_port = port;
    raop_set_port(g_raop, g_port);
    return g_port;
}

JNIEXPORT jlong JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_localTimeNs(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    return (jlong) get_local_time();
}

JNIEXPORT void JNICALL
Java_io_github_ylzi91_fuocoariatv_NativeAirPlay_stop(JNIEnv *env, jobject thiz) {
    (void) thiz;
    release_all(env);
}
