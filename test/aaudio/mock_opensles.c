/* TEST DOUBLE: just enough OpenSL ES. Each player or recorder has a thread that
 * takes queued buffers while it is active and then calls the queue callback.
 * Recorded samples are a constant 0.25; played ones are captured. */
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <unistd.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <SLES/OpenSLES_AndroidConfiguration.h>

extern float mock_last_output; extern atomic_long mock_frames_out; extern int mock_open_streams;

static struct SLInterfaceID_ ids[5];
const SLInterfaceID SL_IID_ENGINE = &ids[0], SL_IID_PLAY = &ids[1], SL_IID_RECORD = &ids[2],
    SL_IID_ANDROIDSIMPLEBUFFERQUEUE = &ids[3], SL_IID_ANDROIDCONFIGURATION = &ids[4];

typedef struct {
    const struct SLObjectItf_ *object;      /* first: SLObjectItf points here */
    const struct SLPlayItf_ *play;
    const struct SLRecordItf_ *record;
    const struct SLAndroidSimpleBufferQueueItf_ *queue;
    const struct SLAndroidConfigurationItf_ *config;
    int input, stream;
    atomic_int active, destroyed;
    pthread_t thread;
    pthread_mutex_t lock;
    void *data[16]; SLuint32 size[16]; int head, count, capacity;
    slAndroidSimpleBufferQueueCallback callback; void *context;
} Object;

#define OF(itf, member) ((Object *)((char *)(itf) - offsetof(Object, member)))

static void *pump(void *p)
{
    Object *o = p;
    while (!atomic_load(&o->destroyed)) {
        float *data = NULL; SLuint32 size = 0;
        pthread_mutex_lock(&o->lock);
        if (atomic_load(&o->active) && o->count) {
            data = o->data[o->head]; size = o->size[o->head];
            o->head = (o->head + 1) % 16; o->count--;
        }
        pthread_mutex_unlock(&o->lock);
        if (data) {
            const size_t n = size / sizeof(float);
            if (o->input)
                for (size_t i = 0; i < n; i++) data[i] = 0.25f;
            else {
                mock_last_output = data[n - 1];
                atomic_fetch_add(&mock_frames_out, (long)(n / 2));
            }
            o->callback((SLAndroidSimpleBufferQueueItf)&o->queue, o->context);
        }
        usleep(1000);
    }
    return NULL;
}

static SLresult realize(SLObjectItf s, SLboolean async) { (void)s; (void)async; return SL_RESULT_SUCCESS; }
static void destroy(SLObjectItf s)
{
    Object *o = (Object *)s;
    if (o->stream) {
        atomic_store(&o->destroyed, 1);
        pthread_join(o->thread, NULL);
        mock_open_streams--;
    }
    free(o);
}
static SLresult getInterface(SLObjectItf s, const SLInterfaceID id, void *out);

static SLresult setPlay(SLPlayItf s, SLuint32 state) { atomic_store(&OF(s, play)->active, state == SL_PLAYSTATE_PLAYING); return 0; }
static SLresult setRecord(SLRecordItf s, SLuint32 state) { atomic_store(&OF(s, record)->active, state == SL_RECORDSTATE_RECORDING); return 0; }
static SLresult enqueue(SLAndroidSimpleBufferQueueItf s, const void *data, SLuint32 size)
{
    Object *o = OF(s, queue);
    SLresult r = SL_RESULT_SUCCESS;
    pthread_mutex_lock(&o->lock);
    if (o->count >= o->capacity) r = SL_RESULT_BUFFER_INSUFFICIENT;
    else { const int at = (o->head + o->count++) % 16; o->data[at] = (void *)data; o->size[at] = size; }
    pthread_mutex_unlock(&o->lock);
    assert(r == SL_RESULT_SUCCESS);     /* the driver must never overfill the queue */
    return r;
}
static SLresult clear(SLAndroidSimpleBufferQueueItf s)
{
    Object *o = OF(s, queue);
    pthread_mutex_lock(&o->lock); o->count = 0; pthread_mutex_unlock(&o->lock);
    return 0;
}
static SLresult registerCallback(SLAndroidSimpleBufferQueueItf s, slAndroidSimpleBufferQueueCallback f, void *c)
{ OF(s, queue)->callback = f; OF(s, queue)->context = c; return 0; }
static SLresult configure(SLAndroidConfigurationItf s, const SLchar *k, const void *v, SLuint32 n)
{ (void)s; (void)k; (void)v; (void)n; return 0; }

