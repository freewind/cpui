use super::*;

#[test]
fn text_after_a_key_waits_for_a_later_pass() {
    let mut input = Input::default();
    input.text.push('x');
    input.push_key(Key::Backspace);
    input.text.push('y');
    assert!(input.hold_later());
    assert_eq!(
        (input.text.as_str(), input.keys.as_slice()),
        ("x", &[Key::Backspace][..])
    );
    input.end_frame();
    assert!(input.release_held());
    assert_eq!((input.text.as_str(), input.keys.as_slice()), ("y", &[][..]));
    assert!(!input.hold_later());
}

#[test]
fn keys_after_tab_wait_and_keep_their_place() {
    let mut input = Input::default();
    input.keys.push(Key::Left);
    input.push_key(Key::Tab);
    input.push_key(Key::Backspace);
    input.text.push('z');
    assert!(input.hold_later());
    assert_eq!(input.keys, [Key::Left, Key::Tab]);
    input.end_frame();
    assert!(input.release_held());
    // Backspace still comes before `z`, so `z` waits once more.
    assert!(input.hold_later());
    assert_eq!(
        (input.text.as_str(), input.keys.as_slice()),
        ("", &[Key::Backspace][..])
    );
    input.end_frame();
    assert!(input.release_held());
    assert_eq!(input.text, "z");
}

#[test]
fn a_typed_space_stays_with_its_text() {
    let mut input = Input::default();
    input.text.push('a');
    input.push_key(Key::Space);
    input.text.push_str(" b");
    assert!(!input.hold_later());
    assert_eq!(input.text, "a b");
}

#[test]
fn text_after_a_space_still_follows_the_key_before_it() {
    let mut input = Input::default();
    input.push_key(Key::Backspace);
    input.push_key(Key::Space);
    input.text.push_str(" x");
    assert!(input.hold_later());
    assert_eq!(
        (input.text.as_str(), input.keys.as_slice()),
        ("", &[Key::Backspace][..])
    );
}

#[test]
fn insert_and_delete_copy_paste_and_cut_outside_apple_platforms() {
    let with = |key, ctrl, shift| Shortcut {
        mods: Mods {
            ctrl,
            shift,
            ..Mods::default()
        },
        key: KeyCode::Named(key),
    };
    let (copy, paste, cut) = (
        with(Key::Insert, true, false),
        with(Key::Insert, false, true),
        with(Key::Delete, false, true),
    );
    let expected = match apple() {
        true => (Some(Key::Insert), false, Some(Key::Delete)),
        false => (Some(Key::Copy), true, Some(Key::Cut)),
    };
    assert_eq!((copy.editing(), paste.pastes(), cut.editing()), expected);
}

#[test]
fn text_edits_after_a_key_wait_with_their_text_offset() {
    let mut input = Input::default();
    input.text.push('a');
    input.push_key(Key::Enter);
    input.text.push('b');
    input.push_text_edit(TextEdit::ReplaceU16 {
        start: 0,
        end: 1,
        text: String::new(),
        sel_start: 0,
        sel_end: 0,
    });
    input.push_text_edit(TextEdit::SelectU16 { start: 0, end: 0 });
    assert!(input.hold_later());
    assert_eq!((input.text.as_str(), input.keys.as_slice()), ("a", &[Key::Enter][..]));
    assert!(input.text_edits.is_empty());
    input.end_frame();
    assert!(input.release_held());
    assert_eq!(input.text, "b");
    assert_eq!(input.text_edits.len(), 2);
    assert_eq!(input.text_edits[0].0, 1);
}
