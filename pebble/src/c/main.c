#include "longshot.h"

#define PERSIST_TIMER 1
#define TOAST_MS 2500

State g;

static Window *s_window;
static Layer *s_canvas;
static AppTimer *s_countdown_timer;
static AppTimer *s_review_timer;
static AppTimer *s_toast_timer;

static const uint8_t DEFAULT_BUTTONS[BTN_COUNT] = {
    ACT_PREVIEW, ACT_TOGGLE_LIVE,      // Up
    ACT_SHUTTER, ACT_TIMER_PICKER,     // Select
    ACT_MENU,    ACT_NONE,             // Down
};

static const uint8_t DEFAULT_MENU[] = {
    MENU_SELF_TIMER, MENU_LIVE, MENU_CUSTOM_ACTIONS, MENU_CONTRAST, MENU_REVIEW_LAST, MENU_SWITCH_CAMERA,
};

// ---------------------------------------------------------------------------
// Drawing
// ---------------------------------------------------------------------------

static const char *button_name(int slot) {
  switch (slot / 2) {
    case 0: return "Up";
    case 1: return "Select";
    default: return "Down";
  }
}

static void preview_hint(char *buf, size_t size) {
  for (int i = 0; i < BTN_COUNT; i++) {
    if (g.buttons[i] == ACT_PREVIEW || g.buttons[i] == ACT_TOGGLE_LIVE) {
      snprintf(buf, size, "Press %s%s to preview", (i % 2) ? "and hold " : "", button_name(i));
      return;
    }
  }
  snprintf(buf, size, "Preview is not mapped to a button");
}

static GColor status_color(void) {
#if defined(PBL_COLOR)
  switch (g.status_code) {
    case STATUS_ERROR: return GColorRed;
    case STATUS_PAUSED: return GColorChromeYellow;
    default: return GColorLightGray;
  }
#else
  return GColorWhite;
#endif
}

