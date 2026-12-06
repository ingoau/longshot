#include "longshot.h"

// ---------------------------------------------------------------------------
// Generic single-choice list window (self-timer picker, camera app picker)
// ---------------------------------------------------------------------------

typedef void (*ListSelect)(int index);

typedef struct {
  Window *window;
  MenuLayer *menu;
  const char *title;
  const char **items;
  int count;
  int selected;
  ListSelect on_select;
} ListWindow;

static ListWindow s_list;
static const char *TIMER_ITEMS[] = {"Off", "3 seconds", "10 seconds"};
static const int TIMER_VALUES[] = {0, 3, 10};

static uint16_t list_rows(MenuLayer *m, uint16_t section, void *ctx) { return s_list.count; }

static uint16_t list_sections(MenuLayer *m, void *ctx) { return 1; }

#if !defined(PBL_ROUND)
static int16_t list_header_h(MenuLayer *m, uint16_t section, void *ctx) { return MENU_CELL_BASIC_HEADER_HEIGHT; }

static void list_header(GContext *ctx, const Layer *cell, uint16_t section, void *data) {
  menu_cell_basic_header_draw(ctx, cell, s_list.title);
}
#endif

static void list_draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  menu_cell_basic_draw(ctx, cell, s_list.items[idx->row], idx->row == s_list.selected ? "Current" : NULL, NULL);
}

static void list_select(MenuLayer *m, MenuIndex *idx, void *ctx) {
  ListSelect cb = s_list.on_select;
  int row = idx->row;
  window_stack_remove(s_list.window, true);
  if (cb) cb(row);
}

static void list_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_list.menu = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_list.menu, NULL, (MenuLayerCallbacks){
      .get_num_sections = list_sections,
      .get_num_rows = list_rows,
      .get_header_height = PBL_IF_ROUND_ELSE(NULL, list_header_h),
      .draw_header = PBL_IF_ROUND_ELSE(NULL, list_header),
      .draw_row = list_draw_row,
      .select_click = list_select,
  });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_list.menu, GColorOrange, GColorBlack);
#endif
  if (s_list.selected >= 0 && s_list.selected < s_list.count) {
    menu_layer_set_selected_index(s_list.menu, MenuIndex(0, s_list.selected), MenuRowAlignCenter, false);
  }
  menu_layer_set_click_config_onto_window(s_list.menu, w);
  layer_add_child(root, menu_layer_get_layer(s_list.menu));
}

static void list_unload(Window *w) {
  menu_layer_destroy(s_list.menu);
  s_list.menu = NULL;
  window_destroy(w);
  s_list.window = NULL;
}

static void list_show(const char *title, const char **items, int count, int selected, ListSelect cb) {
  if (s_list.window) window_stack_remove(s_list.window, false);
  s_list.title = title;
  s_list.items = items;
  s_list.count = count;
  s_list.selected = selected;
  s_list.on_select = cb;
  s_list.window = window_create();
  window_set_window_handlers(s_list.window, (WindowHandlers){.load = list_load, .unload = list_unload});
  window_stack_push(s_list.window, true);
}

static void timer_chosen(int index) {
  app_set_timer(TIMER_VALUES[index]);
  ui_set_toast(index == 0 ? "Self-timer off" : TIMER_ITEMS[index]);
}

void timer_picker_show(void) {
  int sel = 0;
  for (int i = 0; i < 3; i++) if (TIMER_VALUES[i] == g.timer_s) sel = i;
  list_show("Self-timer", TIMER_ITEMS, 3, sel, timer_chosen);
}

static void profile_chosen(int index) {
  comm_send(CMD_SWITCH, index);
  ui_set_toast("Switching camera...");
}

void profile_picker_show(void) {
  if (g.n_profiles == 0) {
    ui_set_toast("No camera apps set up on the phone");
    return;
  }
  list_show("Camera app", g.profiles, g.n_profiles, g.active_profile, profile_chosen);
}

// ---------------------------------------------------------------------------
// Contrast window
// ---------------------------------------------------------------------------

