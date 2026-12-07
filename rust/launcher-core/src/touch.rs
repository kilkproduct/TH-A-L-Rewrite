//! Pure-`std` Rust implementation of `TouchBoard` geometry, hit-testing, analog stick vector
//! & floating re-anchor math, 8-way digital direction quantization, `MenuScroller`,
//! `KeyPulseQueue`, `MinHoldTracker`, `Presses` multi-touch state, and `TouchPreferences`.

use std::collections::VecDeque;

pub const DIAGONAL_RATIO: f32 = 0.45;
pub const STICK_DEAD_ZONE_DP: f32 = 6.0;
pub const DEAD_ZONE_DP: f32 = 56.0;
pub const CLUSTER_WIDTH_FRACTION: f32 = 0.46;
pub const CLUSTER_HEIGHT_FRACTION: f32 = 0.52;
pub const CLUSTER_MARGIN_FRACTION: f32 = 0.02;
pub const COLUMNS: i32 = 3;
pub const PAUSE_SIZE_FRACTION: f32 = 0.11;
pub const PAUSE_MARGIN_FRACTION: f32 = 0.02;
pub const FULL_THROW_FRACTION: f32 = 0.06;
pub const CENTRE_DEAD_ZONE_DP: f32 = 2.5;
pub const REANCHOR_TOLERANCE: f32 = 0.001;
pub const PAUSE_SCROLL_STEP_FRACTION: f32 = 0.075;

pub const PULSE_HOLD_MS: i64 = 50;
pub const PULSE_GAP_MS: i64 = 50;
pub const MIN_BUTTON_HOLD_MS: i64 = 50;
pub const MAX_QUEUED_PULSES: usize = 6;

// Android keycodes matching `SdlKey.kt`
pub const KEYCODE_DPAD_UP: i32 = 19;
pub const KEYCODE_DPAD_DOWN: i32 = 20;
pub const KEYCODE_DPAD_LEFT: i32 = 21;
pub const KEYCODE_DPAD_RIGHT: i32 = 22;
pub const KEYCODE_C: i32 = 31;
pub const KEYCODE_S: i32 = 47;
pub const KEYCODE_X: i32 = 52;
pub const KEYCODE_Z: i32 = 54;
pub const KEYCODE_SHIFT_LEFT: i32 = 59;
pub const KEYCODE_ESCAPE: i32 = 111;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Handedness {
    Right = 0,
    Left = 1,
}

