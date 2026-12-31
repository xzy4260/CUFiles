// Each call owns its FreeType library and face. No native pointer survives a page change.
#include <jni.h>
#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_FONT_FORMATS_H
#include FT_TRUETYPE_TABLES_H
#include FT_MULTIPLE_MASTERS_H
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <math.h>

#define MAX_BYTES (128u * 1024u * 1024u)
#define JNI(name) Java_com_cufiles_ui_font_FontEngine_##name

static FT_Face open_face(JNIEnv *env, FT_Library lib, jstring path, jint index) {
    if (!path || index < 0 || index > 65535) return NULL;
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (!file) return NULL;
    FT_Face face = NULL;
    FT_Error error = FT_New_Face(lib, file, index, &face);
    (*env)->ReleaseStringUTFChars(env, path, file);
    if (error) return NULL;
    if (!face->charmap && face->num_charmaps > 0) FT_Set_Charmap(face, face->charmaps[0]);
    return face;
}

// FreeType exposes the reconstructed SFNT stream for both WOFF versions.
static int unpack(JNIEnv *env, FT_Face face, jstring path) {
    FT_ULong size = 0;
    if (!FT_IS_SFNT(face) || FT_Load_Sfnt_Table(face, 0, 0, NULL, &size) || size < 12 || size > MAX_BYTES) return 0;
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (!file) return 0;
    FILE *out = fopen(file, "wb");
    (*env)->ReleaseStringUTFChars(env, path, file);
    if (!out) return 0;
    FT_Byte block[16384];
    FT_ULong at = 0;
    while (at < size) {
        FT_ULong n = size - at < sizeof(block) ? size - at : sizeof(block);
        if (FT_Load_Sfnt_Table(face, 0, (FT_Long)at, block, &n) || !n || fwrite(block, 1, n, out) != n) break;
        at += n;
    }
    return fclose(out) == 0 && at == size;
}

JNIEXPORT jintArray JNICALL JNI(probe)(JNIEnv *env, jobject self, jstring path, jint index,
                                      jstring output, jbyteArray names, jboolean enumerate) {
    (void)self;
    FT_Library lib;
    if (FT_Init_FreeType(&lib)) return NULL;
    FT_Face face = open_face(env, lib, path, index);
    jintArray result = NULL;
    jint *data = NULL;
    if (!face || face->num_glyphs < 1 || face->num_faces < 1 || face->num_faces > 65535) goto done;
    if (output && !unpack(env, face, output)) goto done;
    if (names && (*env)->GetArrayLength(env, names) >= 768) {
        const char *strings[] = {face->family_name, face->style_name, FT_Get_Font_Format(face)};
        for (int i = 0; i < 3; ++i) if (strings[i]) {
            size_t len = strlen(strings[i]);
            (*env)->SetByteArrayRegion(env, names, i * 256, len < 255 ? (jsize)len : 255, (const jbyte *)strings[i]);
        }
    }
    size_t capacity = 1024, count = 6;
    data = malloc(capacity * sizeof(*data));
    if (!data) goto done;
    data[0] = (jint)face->num_faces;
    data[1] = (jint)face->num_glyphs;
    data[2] = face->units_per_EM;
    data[3] = face->ascender;
    data[4] = face->descender;
    data[5] = face->charmap && face->charmap->encoding == FT_ENCODING_UNICODE;
    if (enumerate && face->charmap) {
        FT_UInt glyph;
        FT_ULong cp = FT_Get_First_Char(face, &glyph);
        while (glyph && cp <= 0x10ffff) {
            if (count == capacity) {
                capacity *= 2;
                jint *more = realloc(data, capacity * sizeof(*data));
                if (!more) goto done;
                data = more;
            }
            if (cp < 0xd800 || cp > 0xdfff) data[count++] = (jint)cp;
            FT_ULong next = FT_Get_Next_Char(face, cp, &glyph);
            if (next <= cp) break;
            cp = next;
        }
    }
    result = (*env)->NewIntArray(env, (jsize)count);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, (jsize)count, data);
done:
    free(data);
    if (face) FT_Done_Face(face);
    FT_Done_FreeType(lib);
    return result;
}

static void center_line(jint *buf, int width, int rows, int y, int line, int advance) {
    int shift = (width - advance) / 2;
    if (shift <= 0 || shift >= width) return;
    for (int i = y; i < y + line && i < rows; ++i) {
        jint *start = buf + i * width;
        memmove(start + shift, start, (width - shift) * sizeof(jint));
        memset(start, 0, shift * sizeof(jint));
    }
}

