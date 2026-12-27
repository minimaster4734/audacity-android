/* TEST DOUBLE ONLY. Minimal subset of the NDK's <aaudio/AAudio.h>, so the
 * backend's logic can run on a desktop. The real NDK header is what the
 * Android build compiles against. */
#pragma once
#include <stdint.h>
typedef int32_t aaudio_result_t, aaudio_direction_t, aaudio_format_t, aaudio_sharing_mode_t,
    aaudio_performance_mode_t, aaudio_data_callback_result_t, aaudio_stream_state_t,
    aaudio_input_preset_t;
enum { AAUDIO_OK = 0 };
enum { AAUDIO_DIRECTION_OUTPUT = 0, AAUDIO_DIRECTION_INPUT = 1 };
enum { AAUDIO_FORMAT_PCM_FLOAT = 2 };
enum { AAUDIO_SHARING_MODE_SHARED = 1 };
enum { AAUDIO_PERFORMANCE_MODE_LOW_LATENCY = 12 };
enum { AAUDIO_INPUT_PRESET_VOICE_RECOGNITION = 6 };
enum { AAUDIO_CALLBACK_RESULT_CONTINUE = 0, AAUDIO_CALLBACK_RESULT_STOP = 1 };
enum { AAUDIO_STREAM_STATE_OPEN = 2, AAUDIO_STREAM_STATE_STARTED = 4,
       AAUDIO_STREAM_STATE_STOPPING = 9, AAUDIO_STREAM_STATE_STOPPED = 10,
       AAUDIO_STREAM_STATE_DISCONNECTED = 13 };
typedef struct AAudioStream AAudioStream;
typedef struct AAudioStreamBuilder AAudioStreamBuilder;
typedef aaudio_data_callback_result_t (*AAudioStream_dataCallback)(AAudioStream *, void *, void *, int32_t);
typedef void (*AAudioStream_errorCallback)(AAudioStream *, void *, aaudio_result_t);
const char *AAudio_convertResultToText(aaudio_result_t);
aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder **);
void AAudioStreamBuilder_setDeviceId(AAudioStreamBuilder *, int32_t);
void AAudioStreamBuilder_setDirection(AAudioStreamBuilder *, aaudio_direction_t);
void AAudioStreamBuilder_setSampleRate(AAudioStreamBuilder *, int32_t);
void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *, int32_t);
void AAudioStreamBuilder_setFormat(AAudioStreamBuilder *, aaudio_format_t);
void AAudioStreamBuilder_setSharingMode(AAudioStreamBuilder *, aaudio_sharing_mode_t);
void AAudioStreamBuilder_setPerformanceMode(AAudioStreamBuilder *, aaudio_performance_mode_t);
void AAudioStreamBuilder_setInputPreset(AAudioStreamBuilder *, aaudio_input_preset_t);
void AAudioStreamBuilder_setDataCallback(AAudioStreamBuilder *, AAudioStream_dataCallback, void *);
void AAudioStreamBuilder_setErrorCallback(AAudioStreamBuilder *, AAudioStream_errorCallback, void *);
aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder *, AAudioStream **);
aaudio_result_t AAudioStreamBuilder_delete(AAudioStreamBuilder *);
aaudio_result_t AAudioStream_close(AAudioStream *);
aaudio_result_t AAudioStream_requestStart(AAudioStream *);
aaudio_result_t AAudioStream_requestStop(AAudioStream *);
aaudio_stream_state_t AAudioStream_getState(AAudioStream *);
aaudio_result_t AAudioStream_waitForStateChange(AAudioStream *, aaudio_stream_state_t, aaudio_stream_state_t *, int64_t);
aaudio_result_t AAudioStream_read(AAudioStream *, void *, int32_t, int64_t);
int32_t AAudioStream_getSampleRate(AAudioStream *);
int32_t AAudioStream_getChannelCount(AAudioStream *);
aaudio_format_t AAudioStream_getFormat(AAudioStream *);
int32_t AAudioStream_getBufferSizeInFrames(AAudioStream *);
int32_t AAudioStream_getXRunCount(AAudioStream *);
