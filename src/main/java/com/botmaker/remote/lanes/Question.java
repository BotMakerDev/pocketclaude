// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.util.List;

/** A question of a lane for the user, with the answers it offers; {@code options} may be empty. */
public record Question(String text, List<String> options, long asked) {

    /** The option {@code typed} is the number of, or {@code typed} itself. */
    String answer(String typed) {
        String number = typed.strip();
        if (!number.matches("\\d{1,2}")) return typed;
        int option = Integer.parseInt(number);
        return option >= 1 && option <= options.size() ? options.get(option - 1) : typed;
    }
}
