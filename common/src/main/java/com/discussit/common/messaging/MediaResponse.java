package com.discussit.common.messaging;

import java.util.List;

/**
 * Reply to a {@link MediaRequest}.
 *
 * @param allowed      whether the user may join (always true for LEAVE)
 * @param reason       why the request was refused, or {@code null}
 * @param canSpeak     whether the MCU should forward the user's audio
 * @param canVideo     whether the MCU should forward the user's video
 * @param participants users connected to the channel after the request was applied
 */
public record MediaResponse(boolean allowed, String reason, boolean canSpeak, boolean canVideo,
                            List<Long> participants) {

    public static MediaResponse denied(String reason) {
        return new MediaResponse(false, reason, false, false, List.of());
    }
}
