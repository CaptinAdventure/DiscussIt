package com.discussit.chat;

import com.discussit.chat.service.MentionParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MentionParserTest {

    @Test
    void parsesDistinctMentions() {
        assertThat(MentionParser.parse("hey <@12> and <@7>, also <@12> <@abc> <@>"))
                .containsExactly(12L, 7L);
    }
}
