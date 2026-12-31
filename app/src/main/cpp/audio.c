/* CUFiles audio preview. All calls on a handle run sequentially on the playback worker.
 * FFmpeg 7.1.x, LGPL-2.1-or-later. See tools/build-audio.sh and third_party/ffmpeg. */
#include <jni.h>
#include <unistd.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avstring.h>
#include <libavutil/bprint.h>
#include <libswresample/swresample.h>

#define JNI(name) Java_com_cufiles_audio_AudioDecoder_##name
#define RATE 48000
#define FRAME_BYTES 4
#define MAX_ART (8 * 1024 * 1024)
#define MAX_TEXT (512 * 1024)
typedef struct {
    int fd, index, draining, buffered, channels, sample_rate, sample_fmt;
    int64_t size, offset, start, skip_until;
    AVFormatContext *format;
    AVIOContext *io;
    AVCodecContext *decoder;
    AVPacket *packet;
    AVFrame *frame;
    SwrContext *resample;
} Preview;

static int read_bytes(void *opaque, uint8_t *dst, int count) {
    Preview *p = opaque;
    ssize_t n;
    do { n = pread(p->fd, dst, count, p->offset); } while (n < 0 && errno == EINTR);
    if (n < 0) return AVERROR(errno);
    if (!n) return AVERROR_EOF;
    p->offset += n;
    return (int)n;
}

static int64_t seek_bytes(void *opaque, int64_t offset, int whence) {
    Preview *p = opaque;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return p->size;
    int64_t base = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? p->offset : whence == SEEK_END ? p->size : -1;
    if (base < 0 || offset < -base || offset > p->size - base) return AVERROR(EINVAL);
    return p->offset = base + offset;
}

static void release_preview(Preview *p) {
    if (!p) return;
    av_frame_free(&p->frame);
    av_packet_free(&p->packet);
    swr_free(&p->resample);
    avcodec_free_context(&p->decoder);
    avformat_close_input(&p->format);
    if (p->io) av_freep(&p->io->buffer);
    avio_context_free(&p->io);
    free(p);
}

JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jobject self, jint fd) {
    (void)env; (void)self;
    struct stat st;
    if (fstat(fd, &st) || st.st_size <= 0 || !S_ISREG(st.st_mode)) return 0;
    Preview *p = calloc(1, sizeof(*p));
    if (!p) return 0;
    p->fd = fd;  // Kotlin owns the descriptor through close(). No path or URL is passed to FFmpeg.
    p->size = st.st_size;
    p->skip_until = AV_NOPTS_VALUE;
    p->format = avformat_alloc_context();
    p->packet = av_packet_alloc();
    p->frame = av_frame_alloc();
    if (!p->format || !p->packet || !p->frame) goto fail;
    uint8_t *buffer = av_malloc(65536);
    if (!buffer) goto fail;
    p->io = avio_alloc_context(buffer, 65536, 0, p, read_bytes, NULL, seek_bytes);
    if (!p->io) { av_free(buffer); goto fail; }
    p->format->pb = p->io;
    p->format->flags |= AVFMT_FLAG_CUSTOM_IO;
    p->format->max_streams = 128;
    p->format->probesize = 4 * 1024 * 1024;
    p->format->max_analyze_duration = 3 * AV_TIME_BASE;
    if (avformat_open_input(&p->format, NULL, NULL, NULL) < 0 || avformat_find_stream_info(p->format, NULL) < 0) goto fail;
    const AVCodec *codec = NULL;
    p->index = av_find_best_stream(p->format, AVMEDIA_TYPE_AUDIO, -1, -1, &codec, 0);
    if (p->index < 0 || !codec) goto fail;
    AVStream *stream = p->format->streams[p->index];
    p->start = stream->start_time == AV_NOPTS_VALUE ? 0 : stream->start_time;
    p->decoder = avcodec_alloc_context3(codec);
    if (!p->decoder || avcodec_parameters_to_context(p->decoder, stream->codecpar) < 0) goto fail;
    p->decoder->pkt_timebase = stream->time_base;
    p->decoder->thread_count = 1;
    if (avcodec_open2(p->decoder, codec, NULL) < 0 || p->decoder->sample_rate < 1000 ||
        p->decoder->sample_rate > 1536000 || p->decoder->ch_layout.nb_channels < 1 ||
        p->decoder->ch_layout.nb_channels > 32) goto fail;
    AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO;
    p->channels = p->decoder->ch_layout.nb_channels;
    p->sample_rate = p->decoder->sample_rate;
    p->sample_fmt = p->decoder->sample_fmt;
    if (swr_alloc_set_opts2(&p->resample, &stereo, AV_SAMPLE_FMT_S16, RATE, &p->decoder->ch_layout,
            p->decoder->sample_fmt, p->decoder->sample_rate, 0, NULL) < 0 || swr_init(p->resample) < 0) goto fail;
    return (jlong)(intptr_t)p;
fail:
    release_preview(p);
    return 0;
}

