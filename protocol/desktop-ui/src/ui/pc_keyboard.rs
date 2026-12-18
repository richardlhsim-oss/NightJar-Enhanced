//! Translucent Obsidian Ruby On-Screen PC Keyboard overlay (Esc, F1–F12, Tab, sticky/latching
//! Shift/Ctrl/Win/Alt modifiers, Arrows, Del/Home/End/PgUp/PgDn, and full QWERTY rows).
//!
//! Works equally well with touch, mouse, or gamepad navigation so users on iPhone/iPad can send
//! PC combos like Ctrl+Alt+Del, Alt+Tab, or function keys without an external keyboard.

use egui::{Align2, Color32, Context, CornerRadius, Id, Order, Sense, Stroke, StrokeKind, Vec2, vec2};

use crate::strings::{en, tr};
use crate::theme::{obsidian_ruby as ob, semibold, text};

/// Windows virtual-key + Moonlight modifier event emitted by the On-Screen PC Keyboard.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PcKeyEvent {
    pub vk: u16,
    pub down: bool,
    pub modifiers: u8,
    pub flags: u8,
}

const MOD_SHIFT: u8 = 0x01;
const MOD_CTRL: u8 = 0x02;
const MOD_ALT: u8 = 0x04;
const MOD_META: u8 = 0x08;
const MOD_EXTENDED: u8 = 0x10;

/// Sticky/latching modifier state for the PC Keyboard overlay.
#[derive(Clone, Debug, Default)]
pub struct PcKeyboardState {
    pub visible: bool,
    pub shift: bool,
    pub ctrl: bool,
    pub alt: bool,
    pub meta: bool,
}

impl PcKeyboardState {
    pub fn modifiers(&self) -> u8 {
        let mut m = 0u8;
        if self.shift {
            m |= MOD_SHIFT;
        }
        if self.ctrl {
            m |= MOD_CTRL;
        }
        if self.alt {
            m |= MOD_ALT;
        }
        if self.meta {
            m |= MOD_META;
        }
        m
    }

    /// Toggles a sticky modifier and emits the corresponding key-down or key-up event.
    pub fn toggle_modifier(&mut self, vk: u16, out: &mut Vec<PcKeyEvent>) {
        let flag = match vk {
            0xA0 => &mut self.shift,
            0xA2 => &mut self.ctrl,
            0xA4 => &mut self.alt,
            0x5B => &mut self.meta,
            _ => return,
        };
        *flag = !*flag;
        let down = *flag;
        out.push(PcKeyEvent {
            vk,
            down,
            modifiers: self.modifiers(),
            flags: 0,
        });
    }

    /// Emits a key tap (down + up) with currently latched modifiers, then releases sticky
    /// modifiers cleanly so single combos like `Ctrl+C` or `Alt+F4` feel natural.
    pub fn tap_key(&mut self, vk: u16, extended: bool, out: &mut Vec<PcKeyEvent>) {
        let mods = self.modifiers() | if extended { MOD_EXTENDED } else { 0 };
        out.push(PcKeyEvent {
            vk,
            down: true,
            modifiers: mods,
            flags: 0,
        });
        out.push(PcKeyEvent {
            vk,
            down: false,
            modifiers: mods,
            flags: 0,
        });
        self.release_modifiers(out);
    }

    /// Releases every currently latched sticky modifier.
    pub fn release_modifiers(&mut self, out: &mut Vec<PcKeyEvent>) {
        for (vk, active) in [
            (0xA0u16, &mut self.shift),
            (0xA2, &mut self.ctrl),
            (0xA4, &mut self.alt),
            (0x5B, &mut self.meta),
        ] {
            if *active {
                *active = false;
                out.push(PcKeyEvent {
                    vk,
                    down: false,
                    modifiers: 0,
                    flags: 0,
                });
            }
        }
    }
}

#[derive(Clone, Copy)]
struct KeyDef {
    label: &'static str,
    vk: u16,
    weight: f32,
    is_mod: bool,
    extended: bool,
}

const fn k(label: &'static str, vk: u16) -> KeyDef {
    KeyDef { label, vk, weight: 1.0, is_mod: false, extended: false }
}

const fn kw(label: &'static str, vk: u16, weight: f32) -> KeyDef {
    KeyDef { label, vk, weight, is_mod: false, extended: false }
}