static void draw_box_text(GContext *ctx, const char *text, GFont font, GRect rect, GColor bg, GColor fg) {
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, rect, 4, GCornersAll);
  graphics_context_set_text_color(ctx, fg);
  GRect inner = grect_inset(rect, GEdgeInsets(0, 3));
  graphics_draw_text(ctx, text, font, inner, GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  GBitmap *bmp = frame_bitmap();
  bool frame_visible = bmp && (g.show_frame || g.reviewing);
  int inset = PBL_IF_ROUND_ELSE(b.size.w / 8, 4);
  GRect content = grect_inset(b, GEdgeInsets(inset));

  if (frame_visible) {
    GRect fb = gbitmap_get_bounds(bmp);
    GRect r = GRect((b.size.w - fb.size.w) / 2, (b.size.h - fb.size.h) / 2, fb.size.w, fb.size.h);
    graphics_context_set_compositing_mode(ctx, GCompOpAssign);
    graphics_draw_bitmap_in_rect(ctx, bmp, r);
  } else {
    // Idle screen: camera app name, hint, status.
    GFont title = fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD);
    GFont body = fonts_get_system_font(FONT_KEY_GOTHIC_18);
    graphics_context_set_text_color(ctx, GColorWhite);
    const char *name = g.camera_name[0] ? g.camera_name : (g.configured ? "No camera app" : "Longshot");
    GRect title_r = GRect(content.origin.x, content.origin.y + PBL_IF_ROUND_ELSE(10, 16), content.size.w, 56);
    graphics_draw_text(ctx, name, title, title_r, GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);

    char hint[48];
    if (g.configured) {
      preview_hint(hint, sizeof(hint));
    } else {
      snprintf(hint, sizeof(hint), "Connecting to phone...");
    }
    GRect hint_r = GRect(content.origin.x, title_r.origin.y + 58, content.size.w, 44);
    graphics_draw_text(ctx, hint, body, hint_r, GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);

    if (g.status[0]) {
      graphics_context_set_text_color(ctx, status_color());
      GRect st = GRect(content.origin.x, hint_r.origin.y + 44, content.size.w,
                       content.origin.y + content.size.h - (hint_r.origin.y + 44));
      graphics_draw_text(ctx, g.status, body, st, GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }

  // Overlays
  GFont small = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
  int top = PBL_IF_ROUND_ELSE(b.size.h / 12, 2);
  if (g.timer_s > 0) {
    char badge[12];
    snprintf(badge, sizeof(badge), "%ds", g.timer_s);
    GRect r = PBL_IF_ROUND_ELSE(GRect(b.size.w / 2 + 2, top, 30, 18), GRect(b.size.w - 32, top, 30, 18));
    draw_box_text(ctx, badge, small, r, PBL_IF_COLOR_ELSE(GColorOrange, GColorWhite), GColorBlack);
  }
  if (g.live) {
    GRect r = PBL_IF_ROUND_ELSE(GRect(b.size.w / 2 - 34, top, 32, 18), GRect(2, top, 32, 18));
    draw_box_text(ctx, "LIVE", small, r, PBL_IF_COLOR_ELSE(GColorRed, GColorWhite), PBL_IF_COLOR_ELSE(GColorWhite, GColorBlack));
  }
  if (g.reviewing) {
    GRect r = GRect(b.size.w / 2 - 30, b.size.h - PBL_IF_ROUND_ELSE(b.size.h / 8 + 18, 20), 60, 18);
    draw_box_text(ctx, "Review", small, r, GColorWhite, GColorBlack);
  }
  if (g.countdown > 0) {
    char num[12];
    snprintf(num, sizeof(num), "%d", g.countdown);
    GRect r = GRect(b.size.w / 2 - 36, b.size.h / 2 - 32, 72, 60);
    draw_box_text(ctx, num, fonts_get_system_font(FONT_KEY_BITHAM_42_BOLD), r, GColorWhite, GColorBlack);
    GRect hint = GRect(b.size.w / 2 - 50, r.origin.y + r.size.h + 2, 100, 18);
    draw_box_text(ctx, "Select: cancel", small, hint, GColorBlack, GColorWhite);
  }
  if (g.toast[0]) {
    int h = 40;
    GRect r = GRect(content.origin.x, content.origin.y + content.size.h - h - PBL_IF_ROUND_ELSE(4, 0), content.size.w, h);
    draw_box_text(ctx, g.toast, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD), r, GColorWhite, GColorBlack);
  } else if (frame_visible && g.status[0] && g.status_code != STATUS_OK) {
    GRect r = GRect(content.origin.x, content.origin.y + content.size.h - 36, content.size.w, 34);
    draw_box_text(ctx, g.status, small, r, GColorBlack, status_color());
  }
}