static const struct SLObjectItf_ objectItf = { .Realize = realize, .GetInterface = getInterface, .Destroy = destroy };
static const struct SLPlayItf_ playItf = { .SetPlayState = setPlay };
static const struct SLRecordItf_ recordItf = { .SetRecordState = setRecord };
static const struct SLAndroidSimpleBufferQueueItf_ queueItf = { .Enqueue = enqueue, .Clear = clear, .RegisterCallback = registerCallback };
static const struct SLAndroidConfigurationItf_ configItf = { .SetConfiguration = configure };

static Object *make(int stream, int input, int capacity)
{
    Object *o = calloc(1, sizeof *o);
    o->object = &objectItf; o->play = &playItf; o->record = &recordItf;
    o->queue = &queueItf; o->config = &configItf;
    o->stream = stream; o->input = input; o->capacity = capacity;
    pthread_mutex_init(&o->lock, NULL);
    if (stream) { mock_open_streams++; pthread_create(&o->thread, NULL, pump, o); }
    return o;
}

static SLresult createMix(SLEngineItf s, SLObjectItf *out, SLuint32 n, const SLInterfaceID *i, const SLboolean *r)
{ (void)s; (void)n; (void)i; (void)r; *out = (SLObjectItf)make(0, 0, 0); return 0; }
static SLresult createPlayer(SLEngineItf s, SLObjectItf *out, SLDataSource *source, SLDataSink *sink,
                             SLuint32 n, const SLInterfaceID *i, const SLboolean *r)
{
    (void)s; (void)sink; (void)n; (void)i; (void)r;
    SLDataLocator_AndroidSimpleBufferQueue *q = source->pLocator;
    *out = (SLObjectItf)make(1, 0, (int)q->numBuffers); return 0;
}
static SLresult createRecorder(SLEngineItf s, SLObjectItf *out, SLDataSource *source, SLDataSink *sink,
                               SLuint32 n, const SLInterfaceID *i, const SLboolean *r)
{
    (void)s; (void)source; (void)n; (void)i; (void)r;
    SLDataLocator_AndroidSimpleBufferQueue *q = sink->pLocator;
    *out = (SLObjectItf)make(1, 1, (int)q->numBuffers); return 0;
}
static const struct SLEngineItf_ engineTable = { .CreateOutputMix = createMix, .CreateAudioPlayer = createPlayer,
                                                 .CreateAudioRecorder = createRecorder };
static const struct SLEngineItf_ *engine = &engineTable;

static SLresult getInterface(SLObjectItf s, const SLInterfaceID id, void *out)
{
    Object *o = (Object *)s;
    if (id == SL_IID_ENGINE) *(SLEngineItf *)out = &engine;
    else if (id == SL_IID_PLAY) *(SLPlayItf *)out = &o->play;
    else if (id == SL_IID_RECORD) *(SLRecordItf *)out = &o->record;
    else if (id == SL_IID_ANDROIDSIMPLEBUFFERQUEUE) *(SLAndroidSimpleBufferQueueItf *)out = &o->queue;
    else *(SLAndroidConfigurationItf *)out = &o->config;
    return 0;
}

SLresult slCreateEngine(SLObjectItf *out, SLuint32 n, const SLEngineOption *o, SLuint32 ni,
                        const SLInterfaceID *i, const SLboolean *r)
{ (void)n; (void)o; (void)ni; (void)i; (void)r; *out = (SLObjectItf)make(0, 0, 0); return 0; }
