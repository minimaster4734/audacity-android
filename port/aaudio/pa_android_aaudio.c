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