void ui_refresh(void) {
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void toast_done(void *ctx) {
  s_toast_timer = NULL;
  g.toast[0] = '\0';
  ui_refresh();
}

void ui_set_toast(const char *text) {
  strncpy(g.toast, text, sizeof(g.toast) - 1);
  g.toast[sizeof(g.toast) - 1] = '\0';
  if (s_toast_timer) app_timer_cancel(s_toast_timer);
  s_toast_timer = app_timer_register(TOAST_MS, toast_done, NULL);
  ui_refresh();
}

// ---------------------------------------------------------------------------
// Actions
// ---------------------------------------------------------------------------

void app_set_live(bool live) {
  if (g.live == live) return;
  g.live = live;
  if (live) {
    g.show_frame = true;
    if (!g.reviewing) comm_send(CMD_REQ_FRAME, 1);
  } else {
    comm_send(CMD_STOP, 0);
  }
  ui_refresh();
}

static void request_single_frame(void) {
  g.show_frame = true;
  if (!g.live) comm_send(CMD_REQ_FRAME, 0);
  ui_refresh();
}

static void countdown_tick(void *ctx);

static void vibe_for_countdown(void) {
  if (g.countdown == 1) {
    // Distinct long vibe on the final second.
    static const uint32_t segments[] = {700};
    VibePattern pat = {.durations = segments, .num_segments = ARRAY_LENGTH(segments)};
    vibes_enqueue_custom_pattern(pat);
  } else {
    static const uint32_t segments[] = {80};
    VibePattern pat = {.durations = segments, .num_segments = ARRAY_LENGTH(segments)};
    vibes_enqueue_custom_pattern(pat);
  }
}

static void cancel_countdown(void) {
  if (s_countdown_timer) app_timer_cancel(s_countdown_timer);
  s_countdown_timer = NULL;
  g.countdown = 0;
  vibes_cancel();
  ui_refresh();
}

static void countdown_tick(void *ctx) {
  s_countdown_timer = NULL;
  g.countdown--;
  if (g.countdown <= 0) {
    g.countdown = 0;
    comm_send(CMD_SHUTTER, 0);
    ui_set_toast("Shutter...");
  } else {
    vibe_for_countdown();
    s_countdown_timer = app_timer_register(1000, countdown_tick, NULL);
  }
  ui_refresh();
}

// Every shutter press goes through here, however it is mapped, so the
// self-timer applies to all of them.
void app_shutter_pressed(void) {
  if (g.countdown > 0) return;
  if (g.timer_s > 0) {
    g.countdown = g.timer_s;
    vibe_for_countdown();
    s_countdown_timer = app_timer_register(1000, countdown_tick, NULL);
    ui_refresh();
  } else {
    comm_send(CMD_SHUTTER, 0);
    ui_set_toast("Shutter...");
  }
}

void app_set_timer(int seconds) {
  g.timer_s = seconds;
  persist_write_int(PERSIST_TIMER, seconds);
  ui_refresh();
}

static void do_action(uint8_t action) {
  switch (action) {
    case ACT_NONE: break;
    case ACT_PREVIEW: request_single_frame(); break;
    case ACT_TOGGLE_LIVE: app_set_live(!g.live); break;
    case ACT_SHUTTER: app_shutter_pressed(); break;
    case ACT_TIMER_PICKER: timer_picker_show(); break;
    case ACT_MENU: menu_show(); break;
    default:
      if (action >= ACT_CUSTOM_BASE) {
        int idx = action - ACT_CUSTOM_BASE;
        comm_send(CMD_TAP, idx);
        ui_set_toast(idx < g.n_names ? g.names[idx] : "Tap action");
      }
      break;
  }
}

static void handle_button(int slot) {
  if (g.countdown > 0) {
    // Select cancels a running self-timer; other buttons are ignored.
    if (slot == BTN_SELECT_SHORT || slot == BTN_SELECT_LONG) {
      cancel_countdown();
      ui_set_toast("Timer cancelled");
    }
    return;
  }
  do_action(g.buttons[slot]);
}

static void up_short(ClickRecognizerRef r, void *ctx) { handle_button(BTN_UP_SHORT); }
static void up_long(ClickRecognizerRef r, void *ctx) { handle_button(BTN_UP_LONG); }
static void select_short(ClickRecognizerRef r, void *ctx) { handle_button(BTN_SELECT_SHORT); }
static void select_long(ClickRecognizerRef r, void *ctx) { handle_button(BTN_SELECT_LONG); }
static void down_short(ClickRecognizerRef r, void *ctx) { handle_button(BTN_DOWN_SHORT); }
static void down_long(ClickRecognizerRef r, void *ctx) { handle_button(BTN_DOWN_LONG); }

static void back_click(ClickRecognizerRef r, void *ctx) {
  if (g.countdown > 0) {
    cancel_countdown();
    return;
  }
  if (g.live || g.show_frame || g.reviewing) {
    app_set_live(false);
    g.show_frame = false;
    g.reviewing = false;
    if (s_review_timer) app_timer_cancel(s_review_timer);
    s_review_timer = NULL;
    ui_refresh();
    return;
  }
  window_stack_pop_all(true);
}

static void click_config(void *ctx) {
  window_single_click_subscribe(BUTTON_ID_UP, up_short);
  window_long_click_subscribe(BUTTON_ID_UP, 500, up_long, NULL);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_short);
  window_long_click_subscribe(BUTTON_ID_SELECT, 500, select_long, NULL);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_short);
  window_long_click_subscribe(BUTTON_ID_DOWN, 500, down_long, NULL);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