#define CONTRAST_MIN 50
#define CONTRAST_MAX 200
#define CONTRAST_STEP 25

static Window *s_contrast_window;
static TextLayer *s_contrast_text;
static TextLayer *s_contrast_label;
static int s_contrast_value;
static char s_contrast_buf[8];

static void contrast_update_text(void) {
  snprintf(s_contrast_buf, sizeof(s_contrast_buf), "%d%%", s_contrast_value);
  text_layer_set_text(s_contrast_text, s_contrast_buf);
}

static void contrast_up(ClickRecognizerRef r, void *ctx) {
  if (s_contrast_value < CONTRAST_MAX) s_contrast_value += CONTRAST_STEP;
  contrast_update_text();
}

static void contrast_down(ClickRecognizerRef r, void *ctx) {
  if (s_contrast_value > CONTRAST_MIN) s_contrast_value -= CONTRAST_STEP;
  contrast_update_text();
}

static void contrast_select(ClickRecognizerRef r, void *ctx) {
  g.contrast = s_contrast_value;
  comm_send(CMD_CONTRAST, s_contrast_value);
  window_stack_remove(s_contrast_window, true);
  ui_set_toast("Contrast saved");
}

static void contrast_click_config(void *ctx) {
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 150, contrast_up);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 150, contrast_down);
  window_single_click_subscribe(BUTTON_ID_SELECT, contrast_select);
}

static void contrast_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect b = layer_get_bounds(root);
  s_contrast_label = text_layer_create(GRect(0, b.size.h / 2 - 60, b.size.w, 30));
  text_layer_set_text(s_contrast_label, "Contrast");
  text_layer_set_font(s_contrast_label, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD));
  text_layer_set_text_alignment(s_contrast_label, GTextAlignmentCenter);
  layer_add_child(root, text_layer_get_layer(s_contrast_label));

  s_contrast_text = text_layer_create(GRect(0, b.size.h / 2 - 24, b.size.w, 50));
  text_layer_set_font(s_contrast_text, fonts_get_system_font(FONT_KEY_BITHAM_42_BOLD));
  text_layer_set_text_alignment(s_contrast_text, GTextAlignmentCenter);
  layer_add_child(root, text_layer_get_layer(s_contrast_text));
  contrast_update_text();
}

static void contrast_unload(Window *w) {
  text_layer_destroy(s_contrast_text);
  text_layer_destroy(s_contrast_label);
  window_destroy(w);
  s_contrast_window = NULL;
}

void contrast_window_show(void) {
  if (s_contrast_window) return;
  s_contrast_value = g.contrast;
  if (s_contrast_value < CONTRAST_MIN) s_contrast_value = CONTRAST_MIN;
  if (s_contrast_value > CONTRAST_MAX) s_contrast_value = CONTRAST_MAX;
  s_contrast_window = window_create();
  window_set_click_config_provider(s_contrast_window, contrast_click_config);
  window_set_window_handlers(s_contrast_window, (WindowHandlers){.load = contrast_load, .unload = contrast_unload});
  window_stack_push(s_contrast_window, true);
}

// ---------------------------------------------------------------------------
// Main menu: ordered list pushed from the phone
// ---------------------------------------------------------------------------

typedef struct {
  uint8_t item;
  int8_t index;  // custom action index for MENU_CUSTOM_ACTIONS
} MenuRow;

#define MAX_ROWS (MAX_MENU + MAX_NAMES)

static Window *s_menu_window;
static MenuLayer *s_menu;
static MenuRow s_rows[MAX_ROWS];
static int s_row_count;
static char s_subtitle[24];

static void build_rows(void) {
  s_row_count = 0;
  for (int i = 0; i < g.menu_len && s_row_count < MAX_ROWS; i++) {
    uint8_t item = g.menu[i];
    if (item == MENU_CUSTOM_ACTIONS) {
      for (int k = 0; k < g.n_names && s_row_count < MAX_ROWS; k++) {
        s_rows[s_row_count++] = (MenuRow){.item = item, .index = k};
      }
    } else if (item >= MENU_SELF_TIMER && item <= MENU_SWITCH_CAMERA) {
      s_rows[s_row_count++] = (MenuRow){.item = item, .index = -1};
    }
  }
}

