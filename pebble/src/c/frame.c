#include "longshot.h"

// Reassembles RLE-compressed frames that arrive in AppMessage chunks and
// decodes them straight into a GBitmap (no separate compressed buffer, so it
// fits in aplite's RAM).
//
// RLE format (see Rle.kt on the phone):
//   control byte c < 128  -> c + 1 literal bytes follow
//   control byte c >= 128 -> the next byte repeats (c - 125) times
//
// Pixel data, row-major, rows packed without padding:
//   1-bit: ceil(w / 8) bytes per row, LSB = leftmost pixel, 1 = white
//   8-bit: w bytes per row, Pebble GColor8 (0b11rrggbb)

static GBitmap *s_bitmap;
static uint16_t s_w, s_h;
static uint8_t s_fmt;

static struct {
  bool active;
  uint32_t id;
  uint32_t total;
  uint32_t received;
  uint32_t out_pos;
  uint32_t out_len;
  uint16_t src_stride;
  uint8_t state;  // 0 = control byte, 1 = literals, 2 = repeat value
  uint8_t remaining;
  uint8_t flags;
  uint8_t review_s;
} s_dec;

static int32_t tint(const Tuple *t) {
  if (!t) return 0;
  switch (t->length) {
    case 1: return t->type == TUPLE_INT ? t->value->int8 : t->value->uint8;
    case 2: return t->type == TUPLE_INT ? t->value->int16 : t->value->uint16;
    default: return t->type == TUPLE_INT ? t->value->int32 : (int32_t)t->value->uint32;
  }
}

static inline void put_byte(uint8_t *data, uint16_t dst_stride, uint8_t value) {
  if (s_dec.out_pos >= s_dec.out_len) return;
  uint32_t row = s_dec.out_pos / s_dec.src_stride;
  uint32_t col = s_dec.out_pos % s_dec.src_stride;
  data[row * dst_stride + col] = value;
  s_dec.out_pos++;
}

static bool ensure_bitmap(uint16_t w, uint16_t h, uint8_t fmt) {
  if (s_bitmap && s_w == w && s_h == h && s_fmt == fmt) return true;
  if (s_bitmap) {
    gbitmap_destroy(s_bitmap);
    s_bitmap = NULL;
  }
#if defined(PBL_COLOR)
  GBitmapFormat format = fmt == FRAME_FMT_8BIT ? GBitmapFormat8Bit : GBitmapFormat1Bit;
#else
  if (fmt != FRAME_FMT_1BIT) return false;
  GBitmapFormat format = GBitmapFormat1Bit;
#endif
  s_bitmap = gbitmap_create_blank(GSize(w, h), format);
  if (!s_bitmap) return false;
  s_w = w;
  s_h = h;
  s_fmt = fmt;
  return true;
}

void frame_handle_chunk(DictionaryIterator *it) {
  Tuple *data_t = dict_find(it, MESSAGE_KEY_Data);
  uint32_t id = (uint32_t)tint(dict_find(it, MESSAGE_KEY_FrameId));
  uint32_t offset = (uint32_t)tint(dict_find(it, MESSAGE_KEY_Offset));
  uint32_t total = (uint32_t)tint(dict_find(it, MESSAGE_KEY_Total));
  if (!data_t || data_t->type != TUPLE_BYTE_ARRAY) return;

  if (offset == 0) {
    uint16_t w = tint(dict_find(it, MESSAGE_KEY_Width));
    uint16_t h = tint(dict_find(it, MESSAGE_KEY_Height));
    uint8_t fmt = tint(dict_find(it, MESSAGE_KEY_Format));
    if (w == 0 || h == 0 || !ensure_bitmap(w, h, fmt)) {
      APP_LOG(APP_LOG_LEVEL_ERROR, "bad frame %dx%d fmt %d", w, h, fmt);
      s_dec.active = false;
      comm_send_frame_ack(id, false);
      return;
    }
    s_dec.active = true;
    s_dec.id = id;
    s_dec.total = total;
    s_dec.received = 0;
    s_dec.out_pos = 0;
    s_dec.src_stride = fmt == FRAME_FMT_8BIT ? w : (w + 7) / 8;
    s_dec.out_len = (uint32_t)s_dec.src_stride * h;
    s_dec.state = 0;
    s_dec.remaining = 0;
    s_dec.flags = tint(dict_find(it, MESSAGE_KEY_Flags));
    s_dec.review_s = tint(dict_find(it, MESSAGE_KEY_Review));
  } else if (!s_dec.active || id != s_dec.id || offset != s_dec.received) {
    // Out of order or a frame we never started: drop it.
    return;
  }

  uint8_t *dst = gbitmap_get_data(s_bitmap);
  uint16_t dst_stride = gbitmap_get_bytes_per_row(s_bitmap);
  const uint8_t *src = data_t->value->data;
  for (uint16_t i = 0; i < data_t->length; i++) {
    uint8_t b = src[i];
    switch (s_dec.state) {
      case 0:
        if (b < 128) {
          s_dec.state = 1;
          s_dec.remaining = b + 1;
        } else {
          s_dec.state = 2;
          s_dec.remaining = b - 125;
        }
        break;
      case 1:
        put_byte(dst, dst_stride, b);
        if (--s_dec.remaining == 0) s_dec.state = 0;
        break;
      case 2:
        for (uint8_t k = 0; k < s_dec.remaining; k++) put_byte(dst, dst_stride, b);
        s_dec.state = 0;
        break;
    }
  }
  s_dec.received += data_t->length;

  if (s_dec.received >= s_dec.total) {
    s_dec.active = false;
    bool review = (s_dec.flags & FRAME_FLAG_REVIEW) != 0;
    app_on_frame_complete(review, s_dec.review_s);
    comm_send_frame_ack(s_dec.id, g.live && !review && g.focused);
  }
}

GBitmap *frame_bitmap(void) { return s_bitmap; }

void frame_clear(void) { s_dec.active = false; }

void frame_init(void) {}

void frame_deinit(void) {
  if (s_bitmap) gbitmap_destroy(s_bitmap);
  s_bitmap = NULL;
}
