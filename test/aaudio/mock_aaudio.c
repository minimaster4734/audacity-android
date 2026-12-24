/* TEST DOUBLE: each started stream with a data callback gets a thread. Input
 * samples are a constant 0.25; output is captured for inspection. */
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <unistd.h>
#include <aaudio/AAudio.h>
struct AAudioStreamBuilder { int dir, rate, ch, device; AAudioStream_dataCallback cb; void *ud; };
struct AAudioStream { struct AAudioStreamBuilder b; atomic_int state, run; pthread_t t; int has; };
float mock_last_output; atomic_long mock_frames_out; int mock_open_streams;
int mock_device, mock_missing_device = 99;     /* id of the last open; one that fails */
const char *AAudio_convertResultToText(aaudio_result_t r) { (void)r; return "mock"; }
aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder **b) { *b = calloc(1, sizeof **b); return 0; }
void AAudioStreamBuilder_setDeviceId(AAudioStreamBuilder *b, int32_t v) { b->device = v; }
void AAudioStreamBuilder_setDirection(AAudioStreamBuilder *b, aaudio_direction_t v) { b->dir = v; }
void AAudioStreamBuilder_setSampleRate(AAudioStreamBuilder *b, int32_t v) { b->rate = v; }
void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *b, int32_t v) { b->ch = v; }
void AAudioStreamBuilder_setFormat(AAudioStreamBuilder *b, aaudio_format_t v) { (void)b; (void)v; }
void AAudioStreamBuilder_setSharingMode(AAudioStreamBuilder *b, aaudio_sharing_mode_t v) { (void)b; (void)v; }
void AAudioStreamBuilder_setPerformanceMode(AAudioStreamBuilder *b, aaudio_performance_mode_t v) { (void)b; (void)v; }
void AAudioStreamBuilder_setInputPreset(AAudioStreamBuilder *b, aaudio_input_preset_t v) { (void)b; (void)v; }
void AAudioStreamBuilder_setDataCallback(AAudioStreamBuilder *b, AAudioStream_dataCallback c, void *u) { b->cb = c; b->ud = u; }
void AAudioStreamBuilder_setErrorCallback(AAudioStreamBuilder *b, AAudioStream_errorCallback c, void *u) { (void)b; (void)c; (void)u; }
aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder *b, AAudioStream **s) {
    if (b->device == mock_missing_device) return -1;
    mock_device = b->device;
    *s = calloc(1, sizeof **s); (*s)->b = *b; (*s)->state = AAUDIO_STREAM_STATE_OPEN; mock_open_streams++; return 0; }
aaudio_result_t AAudioStreamBuilder_delete(AAudioStreamBuilder *b) { free(b); return 0; }
static void *pump(void *p) {
    AAudioStream *s = p; int sizes[] = {192, 96, 441, 1, 10000}; int i = 0;
    while (atomic_load(&s->run)) {
        int n = sizes[i++ % 5]; float *d = malloc(sizeof(float) * n * s->b.ch);
        for (int k = 0; k < n * s->b.ch; k++) d[k] = s->b.dir ? 0.25f : -9.f;
        int r = s->b.cb(s, s->b.ud, d, n);
        if (!s->b.dir) { mock_last_output = d[n * s->b.ch - 1]; atomic_fetch_add(&mock_frames_out, n); }
        free(d); if (r == AAUDIO_CALLBACK_RESULT_STOP) break; usleep(500);
    }
    return NULL; }
static void join(AAudioStream *s) { atomic_store(&s->run, 0); if (s->has) { pthread_join(s->t, NULL); s->has = 0; } }
aaudio_result_t AAudioStream_requestStart(AAudioStream *s) {
    join(s); s->state = AAUDIO_STREAM_STATE_STARTED; atomic_store(&s->run, 1);
    if (s->b.cb) { s->has = 1; pthread_create(&s->t, NULL, pump, s); } return 0; }
aaudio_result_t AAudioStream_requestStop(AAudioStream *s) { join(s); s->state = AAUDIO_STREAM_STATE_STOPPED; return 0; }
aaudio_result_t AAudioStream_close(AAudioStream *s) { join(s); free(s); mock_open_streams--; return 0; }
aaudio_stream_state_t AAudioStream_getState(AAudioStream *s) { return s->state; }
aaudio_result_t AAudioStream_waitForStateChange(AAudioStream *s, aaudio_stream_state_t i, aaudio_stream_state_t *n, int64_t t) { (void)i; (void)t; *n = s->state; return 0; }
aaudio_result_t AAudioStream_read(AAudioStream *s, void *d, int32_t n, int64_t t) {
    (void)t; for (int k = 0; k < n * s->b.ch; k++) ((float *)d)[k] = 0.25f; return n; }
int32_t AAudioStream_getSampleRate(AAudioStream *s) { return s->b.rate; }
int32_t AAudioStream_getChannelCount(AAudioStream *s) { return s->b.ch; }
aaudio_format_t AAudioStream_getFormat(AAudioStream *s) { (void)s; return AAUDIO_FORMAT_PCM_FLOAT; }
int32_t AAudioStream_getBufferSizeInFrames(AAudioStream *s) { (void)s; return 960; }
int32_t AAudioStream_getXRunCount(AAudioStream *s) { (void)s; return 0; }