static uint16_t menu_rows(MenuLayer *m, uint16_t section, void *ctx) { return s_row_count > 0 ? s_row_count : 1; }

static void menu_draw_row(GContext *ctx, const Layer *cell, MenuIndex *idx, void *data) {
  if (s_row_count == 0) {
    menu_cell_basic_draw(ctx, cell, "Menu is empty", "Set it up on the phone", NULL);
    return;
  }
  MenuRow *row = &s_rows[idx->row];
  const char *title = "";
  const char *subtitle = NULL;
  switch (row->item) {
    case MENU_SELF_TIMER:
      title = "Self-timer";
      if (g.timer_s == 0) {
        subtitle = "Off";
      } else {
        snprintf(s_subtitle, sizeof(s_subtitle), "%d seconds", g.timer_s);
        subtitle = s_subtitle;
      }
      break;
    case MENU_LIVE:
      title = "Live preview";
      subtitle = g.live ? "On" : "Off";
      break;
    case MENU_CUSTOM_ACTIONS:
      title = row->index < g.n_names ? g.names[row->index] : "Tap action";
      subtitle = "Custom tap";
      break;
    case MENU_CONTRAST:
      title = "Contrast";
      snprintf(s_subtitle, sizeof(s_subtitle), "%d%%", g.contrast);
      subtitle = s_subtitle;
      break;
    case MENU_REVIEW_LAST:
      title = "Review last shot";
      break;
    case MENU_SWITCH_CAMERA:
      title = "Switch camera app";
      subtitle = g.camera_name[0] ? g.camera_name : NULL;
      break;
  }
  menu_cell_basic_draw(ctx, cell, title, subtitle, NULL);
}

static void menu_select(MenuLayer *m, MenuIndex *idx, void *ctx) {
  if (s_row_count == 0) return;
  MenuRow row = s_rows[idx->row];
  switch (row.item) {
    case MENU_SELF_TIMER:
      app_set_timer(g.timer_s == 0 ? 3 : (g.timer_s == 3 ? 10 : 0));
      menu_layer_reload_data(s_menu);
      break;
    case MENU_LIVE:
      app_set_live(!g.live);
      menu_layer_reload_data(s_menu);
      break;
    case MENU_CUSTOM_ACTIONS:
      window_stack_remove(s_menu_window, true);
      comm_send(CMD_TAP, row.index);
      ui_set_toast(row.index < g.n_names ? g.names[row.index] : "Tap action");
      break;
    case MENU_CONTRAST:
      contrast_window_show();
      break;
    case MENU_REVIEW_LAST:
      window_stack_remove(s_menu_window, true);
      comm_send(CMD_REVIEW_LAST, 0);
      break;
    case MENU_SWITCH_CAMERA:
      profile_picker_show();
      break;
  }
}

static void menu_appear(Window *w) {
  if (s_menu) menu_layer_reload_data(s_menu);
}

static void menu_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  build_rows();
  s_menu = menu_layer_create(layer_get_bounds(root));
  menu_layer_set_callbacks(s_menu, NULL, (MenuLayerCallbacks){
      .get_num_rows = menu_rows,
      .draw_row = menu_draw_row,
      .select_click = menu_select,
  });
#if defined(PBL_COLOR)
  menu_layer_set_highlight_colors(s_menu, GColorOrange, GColorBlack);
#endif
  menu_layer_set_click_config_onto_window(s_menu, w);
  layer_add_child(root, menu_layer_get_layer(s_menu));
}

static void menu_unload(Window *w) {
  menu_layer_destroy(s_menu);
  s_menu = NULL;
  window_destroy(w);
  s_menu_window = NULL;
}

void menu_show(void) {
  if (s_menu_window) return;
  s_menu_window = window_create();
  window_set_window_handlers(s_menu_window, (WindowHandlers){
      .load = menu_load,
      .appear = menu_appear,
      .unload = menu_unload,
  });
  window_stack_push(s_menu_window, true);
}