static jbyteArray copy_bytes(JNIEnv *env, const void *src, int size) {
    if (!src || size <= 0) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, size);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, size, src);
    return result;
}

JNIEXPORT jbyteArray JNICALL JNI(cover)(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    Preview *p = (Preview *)(intptr_t)handle;
    for (unsigned i = 0; i < p->format->nb_streams; i++) {
        AVStream *s = p->format->streams[i];
        if ((s->disposition & AV_DISPOSITION_ATTACHED_PIC) && s->attached_pic.size <= MAX_ART)
            return copy_bytes(env, s->attached_pic.data, s->attached_pic.size);
    }
    return NULL;
}

// NUL-separated UTF-8 pairs allow multiline lyrics, emoji and arbitrary tag characters.
static void field(AVBPrint *b, const char *key, const char *value) {
    if (!key || !value || !value[0] || strlen(key) > 128 || strlen(value) > MAX_TEXT ||
        b->len + strlen(key) + strlen(value) + 2 >= MAX_TEXT) return;
    av_bprint_append_data(b, key, strlen(key) + 1);
    av_bprint_append_data(b, value, strlen(value) + 1);
}

JNIEXPORT jbyteArray JNICALL JNI(info)(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    Preview *p = (Preview *)(intptr_t)handle;
    AVStream *st = p->format->streams[p->index];
    AVCodecContext *dec = p->decoder;
    int64_t duration = st->duration != AV_NOPTS_VALUE ? av_rescale_q(st->duration, st->time_base, (AVRational){1,1000}) :
        (p->format->duration > 0 ? p->format->duration / 1000 : 0);
    AVBPrint text;
    av_bprint_init(&text, 512, MAX_TEXT);
    char number[64];
    snprintf(number, sizeof(number), "%lld", (long long)duration); field(&text, "@ms", number);
    snprintf(number, sizeof(number), "%d", dec->sample_rate); field(&text, "@hz", number);
    snprintf(number, sizeof(number), "%d", dec->ch_layout.nb_channels); field(&text, "@channels", number);
    snprintf(number, sizeof(number), "%lld", (long long)(dec->bit_rate > 0 ? dec->bit_rate : p->format->bit_rate)); field(&text, "@bps", number);
    snprintf(number, sizeof(number), "%d", dec->bits_per_raw_sample > 0 ? dec->bits_per_raw_sample : av_get_bits_per_sample(dec->codec_id)); field(&text, "@bits", number);
    field(&text, "@codec", avcodec_get_name(dec->codec_id));
    for (int i = 0; i < 2; i++) {
        const AVDictionaryEntry *e = NULL;
        while ((e = av_dict_iterate(i ? st->metadata : p->format->metadata, e))) {
            if (e->key[0] != '@') field(&text, e->key, e->value);
        }
    }
    jbyteArray result = av_bprint_is_complete(&text) ? copy_bytes(env, text.str, text.len) : NULL;
    av_bprint_finalize(&text, NULL);
    return result;
}