const fn km(label: &'static str, vk: u16, weight: f32) -> KeyDef {
    KeyDef { label, vk, weight, is_mod: true, extended: false }
}

const fn ke(label: &'static str, vk: u16, weight: f32) -> KeyDef {
    KeyDef { label, vk, weight, is_mod: false, extended: true }
}

const ROW_FN: &[KeyDef] = &[
    kw("Esc", 0x1B, 1.3),
    k("F1", 0x70), k("F2", 0x71), k("F3", 0x72), k("F4", 0x73),
    k("F5", 0x74), k("F6", 0x75), k("F7", 0x76), k("F8", 0x77),
    k("F9", 0x78), k("F10", 0x79), k("F11", 0x7A), k("F12", 0x7B),
    ke(en("Del"), 0x2E, 1.3),
];

const ROW_NUM: &[KeyDef] = &[
    k("`", 0xC0), k("1", 0x31), k("2", 0x32), k("3", 0x33), k("4", 0x34),
    k("5", 0x35), k("6", 0x36), k("7", 0x37), k("8", 0x38), k("9", 0x39),
    k("0", 0x30), k("-", 0xBD), k("=", 0xBB), kw("⌫", 0x08, 1.6),
];

const ROW_TOP: &[KeyDef] = &[
    kw("Tab", 0x09, 1.4),
    k("Q", 0x51), k("W", 0x57), k("E", 0x45), k("R", 0x52), k("T", 0x54),
    k("Y", 0x59), k("U", 0x55), k("I", 0x49), k("O", 0x4F), k("P", 0x50),
    k("[", 0xDB), k("]", 0xDD), kw("\\", 0xDC, 1.2),
];

const ROW_MID: &[KeyDef] = &[
    ke(en("Home"), 0x24, 1.5),
    k("A", 0x41), k("S", 0x53), k("D", 0x44), k("F", 0x46), k("G", 0x47),
    k("H", 0x48), k("J", 0x4A), k("K", 0x4B), k("L", 0x4C),
    k(";", 0xBA), k("'", 0xDE), kw(en("Enter"), 0x0D, 2.0),
];

const ROW_BOT: &[KeyDef] = &[
    km(en("Shift"), 0xA0, 1.8),
    k("Z", 0x5A), k("X", 0x58), k("C", 0x43), k("V", 0x56), k("B", 0x42),
    k("N", 0x4E), k("M", 0x4D), k(",", 0xBC), k(".", 0xBE), k("/", 0xBF),
    ke("↑", 0x26, 1.2), ke("End", 0x23, 1.4),
];

const ROW_MOD: &[KeyDef] = &[
    km(en("Ctrl"), 0xA2, 1.4),
    km("Win", 0x5B, 1.3),
    km("Alt", 0xA4, 1.3),
    kw(en("Space"), 0x20, 4.8),
    ke("PgUp", 0x21, 1.2),
    ke("PgDn", 0x22, 1.2),
    ke("←", 0x25, 1.1),
    ke("↓", 0x28, 1.1),
    ke("→", 0x27, 1.1),
];

const ALL_ROWS: &[&[KeyDef]] = &[ROW_FN, ROW_NUM, ROW_TOP, ROW_MID, ROW_BOT, ROW_MOD];

