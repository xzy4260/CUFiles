// SPDX-License-Identifier: LGPL-2.1-or-later
// One still image per request. The caller opens the file read-only and owns its descriptor.
#include <android/bitmap.h>
#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>

static jobject bitmap(JNIEnv *env, int width, int height) {
    jclass cls = (*env)->FindClass(env, "android/graphics/Bitmap");
    if (!cls) return NULL;
    jclass cfg = (*env)->FindClass(env, "android/graphics/Bitmap$Config");
    if (!cfg) return NULL;
    jfieldID argb = (*env)->GetStaticFieldID(env, cfg, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    if (!argb) return NULL;
    jmethodID create = (*env)->GetStaticMethodID(env, cls, "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    if (!create) return NULL;
    jobject format = (*env)->GetStaticObjectField(env, cfg, argb);
    if (!format) return NULL;
    return (*env)->CallStaticObjectMethod(env, cls, create, width, height, format);
}

JNIEXPORT jobject JNICALL Java_com_cufiles_ui_media_StillDecoder_decode(
        JNIEnv *env, jobject self, jint fd, jstring name, jint maxPixels, jintArray dimensions) {
    (void) self;
    struct stat st;
    if (!name || !dimensions || (*env)->GetArrayLength(env, dimensions) < 2 || maxPixels < 1 ||
        maxPixels > 12000000 || fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) ||
        st.st_size <= 0 || st.st_size > 80 * 1024 * 1024) return NULL;
    const char *codecName = (*env)->GetStringUTFChars(env, name, NULL);
    if (!codecName) return NULL;
    const AVCodec *codec = avcodec_find_decoder_by_name(codecName);
    (*env)->ReleaseStringUTFChars(env, name, codecName);
    if (!codec || codec->type != AVMEDIA_TYPE_VIDEO) return NULL;
    AVCodecContext *ctx = avcodec_alloc_context3(codec);
    AVFrame *frame = av_frame_alloc();
    AVPacket *packet = av_packet_alloc();
    struct SwsContext *sws = NULL;
    uint8_t *rgba[4] = {0};
    int stride[4] = {0};
    jobject result = NULL;
    if (!ctx || !frame || !packet) goto done;
    ctx->thread_count = 1;
    ctx->max_pixels = 32000000;
    if (avcodec_open2(ctx, codec, NULL) < 0 || av_new_packet(packet, (int) st.st_size) < 0) goto done;
    for (int offset = 0; offset < packet->size;) {
        ssize_t n = pread(fd, packet->data + offset, packet->size - offset, offset);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) goto done;
        offset += (int)n;
    }
    if (avcodec_send_packet(ctx, packet) < 0 || avcodec_receive_frame(ctx, frame) < 0) goto done;
    av_packet_unref(packet);
    int w = frame->width, h = frame->height;
    if (w <= 0 || h <= 0 || (int64_t)w * h > ctx->max_pixels) goto done;
    jint size[] = {w, h};
    (*env)->SetIntArrayRegion(env, dimensions, 0, 2, size);
    if ((*env)->ExceptionCheck(env)) goto done;
    while ((int64_t)w * h > maxPixels || w > 8192 || h > 8192) {
        w = (w + 1) / 2;
        h = (h + 1) / 2;
    }
    sws = sws_getContext(frame->width, frame->height, frame->format, w, h, AV_PIX_FMT_RGBA,
        SWS_BILINEAR, NULL, NULL, NULL);
    if (!sws || av_image_alloc(rgba, stride, w, h, AV_PIX_FMT_RGBA, 32) < 0) goto done;
    if (sws_scale(sws, (const uint8_t *const *)frame->data, frame->linesize, 0, frame->height,
                  rgba, stride) != h) goto done;
    av_frame_unref(frame);
    jobject image = bitmap(env, w, h);
    AndroidBitmapInfo info;
    void *pixels;
    if (!image || AndroidBitmap_getInfo(env, image, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.stride < (unsigned)w * 4 ||
        AndroidBitmap_lockPixels(env, image, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) goto done;
    for (int y = 0; y < h; ++y) {
        uint8_t *row = rgba[0] + y * stride[0];
        for (int x = 0; x < w * 4; x += 4) {
            int a = row[x + 3];
            if (a < 255) for (int c = 0; c < 3; ++c) row[x+c] = (row[x+c] * a + 127) / 255;
        }
        memcpy((uint8_t *)pixels + y * info.stride, row, w * 4);
    }
    AndroidBitmap_unlockPixels(env, image);
    result = image;
done:
    av_freep(&rgba[0]);
    sws_freeContext(sws);
    av_packet_free(&packet);
    av_frame_free(&frame);
    avcodec_free_context(&ctx);
    return result;
}
