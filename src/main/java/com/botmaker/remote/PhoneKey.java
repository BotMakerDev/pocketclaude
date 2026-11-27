// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote;

/**
 * The tmux keys the phone's key bar may press in a window without attaching ({@code POST
 * /api/sessions/{i}/send {key}}).
 *
 * <p>A closed set on purpose: {@code tmux send-keys} takes any key name, including a prefix and what follows
 * it, so an open {@code key} string would let a request do what the locked terminal view must not (window
 * travel, a new window, a detach). Typed text goes through {@link Tmux#type} and is sent literally.
 */
public enum PhoneKey {
    ESCAPE("Escape", "Esc"),
    TAB("Tab", "Tab"),
    BACK_TAB("BTab", "Shift+Tab"),
    ENTER("Enter", "Enter"),
    UP("Up", "Up"),
    DOWN("Down", "Down"),
    LEFT("Left", "Left"),
    RIGHT("Right", "Right"),
    PAGE_UP("PageUp", "Page up"),
    PAGE_DOWN("PageDown", "Page down"),
    INTERRUPT("C-c", "Ctrl+C"),
    END_OF_INPUT("C-d", "Ctrl+D"),
    UNKNOWN("", "unknown");

    private final String id;
    private final String displayName;

    PhoneKey(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    /** The tmux key name, which is also the id the phone sends. */
    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    /** The key with this tmux name; {@link #UNKNOWN} for anything else, a null included. */
    public static PhoneKey fromId(String id) {
        for (PhoneKey key : values()) {
            if (key != UNKNOWN && key.id.equals(id)) return key;
        }
        return UNKNOWN;
    }
}