// Bitmap / Type 1 fonts and devices without Android's variation APIs use a bounded mask.
JNIEXPORT jintArray JNICALL JNI(mask)(JNIEnv *env, jobject self, jstring path, jint index,
                                     jintArray chars, jint px, jint width, jfloatArray coords, jboolean center) {
    (void)self;
    if (width < 1 || width > 2048 || px < 1 || px > 512 || !chars) return NULL;
    jsize length = (*env)->GetArrayLength(env, chars);
    if (length < 1 || length > 4096) return NULL;
    FT_Library lib;
    if (FT_Init_FreeType(&lib)) return NULL;
    FT_Face face = open_face(env, lib, path, index);
    jintArray result = NULL;
    jint *buf = NULL, *text = NULL;
    if (!face) goto done;
    jsize axes = coords ? (*env)->GetArrayLength(env, coords) : 0;
    if (axes > 0 && axes <= 64) {
        jfloat values[64]; FT_Fixed fixed[64];
        (*env)->GetFloatArrayRegion(env, coords, 0, axes, values);
        for (int i = 0; i < axes; ++i) {
            if (!isfinite(values[i]) || values[i] < -32768 || values[i] > 32768) goto done;
            fixed[i] = (FT_Fixed)(values[i] * 65536.0);
        }
        if (FT_Set_Var_Design_Coordinates(face, axes, fixed)) goto done;
    }
    if (FT_Set_Pixel_Sizes(face, 0, px) && (!face->num_fixed_sizes || FT_Select_Size(face, 0))) goto done;
    int strike = FT_IS_SCALABLE(face) ? px : face->size->metrics.y_ppem;
    if (strike <= 0) strike = face->num_fixed_sizes ? face->available_sizes[0].height : px;
    if (strike <= 0) goto done;
    const int line = px * 3 / 2 + 2;
    const int limit = width > 1024 ? 2048 : 4096;
    int rows = length * line > limit ? limit : length * line;
    buf = calloc((size_t)width * rows, sizeof(*buf));
    if (!buf) goto done;
    text = (*env)->GetIntArrayElements(env, chars, NULL);
    if (!text) goto done;
    int x = 0, y = 0;
    for (int i = 0; i < length && y < rows; ++i) {
        if (text[i] == '\n') {
            if (center) center_line(buf, width, rows, y, line, x);
            y += line; x = 0; continue;
        }
        if (FT_Load_Char(face, (FT_ULong)text[i], FT_LOAD_RENDER | FT_LOAD_NO_HINTING)) continue;
        FT_GlyphSlot g = face->glyph;
        FT_Bitmap *bm = &g->bitmap;
        if (bm->width > 4096 || bm->rows > 4096) continue;
        int advance = (int)(g->advance.x / 64);
        if (advance < 0 || advance > 4096) continue;
        advance = (advance * px + strike / 2) / strike;
        if (x && x + advance > width) {
            if (center) center_line(buf, width, rows, y, line, x);
            y += line; x = 0;
        }
        if (y >= rows) break;
        int64_t top = (int64_t)y + px - (int64_t)g->bitmap_top * px / strike;
        int64_t left = (int64_t)x + (int64_t)g->bitmap_left * px / strike;
        for (int64_t dy = top < 0 ? 0 : top; dy < rows; ++dy) {
            int64_t row = (dy - top) * strike / px;
            if (row >= bm->rows || !bm->width) break;
            const uint8_t *src = bm->buffer + row * bm->pitch;
            for (int64_t dx = left < 0 ? 0 : left; dx < width; ++dx) {
                int64_t col = (dx - left) * strike / px;
                if (col >= bm->width) break;
                unsigned a = bm->pixel_mode == FT_PIXEL_MODE_GRAY ? src[col] :
                    bm->pixel_mode == FT_PIXEL_MODE_MONO && (src[col >> 3] & (128 >> (col & 7))) ? 255 : 0;
                buf[dy * width + dx] |= (jint)(a << 24);
            }
        }
        x += advance;
    }
    if (center) center_line(buf, width, rows, y, line, x);
    if (y + line < rows) rows = y + line;
    result = (*env)->NewIntArray(env, width * rows);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, width * rows, buf);
done:
    if (text) (*env)->ReleaseIntArrayElements(env, chars, text, JNI_ABORT);
    free(buf);
    if (face) FT_Done_Face(face);
    FT_Done_FreeType(lib);
    return result;
}