JNIEXPORT jboolean JNICALL JNI(seek)(JNIEnv *env, jobject self, jlong handle, jlong ms) {
    (void)env; (void)self;
    Preview *p = (Preview *)(intptr_t)handle;
    AVStream *st = p->format->streams[p->index];
    int64_t pts = p->start + av_rescale_q(ms, (AVRational){1,1000}, st->time_base);
    if (av_seek_frame(p->format, p->index, pts, AVSEEK_FLAG_BACKWARD) < 0) return JNI_FALSE;
    avcodec_flush_buffers(p->decoder);
    av_packet_unref(p->packet);
    av_frame_unref(p->frame);
    swr_close(p->resample);
    p->skip_until = ms > 0 ? pts : AV_NOPTS_VALUE;
    p->draining = 0;
    p->buffered = 0;
    return swr_init(p->resample) >= 0;
}

// Return bytes of 48 kHz stereo PCM, 0 after draining, or a negative decoder error.
JNIEXPORT jint JNICALL JNI(read)(JNIEnv *env, jobject self, jlong handle, jobject buffer) {
    (void)self;
    Preview *p = (Preview *)(intptr_t)handle;
    uint8_t *out = (*env)->GetDirectBufferAddress(env, buffer);
    int capacity = (*env)->GetDirectBufferCapacity(env, buffer) / FRAME_BYTES;
    if (!out || capacity <= 0) return -1;
    for (;;) {
        int n;
        if (p->buffered) {
            const uint8_t *empty[32] = {NULL};
            n = swr_convert(p->resample, &out, capacity, empty, 0);
            p->buffered = n == capacity;
            if (n != 0) return n < 0 ? -1 : n * FRAME_BYTES;
        }
        int result = avcodec_receive_frame(p->decoder, p->frame);
        if (result == AVERROR_EOF) {
            n = swr_convert(p->resample, &out, capacity, NULL, 0);
            return n < 0 ? -1 : n * FRAME_BYTES;
        }
        if (result == AVERROR(EAGAIN)) {
            if (p->draining) return 0;
            for (;;) {
                result = av_read_frame(p->format, p->packet);
                if (result < 0) {
                    if (result != AVERROR_EOF) return -1;
                    p->draining = 1;
                    result = avcodec_send_packet(p->decoder, NULL);
                    break;
                }
                if (p->packet->stream_index == p->index) {
                    result = avcodec_send_packet(p->decoder, p->packet);
                    av_packet_unref(p->packet);
                    break;
                }
                av_packet_unref(p->packet);
            }
            if (result < 0 && result != AVERROR_EOF) return -1;
            continue;
        }
        if (result < 0) return -1;
        AVFrame *frame = p->frame;
        if (frame->sample_rate != p->sample_rate || frame->format != p->sample_fmt ||
            frame->ch_layout.nb_channels != p->channels || !frame->extended_data) return -1;
        int skip = 0;
        if (p->skip_until != AV_NOPTS_VALUE && frame->best_effort_timestamp != AV_NOPTS_VALUE &&
            frame->best_effort_timestamp < p->skip_until) {
            int64_t delta = av_rescale_q(p->skip_until - frame->best_effort_timestamp,
                p->format->streams[p->index]->time_base, (AVRational){1,frame->sample_rate});
            if (delta >= frame->nb_samples) { av_frame_unref(frame); continue; }
            skip = (int)delta;
        }
        p->skip_until = AV_NOPTS_VALUE;
        const uint8_t *input[32];
        int planar = av_sample_fmt_is_planar(frame->format);
        int ch = frame->ch_layout.nb_channels;
        if (ch < 1 || ch > 32) return -1;
        for (int i = 0; i < (planar ? ch : 1); i++)
            input[i] = frame->extended_data[i] + (size_t)skip * av_get_bytes_per_sample(frame->format) * (planar ? 1 : ch);
        n = swr_convert(p->resample, &out, capacity, input, frame->nb_samples - skip);
        p->buffered = n == capacity;
        av_frame_unref(frame);
        if (n != 0) return n < 0 ? -1 : n * FRAME_BYTES;
    }
}

JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    release_preview((Preview *)(intptr_t)handle);
}