impl Handedness {
    pub fn from_i32(v: i32) -> Self {
        if v == 0 {
            Handedness::Right
        } else {
            Handedness::Left
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Direction {
    None = 0,
    Up = 1,
    Down = 2,
    Left = 3,
    Right = 4,
    UpLeft = 5,
    UpRight = 6,
    DownLeft = 7,
    DownRight = 8,
}

#[derive(Debug, Clone, Copy)]
pub struct ControlSpec {
    pub index: usize,
    pub name: &'static str,
    pub column: i32,
    pub row: i32,
    pub column_span: i32,
    pub row_span: i32,
    pub is_corner: bool,
}

pub const CONTROLS: [ControlSpec; 5] = [
    ControlSpec {
        index: 0,
        name: "FOCUS",
        column: 0,
        row: 0,
        column_span: 1,
        row_span: 1,
        is_corner: false,
    },
    ControlSpec {
        index: 1,
        name: "SHOOT",
        column: 1,
        row: 0,
        column_span: 2,
        row_span: 1,
        is_corner: false,
    },
    ControlSpec {
        index: 2,
        name: "BOMB",
        column: 0,
        row: 1,
        column_span: 2,
        row_span: 1,
        is_corner: false,
    },
    ControlSpec {
        index: 3,
        name: "AUTO",
        column: 2,
        row: 1,
        column_span: 1,
        row_span: 1,
        is_corner: false,
    },
    ControlSpec {
        index: 4,
        name: "PAUSE",
        column: 0,
        row: 0,
        column_span: 1,
        row_span: 1,
        is_corner: true,
    },
];

pub fn is_left_handed_pref(stored: Option<&str>) -> bool {
    stored != Some("right")
}

pub fn pref_value_for(left_handed: bool) -> &'static str {
    if left_handed {
        "left"
    } else {
        "right"
    }
}

pub fn cluster_box(width: f32, height: f32, handedness: Handedness) -> [f32; 4] {
    let margin = height * CLUSTER_MARGIN_FRACTION;
    let cluster_width = (height * CLUSTER_WIDTH_FRACTION).min(width - 2.0 * margin);
    let cluster_height = height * CLUSTER_HEIGHT_FRACTION;
    let cluster_left = if handedness == Handedness::Right {
        width - margin - cluster_width
    } else {
        margin
    };
    let cluster_top = height - margin - cluster_height;
    [cluster_left, cluster_top, cluster_width, cluster_height]
}

pub fn control_rect(control_idx: usize, width: f32, height: f32, handedness: Handedness) -> [f32; 4] {
    let c = &CONTROLS[control_idx.min(4)];
    if c.is_corner {
        let size = (height * PAUSE_SIZE_FRACTION).min(width * 0.25);
        let margin = height * PAUSE_MARGIN_FRACTION;
        let left = if handedness == Handedness::Right {
            width - margin - size
        } else {
            margin
        };
        return [left, margin, left + size, margin + size];
    }

    let [cluster_left, cluster_top, cluster_width, cluster_height] =
        cluster_box(width, height, handedness);
    let cell_w = cluster_width / 3.0;
    let cell_h = cluster_height / 2.0;
    let col = if handedness == Handedness::Right {
        c.column
    } else {
        COLUMNS - c.column - c.column_span
    };
    let left = cluster_left + (col as f32) * cell_w;
    let top = cluster_top + (c.row as f32) * cell_h;
    [
        left,
        top,
        left + (c.column_span as f32) * cell_w,
        top + (c.row_span as f32) * cell_h,
    ]
}

pub fn hit_test(
    control_idx: usize,
    x: f32,
    y: f32,
    width: f32,
    height: f32,
    handedness: Handedness,
) -> bool {
    let r = control_rect(control_idx, width, height, handedness);
    x >= r[0] && x < r[2] && y >= r[1] && y < r[3]
}

pub fn button_at(
    x: f32,
    y: f32,
    width: f32,
    height: f32,
    handedness: Handedness,
    include_auto: bool,
) -> Option<usize> {
    for c in &CONTROLS {
        if !include_auto && c.index == 3 {
            continue;
        }
        if hit_test(c.index, x, y, width, height, handedness) {
            return Some(c.index);
        }
    }
    None
}

pub fn in_dead_zone(x: f32, y: f32, width: f32, height: f32, handedness: Handedness) -> bool {
    let zone = height * DEAD_ZONE_DP / 360.0;
    let [cl, ct, cw, _ch] = cluster_box(width, height, handedness);
    if x >= cl - zone && x <= cl + cw + zone && y >= ct - zone {
        return true;
    }
    let pause = control_rect(4, width, height, handedness);
    let near_pause = if handedness == Handedness::Right {
        x >= pause[0] - zone
    } else {
        x <= pause[0] + (pause[2] - pause[0]) + zone
    };
    near_pause && y <= pause[3] + zone
}

pub fn steers_at(
    x: f32,
    y: f32,
    width: f32,
    height: f32,
    handedness: Handedness,
    already_steering: bool,
    include_auto: bool,
) -> bool {
    if already_steering {
        return true;
    }
    if button_at(x, y, width, height, handedness, include_auto).is_some() {
        return false;
    }
    !in_dead_zone(x, y, width, height, handedness)
}

pub fn full_throw_of(height: f32) -> f32 {
    let centre = (height * CENTRE_DEAD_ZONE_DP / 360.0).min(height * FULL_THROW_FRACTION * 0.5);
    (height * FULL_THROW_FRACTION).max(centre * 2.0)
}

pub fn vector_of(origin_x: f32, origin_y: f32, x: f32, y: f32, height: f32) -> [f32; 3] {
    let dx = x - origin_x;
    let dy = y - origin_y;
    let dist = (dx * dx + dy * dy).sqrt();
    let centre = (height * CENTRE_DEAD_ZONE_DP / 360.0).min(height * FULL_THROW_FRACTION * 0.5);
    if dist <= centre {
        return [0.0, 0.0, 0.0];
    }
    let full = full_throw_of(height);
    let mag = (dist / full).min(1.0);
    [dx / dist * mag, dy / dist * mag, mag]
}

pub fn reanchor(origin_x: f32, origin_y: f32, x: f32, y: f32, height: f32) -> Option<[f32; 2]> {
    let dx = x - origin_x;
    let dy = y - origin_y;
    let dist = (dx * dx + dy * dy).sqrt();
    let full = full_throw_of(height);
    if dist <= full * (1.0 + REANCHOR_TOLERANCE) {
        return None;
    }
    Some([x - dx / dist * full, y - dy / dist * full])
}

pub fn direction_of(origin_x: f32, origin_y: f32, x: f32, y: f32, screen_width: f32) -> Direction {
    let dx = x - origin_x;
    let dy = y - origin_y;
    let dead = screen_width * STICK_DEAD_ZONE_DP / 360.0;
    let abs_x = dx.abs();
    let abs_y = dy.abs();
    if abs_x < dead && abs_y < dead {
        return Direction::None;
    }
    let horiz = if dx <= -dead {
        -1
    } else if dx >= dead {
        1
    } else {
        0
    };
    let vert = if dy <= -dead {
        -1
    } else if dy >= dead {
        1
    } else {
        0
    };
    if horiz == 0 && vert == 0 {
        return Direction::None;
    }
    let diag = horiz != 0 && vert != 0 && abs_x.min(abs_y) >= abs_x.max(abs_y) * DIAGONAL_RATIO;
    match (diag, vert, horiz) {
        (true, -1, -1) => Direction::UpLeft,
        (true, -1, 1) => Direction::UpRight,
        (true, 1, -1) => Direction::DownLeft,
        (true, 1, 1) => Direction::DownRight,
        (_, -1, _) => Direction::Up,
        (_, 1, _) => Direction::Down,
        (_, _, -1) => Direction::Left,
        _ => Direction::Right,
    }
}

pub fn is_action_button_key(keycode: i32) -> bool {
    matches!(
        keycode,
        KEYCODE_Z | KEYCODE_S | KEYCODE_X | KEYCODE_C | KEYCODE_ESCAPE
    )
}

/// Pure-Rust 2D menu / name-entry swipe scroller.
#[derive(Debug, Default, Clone)]
pub struct MenuScrollerState {
    pub active_pointer: Option<i32>,
    pub anchor_x: f32,
    pub anchor_y: f32,
}

impl MenuScrollerState {
    pub fn on_move(
        &mut self,
        pointer_id: i32,
        x: f32,
        y: f32,
        width: f32,
        height: f32,
        handedness: Handedness,
        suppressed_pointer: Option<i32>,
        include_auto: bool,
    ) -> Vec<i32> {
        if Some(pointer_id) == suppressed_pointer {
            return Vec::new();
        }
        if self.active_pointer.is_none() {
            if button_at(x, y, width, height, handedness, include_auto).is_some() {
                return Vec::new();
            }
            self.active_pointer = Some(pointer_id);
            self.anchor_x = x;
            self.anchor_y = y;
            return Vec::new();
        }
        if self.active_pointer != Some(pointer_id) {
            return Vec::new();
        }
        let step = (height * PAUSE_SCROLL_STEP_FRACTION).max(1.0);
        let mut emitted = Vec::new();
        while emitted.len() < MAX_QUEUED_PULSES {
            let dx = x - self.anchor_x;
            let dy = y - self.anchor_y;
            let abs_dx = dx.abs();
            let abs_dy = dy.abs();
            if abs_dx < step && abs_dy < step {
                break;
            }
            if abs_dx >= abs_dy {
                if dx > 0.0 {
                    emitted.push(KEYCODE_DPAD_RIGHT);
                    self.anchor_x += step;
                } else {
                    emitted.push(KEYCODE_DPAD_LEFT);
                    self.anchor_x -= step;
                }
                if abs_dy < step {
                    self.anchor_y = y;
                }
            } else {
                if dy > 0.0 {
                    emitted.push(KEYCODE_DPAD_DOWN);
                    self.anchor_y += step;
                } else {
                    emitted.push(KEYCODE_DPAD_UP);
                    self.anchor_y -= step;
                }
                if abs_dx < step {
                    self.anchor_x = x;
                }
            }
        }
        if emitted.len() >= MAX_QUEUED_PULSES {
            self.anchor_x = x;
            self.anchor_y = y;
        }
        emitted
    }

    pub fn on_release(&mut self, pointer_id: i32) {
        if self.active_pointer == Some(pointer_id) {
            self.active_pointer = None;
        }
    }

    pub fn clear(&mut self) {
        self.active_pointer = None;
    }
}

/// Timed FIFO pulse queue for discrete pause-menu / keyboard steps.
#[derive(Debug, Default, Clone)]
pub struct KeyPulseQueueState {
    pending: VecDeque<i32>,
    active: Option<i32>,
    active_until_ms: i64,
    cooldown_until_ms: i64,
}

impl KeyPulseQueueState {
    fn opposite_of(key: i32) -> Option<i32> {
        match key {
            KEYCODE_DPAD_LEFT => Some(KEYCODE_DPAD_RIGHT),
            KEYCODE_DPAD_RIGHT => Some(KEYCODE_DPAD_LEFT),
            KEYCODE_DPAD_UP => Some(KEYCODE_DPAD_DOWN),
            KEYCODE_DPAD_DOWN => Some(KEYCODE_DPAD_UP),
            _ => None,
        }
    }

    fn advance(&mut self, now_ms: i64) {
        if self.active.is_some() && now_ms >= self.active_until_ms {
            self.active = None;
            self.cooldown_until_ms = now_ms + PULSE_GAP_MS;
        }
        if self.active.is_none() && !self.pending.is_empty() && now_ms >= self.cooldown_until_ms {
            self.active = self.pending.pop_front();
            self.active_until_ms = now_ms + PULSE_HOLD_MS;
        }
    }

    pub fn enqueue(&mut self, key: i32, now_ms: i64) {
        self.advance(now_ms);
        if let Some(opp) = Self::opposite_of(key) {
            self.pending.retain(|&k| k != opp);
        }
        if self.active.is_none() && now_ms >= self.cooldown_until_ms && self.pending.is_empty() {
            self.active = Some(key);
            self.active_until_ms = now_ms + PULSE_HOLD_MS;
            return;
        }
        if self.pending.len() < MAX_QUEUED_PULSES {
            self.pending.push_back(key);
        }
    }

    pub fn active_key(&mut self, now_ms: i64) -> Option<i32> {
        self.advance(now_ms);
        self.active
    }

    pub fn next_deadline_ms(&mut self, now_ms: i64) -> Option<i64> {
        self.advance(now_ms);
        if self.active.is_some() {
            Some(self.active_until_ms)
        } else if !self.pending.is_empty() {
            Some(self.cooldown_until_ms)
        } else {
            None
        }
    }

    pub fn clear(&mut self) {
        self.pending.clear();
        self.active = None;
        self.active_until_ms = 0;
        self.cooldown_until_ms = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cluster_vector_reanchor_and_pulse_queue_behave_deterministically() {
        let left_shoot = control_rect(1, 1920.0, 1080.0, Handedness::Left);
        let right_shoot = control_rect(1, 1920.0, 1080.0, Handedness::Right);
        assert!(left_shoot[0] < 960.0);
        assert!(right_shoot[0] > 960.0);

        let v0 = vector_of(500.0, 500.0, 501.0, 500.0, 1080.0);
        assert_eq!(v0, [0.0, 0.0, 0.0]);

        let v_full = vector_of(500.0, 500.0, 700.0, 500.0, 1080.0);
        assert!((v_full[0] - 1.0).abs() < 1e-5);
        assert!((v_full[2] - 1.0).abs() < 1e-5);

        let moved = reanchor(500.0, 500.0, 700.0, 500.0, 1080.0).unwrap();
        assert!(reanchor(moved[0], moved[1], 700.0, 500.0, 1080.0).is_none());

        let mut q = KeyPulseQueueState::default();
        q.enqueue(KEYCODE_DPAD_DOWN, 100);
        q.enqueue(KEYCODE_DPAD_DOWN, 105);
        assert_eq!(q.active_key(110), Some(KEYCODE_DPAD_DOWN));
        assert_eq!(q.active_key(160), None); // gap
        assert_eq!(q.active_key(210), Some(KEYCODE_DPAD_DOWN));
    }
}
