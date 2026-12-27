/*
 * PortAudio host API for Android AAudio (callback streams only).
 *
 * Covers what Audacity uses: float/int playback, recording and full duplex
 * through a PortAudio callback. Blocking Read/Write is not implemented.
 * PortAudio sees one device. Which speaker or microphone it really is comes from
 * AU_AAUDIO_OUTPUT / AU_AAUDIO_INPUT (an Android device id), read at each open;
 * unset means Android decides.
 *
 * MIT licence, same as PortAudio.
 */
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <aaudio/AAudio.h>

#include "pa_allocation.h"
#include "pa_cpuload.h"
#include "pa_hostapi.h"
#include "pa_process.h"
#include "pa_stream.h"
#include "pa_util.h"

#if defined(__ANDROID_API__) && __ANDROID_API__ < 26
/* ------------------------------------------ builds that run on Android 7 ---
 * AAudio only exists from Android 8 (and was unreliable until 8.1), so a build
 * for older versions cannot link to it. The AAudio calls this driver makes are
 * then chosen while it runs: the real library from Android 8.1, and below that
 * the same calls on top of OpenSL ES. The code further down is the same either
 * way. Device selection is not available with OpenSL ES: Android decides which
 * speaker and microphone are used. */
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <SLES/OpenSLES_AndroidConfiguration.h>
#include <dlfcn.h>
#include <sys/system_properties.h>

#define SL_BUFFERS 4
#define SL_BURST 960                /* frames: 20 ms at 48 kHz */

typedef struct SlStream SlStream;
/* the driver's own callback, which is written for AAudio */
typedef AAudioStream_dataCallback SlDataCallback;

typedef struct {
    int32_t direction, rate, channels;
    SlDataCallback callback;
    void *userData;
} SlBuilder;

struct SlStream {
    SlBuilder cfg;
    SLObjectItf object;             /* player or recorder */
    SLPlayItf play;
    SLRecordItf record;
    SLAndroidSimpleBufferQueueItf queue;
    float *buffers;                 /* SL_BUFFERS * SL_BURST * channels */
    int next;                       /* buffer the next callback is about */
    pthread_mutex_t lock;           /* around the queue and `running` */
    int running;                    /* the callback still wants to be called */
    atomic_int started;             /* between requestStart and requestStop */
    float *ring;                    /* recording without a callback: kept for read() */
    uint32_t ringFrames;
    atomic_uint written, taken;     /* free-running frame counters */
};

static SLObjectItf slEngineObject, slMixObject;
static SLEngineItf slEngine;
static pthread_mutex_t slEngineLock = PTHREAD_MUTEX_INITIALIZER;

static int slEnsureEngine(void)
{
    pthread_mutex_lock(&slEngineLock);
    if (!slEngine) {
        SLEngineItf engine = NULL;
        if (slCreateEngine(&slEngineObject, 0, NULL, 0, NULL, NULL) == SL_RESULT_SUCCESS
            && (*slEngineObject)->Realize(slEngineObject, SL_BOOLEAN_FALSE) == SL_RESULT_SUCCESS
            && (*slEngineObject)->GetInterface(slEngineObject, SL_IID_ENGINE, &engine) == SL_RESULT_SUCCESS
            && (*engine)->CreateOutputMix(engine, &slMixObject, 0, NULL, NULL) == SL_RESULT_SUCCESS
            && (*slMixObject)->Realize(slMixObject, SL_BOOLEAN_FALSE) == SL_RESULT_SUCCESS)
            slEngine = engine;
    }
    pthread_mutex_unlock(&slEngineLock);
    return slEngine != NULL;
}

static float *slBuffer(SlStream *s, int i)
{
    return s->buffers + (size_t)i * SL_BURST * s->cfg.channels;
}

static SLuint32 slBytes(const SlStream *s)
{
    return (SLuint32)(sizeof(float) * SL_BURST * s->cfg.channels);
}

/* one buffer has been played: fill it again */
static void slPlayed(SLAndroidSimpleBufferQueueItf queue, void *context)
{
    SlStream *s = (SlStream *)context;
    pthread_mutex_lock(&s->lock);
    if (s->running) {
        float *data = slBuffer(s, s->next);
        const int32_t r = s->cfg.callback((AAudioStream *)s, s->cfg.userData, data, SL_BURST);
        /* on "stop" the last buffer is still played, and no more follow */
        if (r != 0 /* CONTINUE */)
            s->running = 0;
        (*queue)->Enqueue(queue, data, slBytes(s));
        s->next = (s->next + 1) % SL_BUFFERS;
    }
    pthread_mutex_unlock(&s->lock);
}

/* one buffer has been recorded */
static void slRecorded(SLAndroidSimpleBufferQueueItf queue, void *context)
{
    SlStream *s = (SlStream *)context;
    pthread_mutex_lock(&s->lock);
    if (s->running) {
        float *data = slBuffer(s, s->next);
        if (s->cfg.callback) {
            if (s->cfg.callback((AAudioStream *)s, s->cfg.userData, data, SL_BURST) != 0)
                s->running = 0;
        } else {
            const uint32_t w = atomic_load(&s->written);
            if (s->ringFrames - (w - atomic_load(&s->taken)) >= SL_BURST) {
                for (int i = 0; i < SL_BURST; ++i)
                    memcpy(s->ring + (size_t)((w + i) % s->ringFrames) * s->cfg.channels,
                           data + (size_t)i * s->cfg.channels, sizeof(float) * s->cfg.channels);
                atomic_store(&s->written, w + SL_BURST);
            }   /* else nobody is reading: drop it */
        }
        if (s->running)
            (*queue)->Enqueue(queue, data, slBytes(s));
        s->next = (s->next + 1) % SL_BUFFERS;
    }
    pthread_mutex_unlock(&s->lock);
}

