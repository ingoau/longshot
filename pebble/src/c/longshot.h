#pragma once
#include <pebble.h>

// ---------------------------------------------------------------------------
// Protocol shared with the Android app (android/.../pebble/Protocol.kt).
// Keep both sides in sync.
// ---------------------------------------------------------------------------

// Watch -> phone commands (MESSAGE_KEY_Cmd)
enum {
  CMD_HELLO = 1,        // Width, Height, Color, Round, Inbox, Text=platform
  CMD_REQ_FRAME = 2,    // Arg: 0 = single frame, 1 = live
  CMD_FRAME_ACK = 3,    // FrameId, Arg: 1 = send another (live), 0 = stop
  CMD_SHUTTER = 4,
  CMD_TAP = 5,          // Arg: custom tap action index
  CMD_STOP = 6,         // stop all capture (closed / backgrounded / live off)
  CMD_CONTRAST = 7,     // Arg: contrast percent
  CMD_SWITCH = 8,       // Arg: profile index
  CMD_REVIEW_LAST = 9,
};

// Phone -> watch commands
enum {
  CMD_CONFIG = 20,  // Buttons, Menu, Names, Profiles, Text=camera, Flags, Contrast, Review, Arg=active profile
  CMD_FRAME = 21,   // FrameId, Offset, Total, Data [+ Width, Height, Format, Flags, Review on offset 0]
  CMD_STATUS = 22,  // Status, Text
  CMD_RESULT = 23,  // Arg: 1 = success, 0 = failure; Text
};

// Status codes (MESSAGE_KEY_Status)
enum {
  STATUS_OK = 0,
  STATUS_INFO = 1,
  STATUS_ERROR = 2,
  STATUS_PAUSED = 3,
};

// Config flags
#define CFG_FLAG_START_LIVE 0x01
#define CFG_FLAG_VIBRATE 0x02

// Frame flags
#define FRAME_FLAG_REVIEW 0x01

// Frame formats
#define FRAME_FMT_1BIT 0
#define FRAME_FMT_8BIT 1

// Button actions
enum {
  ACT_NONE = 0,
  ACT_PREVIEW = 1,
  ACT_TOGGLE_LIVE = 2,
  ACT_SHUTTER = 3,
  ACT_TIMER_PICKER = 4,
  ACT_MENU = 5,
  ACT_CUSTOM_BASE = 16,  // 16 + custom tap action index
};

// Button slots in the mapping
enum {
  BTN_UP_SHORT = 0,
  BTN_UP_LONG,
  BTN_SELECT_SHORT,
  BTN_SELECT_LONG,
  BTN_DOWN_SHORT,
  BTN_DOWN_LONG,
  BTN_COUNT
};

// Menu items
enum {
  MENU_SELF_TIMER = 1,
  MENU_LIVE = 2,
  MENU_CUSTOM_ACTIONS = 3,
  MENU_CONTRAST = 4,
  MENU_REVIEW_LAST = 5,
  MENU_SWITCH_CAMERA = 6,
};

#define MAX_MENU 12
#define MAX_NAMES 8
#define MAX_PROFILES 12

// ---------------------------------------------------------------------------
// App state
// ---------------------------------------------------------------------------
typedef struct {
  bool configured;
  uint8_t buttons[BTN_COUNT];
  uint8_t menu[MAX_MENU];
  int menu_len;
  char names_buf[200];
  const char *names[MAX_NAMES];
  int n_names;
  char profiles_buf[360];
  const char *profiles[MAX_PROFILES];
  int n_profiles;
  int active_profile;
  char camera_name[40];
  char status[100];
  int status_code;
  char toast[60];
  bool vibrate;
  int contrast;
  int review_s;
  bool live;
  int timer_s;  // 0, 3 or 10 (persisted)
  int countdown;  // >0 while the self-timer runs
  bool reviewing;
  bool show_frame;
  bool focused;
} State;

extern State g;

// main.c
void ui_refresh(void);
void ui_set_toast(const char *text);
void app_set_live(bool live);
void app_shutter_pressed(void);
void app_set_timer(int seconds);
void app_on_config(bool first);
void app_on_status(int code, const char *text);
void app_on_result(bool ok, const char *text);
void app_on_frame_complete(bool review, int review_s);
void app_on_hello_timeout(void);

// comm.c
void comm_init(void);
void comm_deinit(void);
void comm_send(uint8_t cmd, int32_t arg);
void comm_send_frame_ack(uint32_t frame_id, bool more);
void comm_send_hello(void);
uint32_t comm_inbox_size(void);

// frame.c
void frame_init(void);
void frame_deinit(void);
void frame_handle_chunk(DictionaryIterator *it);
GBitmap *frame_bitmap(void);
void frame_clear(void);

// menus.c
void menu_show(void);
void timer_picker_show(void);
void profile_picker_show(void);
void contrast_window_show(void);
