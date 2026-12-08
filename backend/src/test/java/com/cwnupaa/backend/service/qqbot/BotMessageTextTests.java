package com.cwnupaa.backend.service.qqbot;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class BotMessageTextTests {
    @Test
    void chunksChineseAndEmojiByBytesWithoutSplittingCodePoints() {
        String input = "字".repeat(499) + "🏆" + "ab\n" + "赛".repeat(501);
        List<String> parts = QqMessageText.chunks(input);
        assertThat(String.join("", parts)).isEqualTo(input);
        for (String part : parts) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            assertThat(bytes.length).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
            assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo(part);
        }
        assertThat(QqMessageText.prefix("杯🏆", 6)).isEqualTo("杯");
        assertThat(QqMessageText.prefix("杯🏆", 7)).isEqualTo("杯🏆");
    }

    @Test
    void allowsAnExactlyFullPageAndBudgetsForTwoDigitPageNumbersAndLinks() {
        String title = "榜单";
        String singleHeader = title + "（北京时间）\n\n";
        String full = "a".repeat(QqMessageText.MAX_BYTES - QqMessageText.byteLength(singleHeader));
        assertThat(QqMessageText.page("/board", title, List.of(full), 1)).isEqualTo(singleHeader + full);

        List<String> entries = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> "场次" + i + "🏆".repeat(390) + "\n链接：https://example.com/contest/board/" + i)
                .toList();
        for (int i = 1; i <= entries.size(); i++) {
            String page = QqMessageText.page("/board", title, entries, i);
            assertThat(page).contains("场次" + i + "🏆", "\n链接：https://example.com/contest/board/" + i + "\n");
            assertThat(page.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(QqMessageText.MAX_BYTES);
            if (i < entries.size()) assertThat(page).endsWith("/board " + (i + 1));
            else assertThat(page).doesNotContain("下一页");
        }
    }
}