/// Draws the translucent Obsidian Ruby On-Screen PC Keyboard above the bottom safe area.
/// Returns any host key events produced on this frame.
pub fn draw(ctx: &Context, state: &mut PcKeyboardState) -> Vec<PcKeyEvent> {
    let mut events = Vec::new();
    if !state.visible {
        return events;
    }
    let safe = super::safe_area::safe_area(ctx);
    let screen = ctx.content_rect();
    let max_w = (screen.width() - safe.left - safe.right - 16.0).clamp(300.0, 920.0);
    let row_h = if screen.height() < 450.0 { 32.0 } else { 40.0 };
    let gap = 4.0;

    egui::Area::new(Id::unique("nightjar-pc-keyboard"))
        .order(Order::Foreground)
        .interactable(true)
        .fade_in(false)
        .anchor(Align2::CENTER_BOTTOM, vec2(0.0, -(safe.bottom + 8.0)))
        .show(ctx, |ui| {
            ui.set_max_width(max_w);
            super::stream_hud::capsule(
                ui,
                egui::Margin::symmetric(10, 8),
                super::stream_hud::CAPSULE_RADIUS,
                |ui| {
                    ui.horizontal(|ui| {
                        ui.label(
                            egui::RichText::new(tr("PC keyboard"))
                                .font(semibold(text::CAPTION))
                                .color(ob::SURFACE_HUD_LABEL),
                        );
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if ui.button(tr("Close")).clicked() {
                                state.release_modifiers(&mut events);
                                state.visible = false;
                            }
                        });
                    });
                    ui.add_space(4.0);
                    let avail_w = (max_w - 20.0).max(280.0);
                    for (r_idx, row) in ALL_ROWS.iter().enumerate() {
                        let total_w: f32 = row.iter().map(|k| k.weight).sum();
                        let gaps = gap * (row.len().saturating_sub(1) as f32);
                        let unit = ((avail_w - gaps) / total_w).max(16.0);
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing = Vec2::splat(gap);
                            for (c_idx, key) in row.iter().enumerate() {
                                let w = (unit * key.weight).floor();
                                let (rect, resp) =
                                    ui.allocate_exact_size(vec2(w, row_h), Sense::click());
                                let active = key.is_mod
                                    && match key.vk {
                                        0xA0 => state.shift,
                                        0xA2 => state.ctrl,
                                        0xA4 => state.alt,
                                        0x5B => state.meta,
                                        _ => false,
                                    };
                                let pressed = resp.is_pointer_button_down_on();
                                let fill = if active || pressed {
                                    ob::RUBY_FILL
                                } else if resp.hovered() {
                                    ob::NIGHT_SURFACE_HIGHEST
                                } else {
                                    Color32::from_rgba_unmultiplied(28, 28, 34, 215)
                                };
                                let rim = if active {
                                    ob::RUBY_TEXT
                                } else {
                                    ob::SURFACE_HUD_RIM
                                };
                                let cr = CornerRadius::same(7);
                                ui.painter().rect_filled(rect, cr, fill);
                                ui.painter().rect_stroke(
                                    rect,
                                    cr,
                                    Stroke::new(1.0, rim),
                                    StrokeKind::Inside,
                                );
                                let cap = tr(key.label);
                                let font_sz = if cap.chars().count() > 2 { 11.0 } else { 13.0 };
                                ui.painter().text(
                                    rect.center(),
                                    Align2::CENTER_CENTER,
                                    cap,
                                    semibold(font_sz),
                                    ob::SURFACE_HUD_LABEL,
                                );
                                if resp.clicked() {
                                    if key.is_mod {
                                        state.toggle_modifier(key.vk, &mut events);
                                    } else {
                                        state.tap_key(key.vk, key.extended, &mut events);
                                    }
                                }
                                let _ = (r_idx, c_idx);
                            }
                        });
                        if r_idx + 1 < ALL_ROWS.len() {
                            ui.add_space(gap);
                        }
                    }
                },
            );
        });
    events
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sticky_modifier_combines_and_releases_after_key_tap() {
        let mut st = PcKeyboardState {
            visible: true,
            ..Default::default()
        };
        let mut out = Vec::new();
        st.toggle_modifier(0xA2, &mut out); // Ctrl down
        assert!(st.ctrl);
        assert_eq!(out.len(), 1);
        assert_eq!((out[0].vk, out[0].down, out[0].modifiers), (0xA2, true, MOD_CTRL));

        out.clear();
        st.tap_key(0x43, false, &mut out); // C
        assert!(!st.ctrl, "sticky Ctrl releases after chord tap");
        assert_eq!(out.len(), 3);
        assert_eq!((out[0].vk, out[0].down, out[0].modifiers), (0x43, true, MOD_CTRL));
        assert_eq!((out[1].vk, out[1].down, out[1].modifiers), (0x43, false, MOD_CTRL));
        assert_eq!((out[2].vk, out[2].down), (0xA2, false));
    }

    #[test]
    fn pc_keyboard_draws_cleanly_when_visible() {
        let ctx = Context::default();
        crate::theme::apply(&ctx);
        let mut st = PcKeyboardState {
            visible: true,
            ..Default::default()
        };
        let input = egui::RawInput {
            screen_rect: Some(egui::Rect::from_min_size(egui::Pos2::ZERO, vec2(844.0, 390.0))),
            ..Default::default()
        };
        let mut out = ctx.run_ui(input, |ui| {
            let events = draw(ui.ctx(), &mut st);
            assert!(events.is_empty());
        });
        assert!(!out.shapes.is_empty());
        out.textures_delta.clear();
    }
}
