#include "longshot.h"

// Small outgoing queue: AppMessage allows one message in flight, so commands
// are queued and sent one after another as the phone acks them.

typedef struct {
  uint8_t cmd;
  int32_t arg;
  uint32_t frame_id;
} Pending;

#define QUEUE_LEN 8
#define MAX_RETRIES 3
#define HELLO_TIMEOUT_MS 3000

static Pending s_queue[QUEUE_LEN];
static int s_head, s_count;
static bool s_in_flight;
static int s_retries;
static AppTimer *s_retry_timer;
static AppTimer *s_hello_timer;
static int s_hello_attempts;
static uint32_t s_inbox_size;

static void send_next(void);

static int32_t tuple_int(const Tuple *t) {
  if (!t) return 0;
  switch (t->length) {
    case 1: return t->type == TUPLE_INT ? t->value->int8 : t->value->uint8;
    case 2: return t->type == TUPLE_INT ? t->value->int16 : t->value->uint16;
    default: return t->type == TUPLE_INT ? t->value->int32 : (int32_t)t->value->uint32;
  }
}

static void copy_cstring(char *dst, size_t size, const Tuple *t) {
  if (!t || t->type != TUPLE_CSTRING) {
    dst[0] = '\0';
    return;
  }
  strncpy(dst, t->value->cstring, size - 1);
  dst[size - 1] = '\0';
}

// Split a '\n' separated list in place.
static int split_lines(char *buf, const char **out, int max) {
  int n = 0;
  if (buf[0] == '\0') return 0;
  char *p = buf;
  out[n++] = p;
  while (*p && n < max) {
    if (*p == '\n') {
      *p = '\0';
      out[n++] = p + 1;
    }
    p++;
  }
  return n;
}

static void hello_timeout(void *ctx) {
  s_hello_timer = NULL;
  if (g.configured) return;
  s_hello_attempts++;
  app_on_hello_timeout();
  if (s_hello_attempts < 10) {
    comm_send_hello();
  }
}

static void handle_config(DictionaryIterator *it) {
  bool first = !g.configured;
  Tuple *t;
  if ((t = dict_find(it, MESSAGE_KEY_Buttons)) && t->type == TUPLE_BYTE_ARRAY) {
    const uint8_t *d = t->value->data;
    for (int i = 0; i < BTN_COUNT && i < t->length; i++) g.buttons[i] = d[i];
  }
  if ((t = dict_find(it, MESSAGE_KEY_Menu)) && t->type == TUPLE_BYTE_ARRAY) {
    g.menu_len = t->length < MAX_MENU ? t->length : MAX_MENU;
    const uint8_t *d = t->value->data;
    for (int i = 0; i < g.menu_len; i++) g.menu[i] = d[i];
  }
  copy_cstring(g.names_buf, sizeof(g.names_buf), dict_find(it, MESSAGE_KEY_Names));
  g.n_names = split_lines(g.names_buf, g.names, MAX_NAMES);
  copy_cstring(g.profiles_buf, sizeof(g.profiles_buf), dict_find(it, MESSAGE_KEY_Profiles));
  g.n_profiles = split_lines(g.profiles_buf, g.profiles, MAX_PROFILES);
  copy_cstring(g.camera_name, sizeof(g.camera_name), dict_find(it, MESSAGE_KEY_Text));
  int flags = tuple_int(dict_find(it, MESSAGE_KEY_Flags));
  g.vibrate = (flags & CFG_FLAG_VIBRATE) != 0;
  if ((t = dict_find(it, MESSAGE_KEY_Contrast))) g.contrast = tuple_int(t);
  if ((t = dict_find(it, MESSAGE_KEY_Review))) g.review_s = tuple_int(t);
  if ((t = dict_find(it, MESSAGE_KEY_Arg))) g.active_profile = tuple_int(t);
  g.configured = true;
  if (s_hello_timer) {
    app_timer_cancel(s_hello_timer);
    s_hello_timer = NULL;
  }
  app_on_config(first && (flags & CFG_FLAG_START_LIVE));
}

static void inbox_received(DictionaryIterator *it, void *ctx) {
  Tuple *cmd = dict_find(it, MESSAGE_KEY_Cmd);
  if (!cmd) return;
  switch (tuple_int(cmd)) {
    case CMD_CONFIG:
      handle_config(it);
      break;
    case CMD_FRAME:
      frame_handle_chunk(it);
      break;
    case CMD_STATUS: {
      char text[sizeof(g.status)];
      copy_cstring(text, sizeof(text), dict_find(it, MESSAGE_KEY_Text));
      app_on_status(tuple_int(dict_find(it, MESSAGE_KEY_Status)), text);
      break;
    }
    case CMD_RESULT: {
      char text[sizeof(g.toast)];
      copy_cstring(text, sizeof(text), dict_find(it, MESSAGE_KEY_Text));
      app_on_result(tuple_int(dict_find(it, MESSAGE_KEY_Arg)) != 0, text);
      break;
    }
    default:
      break;
  }
}

static void inbox_dropped(AppMessageResult reason, void *ctx) {
  APP_LOG(APP_LOG_LEVEL_WARNING, "inbox dropped: %d", (int)reason);
}

static void retry_cb(void *ctx) {
  s_retry_timer = NULL;
  send_next();
}