// ---------------------------------------------------------------------------
// Events from the phone
// ---------------------------------------------------------------------------

void app_on_config(bool start_live) {
  if (g.status_code == STATUS_INFO && !g.status[0]) g.status_code = STATUS_OK;
  if (start_live) app_set_live(true);
  ui_refresh();
}

void app_on_hello_timeout(void) {
  snprintf(g.status, sizeof(g.status), "Phone not responding. Is Longshot installed and enabled?");
  g.status_code = STATUS_ERROR;
  ui_refresh();
}

void app_on_status(int code, const char *text) {
  g.status_code = code;
  strncpy(g.status, text, sizeof(g.status) - 1);
  g.status[sizeof(g.status) - 1] = '\0';
  if (code == STATUS_PAUSED || code == STATUS_ERROR) {
    // The phone stopped capturing; stop asking for frames.
    if (g.live) {
      g.live = false;
    }
    if (code == STATUS_ERROR && g.countdown > 0) cancel_countdown();
  }
  ui_refresh();
}

void app_on_result(bool ok, const char *text) {
  if (ok && g.vibrate) vibes_short_pulse();
  if (!ok) vibes_double_pulse();
  ui_set_toast(text[0] ? text : (ok ? "Captured" : "Shutter failed"));
}

static void review_done(void *ctx) {
  s_review_timer = NULL;
  g.reviewing = false;
  if (g.live && g.focused) comm_send(CMD_REQ_FRAME, 1);
  ui_refresh();
}

void app_on_frame_complete(bool review, int review_s) {
  if (review) {
    g.reviewing = true;
    if (s_review_timer) app_timer_cancel(s_review_timer);
    s_review_timer = app_timer_register((review_s > 0 ? review_s : 2) * 1000, review_done, NULL);
  } else {
    g.show_frame = true;
  }
  ui_refresh();
}

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

static void focus_changed(bool in_focus) {
  bool was = g.focused;
  g.focused = in_focus;
  if (!in_focus && was) {
    // Backgrounded (notification, etc.): stop all capture requests.
    if (g.countdown > 0) cancel_countdown();
    comm_send(CMD_STOP, 0);
  } else if (in_focus && !was && g.live && !g.reviewing) {
    comm_send(CMD_REQ_FRAME, 1);
  }
}

static void window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);
}

static void window_unload(Window *window) {
  layer_destroy(s_canvas);
  s_canvas = NULL;
}

static void init(void) {
  memcpy(g.buttons, DEFAULT_BUTTONS, sizeof(DEFAULT_BUTTONS));
  memcpy(g.menu, DEFAULT_MENU, sizeof(DEFAULT_MENU));
  g.menu_len = ARRAY_LENGTH(DEFAULT_MENU);
  g.contrast = 100;
  g.review_s = 2;
  g.vibrate = true;
  g.active_profile = -1;
  g.focused = true;
  g.timer_s = persist_exists(PERSIST_TIMER) ? persist_read_int(PERSIST_TIMER) : 0;
  if (g.timer_s != 0 && g.timer_s != 3 && g.timer_s != 10) g.timer_s = 0;

  frame_init();
  s_window = window_create();
  window_set_background_color(s_window, GColorBlack);
  window_set_click_config_provider(s_window, click_config);
  window_set_window_handlers(s_window, (WindowHandlers){.load = window_load, .unload = window_unload});
  window_stack_push(s_window, true);

  comm_init();
  app_focus_service_subscribe(focus_changed);
  comm_send_hello();
}

static void deinit(void) {
  // Best effort: tell the phone to stop. The phone also stops when the
  // Pebble app reports that the watchapp closed.
  comm_send(CMD_STOP, 0);
  app_focus_service_unsubscribe();
  if (s_countdown_timer) app_timer_cancel(s_countdown_timer);
  if (s_review_timer) app_timer_cancel(s_review_timer);
  if (s_toast_timer) app_timer_cancel(s_toast_timer);
  comm_deinit();
  window_destroy(s_window);
  frame_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