static int32_t slCreateBuilder(SlBuilder **out)
{
    *out = (SlBuilder *)calloc(1, sizeof(SlBuilder));
    return *out ? 0 : -1;
}

static void slClose(SlStream *s)
{
    if (!s)
        return;
    if (s->object)
        (*s->object)->Destroy(s->object);   /* waits for a callback that is running */
    pthread_mutex_destroy(&s->lock);
    free(s->buffers);
    free(s->ring);
    free(s);
}

static int32_t slOpen(SlBuilder *b, SlStream **out)
{
    if (!slEnsureEngine())
        return -1;
    SlStream *s = (SlStream *)calloc(1, sizeof(SlStream));
    if (!s)
        return -1;
    s->cfg = *b;
    pthread_mutex_init(&s->lock, NULL);
    atomic_init(&s->written, 0);
    atomic_init(&s->taken, 0);
    atomic_init(&s->started, 0);
    s->buffers = (float *)calloc((size_t)SL_BUFFERS * SL_BURST * b->channels, sizeof(float));
    if (!s->buffers)
        goto fail;

    SLDataLocator_AndroidSimpleBufferQueue queueLocator =
        { SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, SL_BUFFERS };
    SLAndroidDataFormat_PCM_EX format = {
        SL_ANDROID_DATAFORMAT_PCM_EX, (SLuint32)b->channels, (SLuint32)b->rate * 1000,
        32, 32,
        b->channels == 1 ? SL_SPEAKER_FRONT_CENTER : SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT,
        SL_BYTEORDER_LITTLEENDIAN, SL_ANDROID_PCM_REPRESENTATION_FLOAT
    };
    const SLInterfaceID ids[2] = { SL_IID_ANDROIDSIMPLEBUFFERQUEUE, SL_IID_ANDROIDCONFIGURATION };
    const SLboolean required[2] = { SL_BOOLEAN_TRUE, SL_BOOLEAN_FALSE };
    const int input = b->direction == 1 /* AAUDIO_DIRECTION_INPUT */;

    if (input) {
        SLDataLocator_IODevice device = { SL_DATALOCATOR_IODEVICE, SL_IODEVICE_AUDIOINPUT,
                                          SL_DEFAULTDEVICEID_AUDIOINPUT, NULL };
        SLDataSource source = { &device, NULL };
        SLDataSink sink = { &queueLocator, &format };
        if ((*slEngine)->CreateAudioRecorder(slEngine, &s->object, &source, &sink, 2, ids, required)
            != SL_RESULT_SUCCESS)
            goto fail;
        SLAndroidConfigurationItf config;
        if ((*s->object)->GetInterface(s->object, SL_IID_ANDROIDCONFIGURATION, &config) == SL_RESULT_SUCCESS) {
            /* no automatic gain or noise suppression: this is an audio editor */
            const SLuint32 preset = SL_ANDROID_RECORDING_PRESET_VOICE_RECOGNITION;
            (*config)->SetConfiguration(config, SL_ANDROID_KEY_RECORDING_PRESET, &preset, sizeof(preset));
        }
    } else {
        SLDataLocator_OutputMix mix = { SL_DATALOCATOR_OUTPUTMIX, slMixObject };
        SLDataSource source = { &queueLocator, &format };
        SLDataSink sink = { &mix, NULL };
        if ((*slEngine)->CreateAudioPlayer(slEngine, &s->object, &source, &sink, 1, ids, required)
            != SL_RESULT_SUCCESS)
            goto fail;
    }
    if ((*s->object)->Realize(s->object, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS
        || (*s->object)->GetInterface(s->object, input ? SL_IID_RECORD : SL_IID_PLAY,
                                      input ? (void *)&s->record : (void *)&s->play) != SL_RESULT_SUCCESS
        || (*s->object)->GetInterface(s->object, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &s->queue) != SL_RESULT_SUCCESS
        || (*s->queue)->RegisterCallback(s->queue, input ? slRecorded : slPlayed, s) != SL_RESULT_SUCCESS)
        goto fail;

    if (input && !b->callback) {
        s->ringFrames = (uint32_t)b->rate;  /* a second */
        if (s->ringFrames < 4 * SL_BURST)
            s->ringFrames = 4 * SL_BURST;
        s->ring = (float *)calloc((size_t)s->ringFrames * b->channels, sizeof(float));
        if (!s->ring)
            goto fail;
    }
    *out = s;
    return 0;

fail:
    slClose(s);
    return -1;
}

static int32_t slStop(SlStream *s)
{
    pthread_mutex_lock(&s->lock);
    s->running = 0;             /* the callbacks now leave the queue alone */
    pthread_mutex_unlock(&s->lock);
    if (s->play)
        (*s->play)->SetPlayState(s->play, SL_PLAYSTATE_STOPPED);
    else
        (*s->record)->SetRecordState(s->record, SL_RECORDSTATE_STOPPED);
    (*s->queue)->Clear(s->queue);
    atomic_store(&s->started, 0);
    return 0;
}

static int32_t slStart(SlStream *s)
{
    slStop(s);
    pthread_mutex_lock(&s->lock);
    s->next = 0;
    s->running = 1;
    atomic_store(&s->taken, atomic_load(&s->written));
    memset(s->buffers, 0, (size_t)slBytes(s) * SL_BUFFERS);
    SLresult r = SL_RESULT_SUCCESS;
    for (int i = 0; i < SL_BUFFERS && r == SL_RESULT_SUCCESS; ++i)
        r = (*s->queue)->Enqueue(s->queue, slBuffer(s, i), slBytes(s));
    if (r == SL_RESULT_SUCCESS)
        r = s->play ? (*s->play)->SetPlayState(s->play, SL_PLAYSTATE_PLAYING)
                    : (*s->record)->SetRecordState(s->record, SL_RECORDSTATE_RECORDING);
    if (r != SL_RESULT_SUCCESS)
        s->running = 0;
    atomic_store(&s->started, r == SL_RESULT_SUCCESS);
    pthread_mutex_unlock(&s->lock);
    return r == SL_RESULT_SUCCESS ? 0 : -1;
}

/* never waits: gives what has been recorded so far */
static int32_t slRead(SlStream *s, void *data, int32_t frames)
{
    const uint32_t t = atomic_load(&s->taken);
    uint32_t n = atomic_load(&s->written) - t;
    if (!s->ring)
        return 0;
    if (n > (uint32_t)frames)
        n = (uint32_t)frames;
    for (uint32_t i = 0; i < n; ++i)
        memcpy((float *)data + (size_t)i * s->cfg.channels,
               s->ring + (size_t)((t + i) % s->ringFrames) * s->cfg.channels,
               sizeof(float) * s->cfg.channels);
    atomic_store(&s->taken, t + n);
    return (int32_t)n;
}

#define SL_B(b) ((SlBuilder *)(b))
#define SL_S(s) ((SlStream *)(s))

/* every call the driver makes; `real` is libaaudio's, when that is in use */
static struct {
    aaudio_result_t (*createStreamBuilder)(AAudioStreamBuilder **b);
    const char *(*convertResultToText)(aaudio_result_t r);
    void (*Builder_setDirection)(AAudioStreamBuilder *b, aaudio_direction_t v);
    void (*Builder_setSampleRate)(AAudioStreamBuilder *b, int32_t v);
    void (*Builder_setChannelCount)(AAudioStreamBuilder *b, int32_t v);
    void (*Builder_setFormat)(AAudioStreamBuilder *b, aaudio_format_t v);
    void (*Builder_setSharingMode)(AAudioStreamBuilder *b, aaudio_sharing_mode_t v);
    void (*Builder_setPerformanceMode)(AAudioStreamBuilder *b, aaudio_performance_mode_t v);
    void (*Builder_setInputPreset)(AAudioStreamBuilder *b, aaudio_input_preset_t v);
    void (*Builder_setDeviceId)(AAudioStreamBuilder *b, int32_t v);
    void (*Builder_setDataCallback)(AAudioStreamBuilder *b, AAudioStream_dataCallback f, void *u);
    void (*Builder_setErrorCallback)(AAudioStreamBuilder *b, AAudioStream_errorCallback f, void *u);
    aaudio_result_t (*Builder_openStream)(AAudioStreamBuilder *b, AAudioStream **out);
    aaudio_result_t (*Builder_delete)(AAudioStreamBuilder *b);
    aaudio_format_t (*Stream_getFormat)(AAudioStream *s);
    int32_t (*Stream_getChannelCount)(AAudioStream *s);
    int32_t (*Stream_getSampleRate)(AAudioStream *s);
    int32_t (*Stream_getBufferSizeInFrames)(AAudioStream *s);
    int32_t (*Stream_getXRunCount)(AAudioStream *s);
    aaudio_stream_state_t (*Stream_getState)(AAudioStream *s);
    aaudio_result_t (*Stream_waitForStateChange)(AAudioStream *s, aaudio_stream_state_t from, aaudio_stream_state_t *to, int64_t ns);
    aaudio_result_t (*Stream_requestStart)(AAudioStream *s);
    aaudio_result_t (*Stream_requestStop)(AAudioStream *s);
    aaudio_result_t (*Stream_read)(AAudioStream *s, void *d, int32_t n, int64_t ns);
    aaudio_result_t (*Stream_close)(AAudioStream *s);
} real;
static int useAAudio;

static void chooseBackend(void)
{
    char version[PROP_VALUE_MAX] = "";
    useAAudio = 0;
    if (__system_property_get("ro.build.version.sdk", version) <= 0 || atoi(version) < 27)
        return;
    void *library = dlopen("libaaudio.so", RTLD_NOW | RTLD_LOCAL);
    if (!library)
        return;
    int complete = 1;
#define LOAD(field, symbol) \
    do { *(void **)&real.field = dlsym(library, symbol); complete &= real.field != NULL; } while (0)
    LOAD(createStreamBuilder, "AAudio_createStreamBuilder");
    LOAD(convertResultToText, "AAudio_convertResultToText");
    LOAD(Builder_setDirection, "AAudioStreamBuilder_setDirection");
    LOAD(Builder_setSampleRate, "AAudioStreamBuilder_setSampleRate");
    LOAD(Builder_setChannelCount, "AAudioStreamBuilder_setChannelCount");
    LOAD(Builder_setFormat, "AAudioStreamBuilder_setFormat");
    LOAD(Builder_setSharingMode, "AAudioStreamBuilder_setSharingMode");
    LOAD(Builder_setPerformanceMode, "AAudioStreamBuilder_setPerformanceMode");
    LOAD(Builder_setDeviceId, "AAudioStreamBuilder_setDeviceId");
    LOAD(Builder_setDataCallback, "AAudioStreamBuilder_setDataCallback");
    LOAD(Builder_setErrorCallback, "AAudioStreamBuilder_setErrorCallback");
    LOAD(Builder_openStream, "AAudioStreamBuilder_openStream");
    LOAD(Builder_delete, "AAudioStreamBuilder_delete");
    LOAD(Stream_getFormat, "AAudioStream_getFormat");
    LOAD(Stream_getChannelCount, "AAudioStream_getChannelCount");
    LOAD(Stream_getSampleRate, "AAudioStream_getSampleRate");
    LOAD(Stream_getBufferSizeInFrames, "AAudioStream_getBufferSizeInFrames");
    LOAD(Stream_getXRunCount, "AAudioStream_getXRunCount");
    LOAD(Stream_getState, "AAudioStream_getState");
    LOAD(Stream_waitForStateChange, "AAudioStream_waitForStateChange");
    LOAD(Stream_requestStart, "AAudioStream_requestStart");
    LOAD(Stream_requestStop, "AAudioStream_requestStop");
    LOAD(Stream_read, "AAudioStream_read");
    LOAD(Stream_close, "AAudioStream_close");
#undef LOAD
    /* only from Android 9; without it the recording preset is left alone */
    *(void **)&real.Builder_setInputPreset = dlsym(library, "AAudioStreamBuilder_setInputPreset");
    useAAudio = complete;
}

static aaudio_result_t aw_createStreamBuilder(AAudioStreamBuilder **b)
{
    if (useAAudio)
        return real.createStreamBuilder(b);
    return slCreateBuilder((SlBuilder **)b);
}

static const char *aw_convertResultToText(aaudio_result_t r)
{
    if (useAAudio)
        return real.convertResultToText(r);
    (void)r;
    return "OpenSL ES could not do that";
}

static void aw_Builder_setDirection(AAudioStreamBuilder *b, aaudio_direction_t v)
{
    if (useAAudio) {
        real.Builder_setDirection(b, v);
        return;
    }
    SL_B(b)->direction = v;
}

static void aw_Builder_setSampleRate(AAudioStreamBuilder *b, int32_t v)
{
    if (useAAudio) {
        real.Builder_setSampleRate(b, v);
        return;
    }
    SL_B(b)->rate = v;
}

static void aw_Builder_setChannelCount(AAudioStreamBuilder *b, int32_t v)
{
    if (useAAudio) {
        real.Builder_setChannelCount(b, v);
        return;
    }
    SL_B(b)->channels = v;
}

static void aw_Builder_setFormat(AAudioStreamBuilder *b, aaudio_format_t v)
{
    if (useAAudio) {
        real.Builder_setFormat(b, v);
        return;
    }
    (void)b;
    (void)v;
}

static void aw_Builder_setSharingMode(AAudioStreamBuilder *b, aaudio_sharing_mode_t v)
{
    if (useAAudio) {
        real.Builder_setSharingMode(b, v);
        return;
    }
    (void)b;
    (void)v;
}

static void aw_Builder_setPerformanceMode(AAudioStreamBuilder *b, aaudio_performance_mode_t v)
{
    if (useAAudio) {
        real.Builder_setPerformanceMode(b, v);
        return;
    }
    (void)b;
    (void)v;
}

static void aw_Builder_setInputPreset(AAudioStreamBuilder *b, aaudio_input_preset_t v)
{
    if (useAAudio) {
        if (real.Builder_setInputPreset)
            real.Builder_setInputPreset(b, v);
        return;
    }
    (void)b;
    (void)v;
}

static void aw_Builder_setDeviceId(AAudioStreamBuilder *b, int32_t v)
{
    if (useAAudio) {
        real.Builder_setDeviceId(b, v);
        return;
    }
    (void)b;
    (void)v;
}

static void aw_Builder_setDataCallback(AAudioStreamBuilder *b, AAudioStream_dataCallback f, void *u)
{
    if (useAAudio) {
        real.Builder_setDataCallback(b, f, u);
        return;
    }
    SL_B(b)->callback = (SlDataCallback)f; SL_B(b)->userData = u;
}

static void aw_Builder_setErrorCallback(AAudioStreamBuilder *b, AAudioStream_errorCallback f, void *u)
{
    if (useAAudio) {
        real.Builder_setErrorCallback(b, f, u);
        return;
    }
    (void)b;
    (void)f; (void)u;
}

static aaudio_result_t aw_Builder_openStream(AAudioStreamBuilder *b, AAudioStream **out)
{
    if (useAAudio)
        return real.Builder_openStream(b, out);
    return slOpen(SL_B(b), (SlStream **)out);
}

static aaudio_result_t aw_Builder_delete(AAudioStreamBuilder *b)
{
    if (useAAudio)
        return real.Builder_delete(b);
    return (free(b), 0);
}

static aaudio_format_t aw_Stream_getFormat(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getFormat(s);
    (void)s;
    return AAUDIO_FORMAT_PCM_FLOAT;
}

static int32_t aw_Stream_getChannelCount(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getChannelCount(s);
    return SL_S(s)->cfg.channels;
}

static int32_t aw_Stream_getSampleRate(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getSampleRate(s);
    return SL_S(s)->cfg.rate;
}

static int32_t aw_Stream_getBufferSizeInFrames(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getBufferSizeInFrames(s);
    (void)s;
    return SL_BUFFERS * SL_BURST;
}

static int32_t aw_Stream_getXRunCount(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getXRunCount(s);
    (void)s;
    return 0;
}

static aaudio_stream_state_t aw_Stream_getState(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_getState(s);
    return atomic_load(&SL_S(s)->started) ? AAUDIO_STREAM_STATE_STARTED : AAUDIO_STREAM_STATE_STOPPED;
}

static aaudio_result_t aw_Stream_waitForStateChange(AAudioStream *s, aaudio_stream_state_t from, aaudio_stream_state_t *to, int64_t ns)
{
    if (useAAudio)
        return real.Stream_waitForStateChange(s, from, to, ns);
    (void)s;
    (void)from;
    (void)ns;
    return -1;
}

static aaudio_result_t aw_Stream_requestStart(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_requestStart(s);
    return slStart(SL_S(s));
}

static aaudio_result_t aw_Stream_requestStop(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_requestStop(s);
    return slStop(SL_S(s));
}

static aaudio_result_t aw_Stream_read(AAudioStream *s, void *d, int32_t n, int64_t ns)
{
    if (useAAudio)
        return real.Stream_read(s, d, n, ns);
    (void)ns;
    return slRead(SL_S(s), d, n);
}

static aaudio_result_t aw_Stream_close(AAudioStream *s)
{
    if (useAAudio)
        return real.Stream_close(s);
    return (slClose(SL_S(s)), 0);
}

#define AAudio_createStreamBuilder aw_createStreamBuilder
#define AAudio_convertResultToText aw_convertResultToText
#define AAudioStreamBuilder_setDirection aw_Builder_setDirection
#define AAudioStreamBuilder_setSampleRate aw_Builder_setSampleRate
#define AAudioStreamBuilder_setChannelCount aw_Builder_setChannelCount
#define AAudioStreamBuilder_setFormat aw_Builder_setFormat
#define AAudioStreamBuilder_setSharingMode aw_Builder_setSharingMode
#define AAudioStreamBuilder_setPerformanceMode aw_Builder_setPerformanceMode
#define AAudioStreamBuilder_setInputPreset aw_Builder_setInputPreset
#define AAudioStreamBuilder_setDeviceId aw_Builder_setDeviceId
#define AAudioStreamBuilder_setDataCallback aw_Builder_setDataCallback
#define AAudioStreamBuilder_setErrorCallback aw_Builder_setErrorCallback
#define AAudioStreamBuilder_openStream aw_Builder_openStream
#define AAudioStreamBuilder_delete aw_Builder_delete
#define AAudioStream_getFormat aw_Stream_getFormat
#define AAudioStream_getChannelCount aw_Stream_getChannelCount
#define AAudioStream_getSampleRate aw_Stream_getSampleRate
#define AAudioStream_getBufferSizeInFrames aw_Stream_getBufferSizeInFrames
#define AAudioStream_getXRunCount aw_Stream_getXRunCount
#define AAudioStream_getState aw_Stream_getState
#define AAudioStream_waitForStateChange aw_Stream_waitForStateChange
#define AAudioStream_requestStart aw_Stream_requestStart
#define AAudioStream_requestStop aw_Stream_requestStop
#define AAudioStream_read aw_Stream_read
#define AAudioStream_close aw_Stream_close
#endif /* __ANDROID_API__ < 26 */


#define AA_MAX_CHANNELS 2
#define AA_DEFAULT_RATE 48000.0
#define AA_SCRATCH_FRAMES 8192
#define AA_STATE_TIMEOUT_NS (2LL * 1000 * 1000 * 1000)

typedef struct {
    PaUtilHostApiRepresentation inherited;
    PaUtilStreamInterface callbackStreamInterface;
    PaUtilAllocationGroup *allocations;
} PaAAudioHostApi;

typedef struct {
    PaUtilStreamRepresentation streamRepresentation;
    PaUtilCpuLoadMeasurer cpuLoadMeasurer;
    PaUtilBufferProcessor bufferProcessor;

    AAudioStream *input;
    AAudioStream *output;
    int inputChannels;
    int outputChannels;
    double sampleRate;
    float *inputScratch;          /* AA_SCRATCH_FRAMES * inputChannels */

    atomic_int active;            /* callback is still producing/consuming */
    int started;                  /* between Start and Stop/Abort */
    int32_t lastXRuns;
} PaAAudioStream;

/* ------------------------------------------------------------------ helpers */

static double aaNow(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static PaError aaError(aaudio_result_t result)
{
    PaUtil_SetLastHostErrorInfo(paInDevelopment, result, AAudio_convertResultToText(result));
    return paUnanticipatedHostError;
}

static void aaFinished(PaAAudioStream *s)
{
    if (atomic_exchange(&s->active, 0) && s->streamRepresentation.streamFinishedCallback)
        s->streamRepresentation.streamFinishedCallback(s->streamRepresentation.userData);
}

/* ----------------------------------------------------------- audio callback */

/* Runs `frames` frames through PortAudio. Either pointer may be NULL.
 * `output` is host output (interleaved float). */
static int aaProcess(PaAAudioStream *s, const float *input, float *output,
                     int32_t frames, PaStreamCallbackFlags flags)
{
    PaStreamCallbackTimeInfo timeInfo;
    int callbackResult = paContinue;
    const double now = aaNow();

    timeInfo.currentTime = now;
    timeInfo.inputBufferAdcTime = s->input ? now - s->streamRepresentation.streamInfo.inputLatency : 0;
    timeInfo.outputBufferDacTime = s->output ? now + s->streamRepresentation.streamInfo.outputLatency : 0;

    PaUtil_BeginCpuLoadMeasurement(&s->cpuLoadMeasurer);
    PaUtil_BeginBufferProcessing(&s->bufferProcessor, &timeInfo, flags);

    if (s->inputChannels > 0) {
        PaUtil_SetInputFrameCount(&s->bufferProcessor, frames);
        PaUtil_SetInterleavedInputChannels(&s->bufferProcessor, 0, (void *)input, s->inputChannels);
    }
    if (s->outputChannels > 0) {
        PaUtil_SetOutputFrameCount(&s->bufferProcessor, frames);
        PaUtil_SetInterleavedOutputChannels(&s->bufferProcessor, 0, output, s->outputChannels);
    }

    const unsigned long processed = PaUtil_EndBufferProcessing(&s->bufferProcessor, &callbackResult);
    PaUtil_EndCpuLoadMeasurement(&s->cpuLoadMeasurer, processed);
    return callbackResult;
}

static aaudio_data_callback_result_t aaDataCallback(AAudioStream *stream, void *userData,
                                                    void *audioData, int32_t numFrames)
{
    PaAAudioStream *s = (PaAAudioStream *)userData;
    PaStreamCallbackFlags flags = 0;
    int result = paContinue;

    const int32_t xruns = AAudioStream_getXRunCount(stream);
    if (xruns > s->lastXRuns) {
        flags |= (stream == s->output) ? paOutputUnderflow : paInputOverflow;
        s->lastXRuns = xruns;
    }

    if (!atomic_load(&s->active)) {
        if (stream == s->output)
            memset(audioData, 0, sizeof(float) * (size_t)numFrames * (size_t)s->outputChannels);
        return AAUDIO_CALLBACK_RESULT_STOP;
    }

    if (stream == s->output && s->input) {
        /* Full duplex: the output clock drives, input is polled without blocking. */
        int32_t done = 0;
        while (done < numFrames && result == paContinue) {
            int32_t chunk = numFrames - done;
            if (chunk > AA_SCRATCH_FRAMES)
                chunk = AA_SCRATCH_FRAMES;

            aaudio_result_t got = AAudioStream_read(s->input, s->inputScratch, chunk, 0);
            if (got < 0)
                got = 0;
            if (got < chunk) {
                memset(s->inputScratch + (size_t)got * s->inputChannels, 0,
                       sizeof(float) * (size_t)(chunk - got) * (size_t)s->inputChannels);
                flags |= paInputUnderflow;
            }
            result = aaProcess(s, s->inputScratch,
                               (float *)audioData + (size_t)done * s->outputChannels, chunk, flags);
            done += chunk;
        }
        if (done < numFrames)
            memset((float *)audioData + (size_t)done * s->outputChannels, 0,
                   sizeof(float) * (size_t)(numFrames - done) * (size_t)s->outputChannels);
    } else if (stream == s->output) {
        result = aaProcess(s, NULL, (float *)audioData, numFrames, flags);
    } else {
        result = aaProcess(s, (const float *)audioData, NULL, numFrames, flags);
    }

    if (result == paContinue)
        return AAUDIO_CALLBACK_RESULT_CONTINUE;

    aaFinished(s);
    return AAUDIO_CALLBACK_RESULT_STOP;
}

/* Device unplugged or rerouted. The stream cannot be reopened from here; mark it
 * inactive so the application notices and reopens. */
static void aaErrorCallback(AAudioStream *stream, void *userData, aaudio_result_t error)
{
    (void)stream;
    (void)error;
    aaFinished((PaAAudioStream *)userData);
}

/* ------------------------------------------------------------- stream setup */

static int32_t aaChosenDevice(aaudio_direction_t direction)
{
    const char *id = getenv(direction == AAUDIO_DIRECTION_INPUT ? "AU_AAUDIO_INPUT"
                                                                 : "AU_AAUDIO_OUTPUT");
    return id ? (int32_t)atoi(id) : 0;
}

static PaError aaOpen(PaAAudioStream *s, aaudio_direction_t direction, int channels,
                      double sampleRate, int useCallback, AAudioStream **out)
{
    AAudioStreamBuilder *builder = NULL;
    aaudio_result_t r = AAudio_createStreamBuilder(&builder);
    if (r != AAUDIO_OK)
        return aaError(r);

    AAudioStreamBuilder_setDirection(builder, direction);
    AAudioStreamBuilder_setSampleRate(builder, (int32_t)(sampleRate + 0.5));
    AAudioStreamBuilder_setChannelCount(builder, channels);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    if (direction == AAUDIO_DIRECTION_INPUT)
        /* No automatic gain or noise suppression: this is an audio editor. */
        AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_VOICE_RECOGNITION);
    if (useCallback) {
        AAudioStreamBuilder_setDataCallback(builder, aaDataCallback, s);
        AAudioStreamBuilder_setErrorCallback(builder, aaErrorCallback, s);
    }

    const int32_t device = aaChosenDevice(direction);
    if (device > 0)
        AAudioStreamBuilder_setDeviceId(builder, device);

    r = AAudioStreamBuilder_openStream(builder, out);
    if (r != AAUDIO_OK && device > 0) {
        /* unplugged in the meantime: take whatever Android offers */
        AAudioStreamBuilder_setDeviceId(builder, 0 /* AAUDIO_UNSPECIFIED */);
        r = AAudioStreamBuilder_openStream(builder, out);
    }
    AAudioStreamBuilder_delete(builder);
    if (r != AAUDIO_OK) {
        *out = NULL;
        return aaError(r);
    }
    if (AAudioStream_getFormat(*out) != AAUDIO_FORMAT_PCM_FLOAT
        || AAudioStream_getChannelCount(*out) != channels)
        return paSampleFormatNotSupported;
    if (AAudioStream_getSampleRate(*out) != (int32_t)(sampleRate + 0.5))
        return paInvalidSampleRate;
    return paNoError;
}

static PaError aaCheckParameters(const PaStreamParameters *p)
{
    if (!p)
        return paNoError;
    if (p->device != 0)
        return paInvalidDevice;
    if (p->channelCount < 1 || p->channelCount > AA_MAX_CHANNELS)
        return paInvalidChannelCount;
    if (p->sampleFormat & paCustomFormat)
        return paSampleFormatNotSupported;
    if (p->hostApiSpecificStreamInfo)
        return paIncompatibleHostApiSpecificStreamInfo;
    return paNoError;
}

static PaError IsFormatSupported(struct PaUtilHostApiRepresentation *hostApi,
                                 const PaStreamParameters *in, const PaStreamParameters *out,
                                 double sampleRate)
{
    (void)hostApi;
    PaError err = aaCheckParameters(in);
    if (err == paNoError)
        err = aaCheckParameters(out);
    if (err != paNoError)
        return err;
    if (sampleRate < 8000.0 || sampleRate > 192000.0)
        return paInvalidSampleRate;
    return paFormatIsSupported;
}

static void aaDestroy(PaAAudioStream *s)
{
    if (s->output)
        AAudioStream_close(s->output);
    if (s->input)
        AAudioStream_close(s->input);
    if (s->inputScratch)
        PaUtil_FreeMemory(s->inputScratch);
}

static PaError OpenStream(struct PaUtilHostApiRepresentation *hostApi, PaStream **stream,
                          const PaStreamParameters *in, const PaStreamParameters *out,
                          double sampleRate, unsigned long framesPerCallback,
                          PaStreamFlags streamFlags, PaStreamCallback *callback, void *userData)
{
    PaAAudioHostApi *aa = (PaAAudioHostApi *)hostApi;
    PaError err;

    if (!callback)
        return paCanNotReadFromACallbackStream; /* blocking I/O unsupported */
    if (streamFlags & paPlatformSpecificFlags)
        return paInvalidFlag;
    if ((err = aaCheckParameters(in)) != paNoError)
        return err;
    if ((err = aaCheckParameters(out)) != paNoError)
        return err;

    PaAAudioStream *s = (PaAAudioStream *)PaUtil_AllocateMemory(sizeof(PaAAudioStream));
    if (!s)
        return paInsufficientMemory;
    memset(s, 0, sizeof(*s));
    s->inputChannels = in ? in->channelCount : 0;
    s->outputChannels = out ? out->channelCount : 0;
    s->sampleRate = sampleRate;
    atomic_init(&s->active, 0);

    if (out)
        err = aaOpen(s, AAUDIO_DIRECTION_OUTPUT, s->outputChannels, sampleRate, 1, &s->output);
    if (err == paNoError && in)
        err = aaOpen(s, AAUDIO_DIRECTION_INPUT, s->inputChannels, sampleRate, out == NULL, &s->input);
    if (err == paNoError && in && out) {
        s->inputScratch = (float *)PaUtil_AllocateMemory(
            (long)(sizeof(float) * AA_SCRATCH_FRAMES * s->inputChannels));
        if (!s->inputScratch)
            err = paInsufficientMemory;
    }
    if (err != paNoError)
        goto fail;

    PaUtil_InitializeStreamRepresentation(&s->streamRepresentation,
                                          &aa->callbackStreamInterface, callback, userData);
    PaUtil_InitializeCpuLoadMeasurer(&s->cpuLoadMeasurer, sampleRate);

    err = PaUtil_InitializeBufferProcessor(&s->bufferProcessor,
              s->inputChannels, in ? in->sampleFormat : paFloat32, paFloat32,
              s->outputChannels, out ? out->sampleFormat : paFloat32, paFloat32,
              sampleRate, streamFlags, framesPerCallback,
              0, paUtilUnknownHostBufferSize, callback, userData);
    if (err != paNoError)
        goto fail;

    s->streamRepresentation.streamInfo.sampleRate = sampleRate;
    s->streamRepresentation.streamInfo.inputLatency = s->input
        ? (AAudioStream_getBufferSizeInFrames(s->input)
           + PaUtil_GetBufferProcessorInputLatencyFrames(&s->bufferProcessor)) / sampleRate
        : 0.0;
    s->streamRepresentation.streamInfo.outputLatency = s->output
        ? (AAudioStream_getBufferSizeInFrames(s->output)
           + PaUtil_GetBufferProcessorOutputLatencyFrames(&s->bufferProcessor)) / sampleRate
        : 0.0;

    *stream = (PaStream *)s;
    return paNoError;

fail:
    aaDestroy(s);
    PaUtil_FreeMemory(s);
    return err;
}

/* --------------------------------------------------------- stream interface */

static void aaStopOne(AAudioStream *stream)
{
    if (!stream)
        return;
    aaudio_stream_state_t state = AAudioStream_getState(stream);
    if (state != AAUDIO_STREAM_STATE_STOPPING && state != AAUDIO_STREAM_STATE_STOPPED)
        AAudioStream_requestStop(stream);

    for (int i = 0; i < 4; ++i) {
        state = AAudioStream_getState(stream);
        if (state == AAUDIO_STREAM_STATE_STOPPED || state == AAUDIO_STREAM_STATE_DISCONNECTED)
            return;
        aaudio_stream_state_t next = state;
        if (AAudioStream_waitForStateChange(stream, state, &next, AA_STATE_TIMEOUT_NS) != AAUDIO_OK)
            return;
    }
}

static PaError CloseStream(PaStream *stream)
{
    PaAAudioStream *s = (PaAAudioStream *)stream;
    atomic_store(&s->active, 0);
    aaDestroy(s);
    PaUtil_TerminateBufferProcessor(&s->bufferProcessor);
    PaUtil_TerminateStreamRepresentation(&s->streamRepresentation);
    PaUtil_FreeMemory(s);
    return paNoError;
}

static PaError StartStream(PaStream *stream)
{
    PaAAudioStream *s = (PaAAudioStream *)stream;
    PaUtil_ResetBufferProcessor(&s->bufferProcessor);
    s->lastXRuns = 0;
    atomic_store(&s->active, 1);

    aaudio_result_t r = AAUDIO_OK;
    if (s->input)
        r = AAudioStream_requestStart(s->input);
    if (r == AAUDIO_OK && s->output)
        r = AAudioStream_requestStart(s->output);
    if (r != AAUDIO_OK) {
        atomic_store(&s->active, 0);
        aaStopOne(s->input);
        return aaError(r);
    }
    s->started = 1;
    return paNoError;
}

static PaError StopStream(PaStream *stream)
{
    PaAAudioStream *s = (PaAAudioStream *)stream;
    aaStopOne(s->output);
    aaStopOne(s->input);
    aaFinished(s);
    s->started = 0;
    return paNoError;
}

static PaError AbortStream(PaStream *stream)
{
    PaAAudioStream *s = (PaAAudioStream *)stream;
    aaFinished(s); /* callback writes silence from now on */
    aaStopOne(s->output);
    aaStopOne(s->input);
    s->started = 0;
    return paNoError;
}

static PaError IsStreamStopped(PaStream *stream)
{
    return !((PaAAudioStream *)stream)->started;
}

static PaError IsStreamActive(PaStream *stream)
{
    return atomic_load(&((PaAAudioStream *)stream)->active);
}

static PaTime GetStreamTime(PaStream *stream)
{
    (void)stream;
    return aaNow();
}

static double GetStreamCpuLoad(PaStream *stream)
{
    return PaUtil_GetCpuLoad(&((PaAAudioStream *)stream)->cpuLoadMeasurer);
}

/* ----------------------------------------------------------------- host api */

static void Terminate(struct PaUtilHostApiRepresentation *hostApi)
{
    PaAAudioHostApi *aa = (PaAAudioHostApi *)hostApi;
    if (aa->allocations) {
        PaUtil_FreeAllAllocations(aa->allocations);
        PaUtil_DestroyAllocationGroup(aa->allocations);
    }
    PaUtil_FreeMemory(aa);
}

PaError PaAndroidAAudio_Initialize(PaUtilHostApiRepresentation **hostApi, PaHostApiIndex index)
{
    PaAAudioHostApi *aa = (PaAAudioHostApi *)PaUtil_AllocateMemory(sizeof(PaAAudioHostApi));
    if (!aa)
        return paInsufficientMemory;
    memset(aa, 0, sizeof(*aa));

#if defined(__ANDROID_API__) && __ANDROID_API__ < 26
    chooseBackend();
#endif

    aa->allocations = PaUtil_CreateAllocationGroup();
    if (!aa->allocations)
        goto fail;

    PaDeviceInfo **infos = (PaDeviceInfo **)PaUtil_GroupAllocateMemory(aa->allocations, sizeof(PaDeviceInfo *));
    PaDeviceInfo *device = (PaDeviceInfo *)PaUtil_GroupAllocateMemory(aa->allocations, sizeof(PaDeviceInfo));
    if (!infos || !device)
        goto fail;

    memset(device, 0, sizeof(*device));
    device->structVersion = 2;
    device->name = "Android audio";
    device->hostApi = index;
    device->maxInputChannels = AA_MAX_CHANNELS;
    device->maxOutputChannels = AA_MAX_CHANNELS;
    device->defaultSampleRate = AA_DEFAULT_RATE;
    device->defaultLowInputLatency = 0.02;
    device->defaultLowOutputLatency = 0.02;
    device->defaultHighInputLatency = 0.1;
    device->defaultHighOutputLatency = 0.1;
    infos[0] = device;

    *hostApi = &aa->inherited;
    (*hostApi)->info.structVersion = 1;
    (*hostApi)->info.type = paInDevelopment; /* PortAudio has no AAudio type id */
    (*hostApi)->info.name = "AAudio";
    (*hostApi)->info.deviceCount = 1;
    (*hostApi)->info.defaultInputDevice = 0;
    (*hostApi)->info.defaultOutputDevice = 0;
    (*hostApi)->deviceInfos = infos;
    (*hostApi)->Terminate = Terminate;
    (*hostApi)->OpenStream = OpenStream;
    (*hostApi)->IsFormatSupported = IsFormatSupported;

    PaUtil_InitializeStreamInterface(&aa->callbackStreamInterface,
        CloseStream, StartStream, StopStream, AbortStream, IsStreamStopped, IsStreamActive,
        GetStreamTime, GetStreamCpuLoad,
        PaUtil_DummyRead, PaUtil_DummyWrite,
        PaUtil_DummyGetReadAvailable, PaUtil_DummyGetWriteAvailable);
    return paNoError;

fail:
    Terminate(&aa->inherited);
    return paInsufficientMemory;
}