static void outbox_sent(DictionaryIterator *it, void *ctx) {
  s_in_flight = false;
  s_retries = 0;
  s_head = (s_head + 1) % QUEUE_LEN;
  s_count--;
  send_next();
}

static void outbox_failed(DictionaryIterator *it, AppMessageResult reason, void *ctx) {
  s_in_flight = false;
  if (++s_retries > MAX_RETRIES) {
    // Give up on this message.
    s_retries = 0;
    s_head = (s_head + 1) % QUEUE_LEN;
    s_count--;
  }
  if (!s_retry_timer) s_retry_timer = app_timer_register(300, retry_cb, NULL);
}

static void send_next(void) {
  if (s_in_flight || s_count == 0 || s_retry_timer) return;
  Pending *p = &s_queue[s_head];
  DictionaryIterator *it;
  if (app_message_outbox_begin(&it) != APP_MSG_OK) {
    s_retry_timer = app_timer_register(200, retry_cb, NULL);
    return;
  }
  dict_write_uint8(it, MESSAGE_KEY_Cmd, p->cmd);
  dict_write_int32(it, MESSAGE_KEY_Arg, p->arg);
  if (p->cmd == CMD_FRAME_ACK) {
    dict_write_uint32(it, MESSAGE_KEY_FrameId, p->frame_id);
  } else if (p->cmd == CMD_HELLO) {
    GRect b = layer_get_bounds(window_get_root_layer(window_stack_get_top_window()));
    dict_write_int32(it, MESSAGE_KEY_Width, b.size.w);
    dict_write_int32(it, MESSAGE_KEY_Height, b.size.h);
    dict_write_uint8(it, MESSAGE_KEY_Color, PBL_IF_COLOR_ELSE(1, 0));
    dict_write_uint8(it, MESSAGE_KEY_Round, PBL_IF_ROUND_ELSE(1, 0));
    dict_write_uint32(it, MESSAGE_KEY_Inbox, s_inbox_size);
#if defined(PBL_PLATFORM_APLITE)
    dict_write_cstring(it, MESSAGE_KEY_Text, "aplite");
#elif defined(PBL_PLATFORM_BASALT)
    dict_write_cstring(it, MESSAGE_KEY_Text, "basalt");
#elif defined(PBL_PLATFORM_CHALK)
    dict_write_cstring(it, MESSAGE_KEY_Text, "chalk");
#elif defined(PBL_PLATFORM_DIORITE)
    dict_write_cstring(it, MESSAGE_KEY_Text, "diorite");
#elif defined(PBL_PLATFORM_EMERY)
    dict_write_cstring(it, MESSAGE_KEY_Text, "emery");
#elif defined(PBL_PLATFORM_FLINT)
    dict_write_cstring(it, MESSAGE_KEY_Text, "flint");
#elif defined(PBL_PLATFORM_GABBRO)
    dict_write_cstring(it, MESSAGE_KEY_Text, "gabbro");
#else
    dict_write_cstring(it, MESSAGE_KEY_Text, "unknown");
#endif
  }
  if (app_message_outbox_send() == APP_MSG_OK) {
    s_in_flight = true;
  } else {
    s_retry_timer = app_timer_register(200, retry_cb, NULL);
  }
}

static void enqueue(uint8_t cmd, int32_t arg, uint32_t frame_id) {
  if (s_count == QUEUE_LEN) {
    // Drop the oldest queued (not in-flight) entry.
    if (s_in_flight) return;
    s_head = (s_head + 1) % QUEUE_LEN;
    s_count--;
  }
  int idx = (s_head + s_count) % QUEUE_LEN;
  s_queue[idx] = (Pending){.cmd = cmd, .arg = arg, .frame_id = frame_id};
  s_count++;
  send_next();
}

void comm_send(uint8_t cmd, int32_t arg) { enqueue(cmd, arg, 0); }

void comm_send_frame_ack(uint32_t frame_id, bool more) { enqueue(CMD_FRAME_ACK, more ? 1 : 0, frame_id); }

void comm_send_hello(void) {
  enqueue(CMD_HELLO, 0, 0);
  if (s_hello_timer) app_timer_cancel(s_hello_timer);
  s_hello_timer = app_timer_register(HELLO_TIMEOUT_MS, hello_timeout, NULL);
}

uint32_t comm_inbox_size(void) { return s_inbox_size; }

void comm_init(void) {
#if defined(PBL_PLATFORM_APLITE)
  uint32_t want = 1536;
#elif defined(PBL_PLATFORM_EMERY) || defined(PBL_PLATFORM_GABBRO)
  uint32_t want = 8192;
#else
  uint32_t want = 4096;
#endif
  uint32_t max = app_message_inbox_size_maximum();
  s_inbox_size = want < max ? want : max;
  app_message_register_inbox_received(inbox_received);
  app_message_register_inbox_dropped(inbox_dropped);
  app_message_register_outbox_sent(outbox_sent);
  app_message_register_outbox_failed(outbox_failed);
  app_message_open(s_inbox_size, 256);
}

void comm_deinit(void) {
  if (s_retry_timer) app_timer_cancel(s_retry_timer);
  if (s_hello_timer) app_timer_cancel(s_hello_timer);
  s_retry_timer = s_hello_timer = NULL;
  app_message_deregister_callbacks();
}
