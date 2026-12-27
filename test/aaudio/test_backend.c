#define _GNU_SOURCE
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include "portaudio.h"
#include "pa_hostapi.h"
PaError PaAndroidAAudio_Initialize(PaUtilHostApiRepresentation **, PaHostApiIndex);
PaUtilHostApiInitializer *paHostApiInitializers[] = { PaAndroidAAudio_Initialize, 0 };
extern float mock_last_output; extern atomic_long mock_frames_out; extern int mock_open_streams, mock_device;

#define CHECK(c) do { if (!(c)) { printf("FAIL line %d: %s\n", __LINE__, #c); exit(1); } } while (0)
static int usesSles;        /* recorded sound then starts a moment late */
static atomic_long frames; static atomic_int bad, finished; static int stopAfter;

static int cb(const void *in, void *out, unsigned long n, const PaStreamCallbackTimeInfo *t,
              PaStreamCallbackFlags f, void *u) {
    (void)t; (void)f; int mode = *(int *)u; /* bit0 input, bit1 output */
    if (mode & 1) for (unsigned long i = 0; i < n * 2; i++) if (((const float *)in)[i] != 0.25f && !(usesSles && ((const float *)in)[i] == 0.0f)) bad++;
    if (mode & 2) for (unsigned long i = 0; i < n * 2; i++) ((short *)out)[i] = 16384;
    if (n != 256) bad++;
    atomic_fetch_add(&frames, (long)n);
    return stopAfter && frames >= stopAfter ? paComplete : paContinue;
}
static void done(void *u) { (void)u; finished++; }

static void run(int mode) {
    PaStreamParameters in = {0, 2, paFloat32, 0.02, NULL}, out = {0, 2, paInt16, 0.02, NULL};
    PaStream *s;
    CHECK(Pa_OpenStream(&s, mode & 1 ? &in : NULL, mode & 2 ? &out : NULL, 48000, 256,
                        paNoFlag, cb, &mode) == paNoError);
    CHECK(Pa_SetStreamFinishedCallback(s, done) == paNoError);
    for (int round = 0; round < 2; round++) {       /* restart must work */
        frames = 0; finished = 0; bad = 0; stopAfter = 0;
        CHECK(Pa_StartStream(s) == paNoError);
        for (int i = 0; i < 500 && frames < 48000; i++) Pa_Sleep(5);
        CHECK(Pa_IsStreamActive(s) == 1);
        CHECK(Pa_StopStream(s) == paNoError);
        CHECK(Pa_IsStreamStopped(s) == 1 && Pa_IsStreamActive(s) == 0);
        CHECK(frames >= 48000 && bad == 0 && finished == 1);
        if (mode & 2) CHECK(mock_last_output == 0.5f);  /* int16 -> float conversion */
    }
    frames = 0; finished = 0; stopAfter = 4096;      /* callback ends the stream itself */
    CHECK(Pa_StartStream(s) == paNoError);
    for (int i = 0; i < 500 && Pa_IsStreamActive(s); i++) Pa_Sleep(5);
    CHECK(Pa_IsStreamActive(s) == 0 && finished == 1);
    CHECK(Pa_AbortStream(s) == paNoError);
    CHECK(Pa_CloseStream(s) == paNoError);
    CHECK(mock_open_streams == 0);
    printf("ok: %s\n", mode == 1 ? "record" : mode == 2 ? "playback" : "full duplex");
}

/* a stream that ends by itself must still be really stopped, not left recording */
static void endsByItself(void) {
    PaStreamParameters in = {0, 2, paFloat32, 0.02, NULL};
    PaStream *s; int mode = 1;
    CHECK(Pa_OpenStream(&s, &in, NULL, 48000, 256, paNoFlag, cb, &mode) == paNoError);
    frames = 0; stopAfter = 4096; bad = 0;
    CHECK(Pa_StartStream(s) == paNoError);
    for (int i = 0; i < 500 && Pa_IsStreamActive(s); i++) Pa_Sleep(5);
    CHECK(Pa_IsStreamActive(s) == 0);
    CHECK(Pa_StopStream(s) == paNoError);
    const long after = frames;
    Pa_Sleep(50);
    CHECK(frames == after);
    CHECK(Pa_CloseStream(s) == paNoError);
    printf("ok: ends by itself\n");
}

static void chosenDevice(const char *id, int expected) {
    PaStreamParameters out = {0, 2, paInt16, 0.02, NULL};
    PaStream *s; int mode = 2;
    if (id) setenv("AU_AAUDIO_OUTPUT", id, 1); else unsetenv("AU_AAUDIO_OUTPUT");
    CHECK(Pa_OpenStream(&s, NULL, &out, 48000, 256, paNoFlag, cb, &mode) == paNoError);
    CHECK(mock_device == expected);
    CHECK(Pa_CloseStream(s) == paNoError);
}

int main(void) {
    CHECK(Pa_Initialize() == paNoError);
    CHECK(Pa_GetDeviceCount() == 1 && Pa_GetDefaultOutputDevice() == 0);
    PaStreamParameters six = {0, 6, paFloat32, 0.02, NULL};
    CHECK(Pa_IsFormatSupported(NULL, &six, 48000) == paInvalidChannelCount);
    const char *sdk = getenv("MOCK_SDK");
    usesSles = sdk && atoi(sdk) < 27;
    run(2); run(1); run(3);
    endsByItself();
    if (!usesSles) {
        chosenDevice("7", 7); chosenDevice(NULL, 0); chosenDevice("99", 0);    /* 99 is gone */
        printf("ok: device choice\n");
    }
    CHECK(Pa_Terminate() == paNoError);
    return 0;
}
