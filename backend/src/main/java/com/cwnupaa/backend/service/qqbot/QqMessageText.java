package com.cwnupaa.backend.service.qqbot;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class QqMessageText {
    // Local limit on the outgoing content field, including headings, separators and page instructions.
    static final int MAX_BYTES = 1500;

    private QqMessageText() {}

    static int byteLength(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    static String prefix(String text, int maxBytes) {
        return text.substring(0, endWithin(text, 0, maxBytes));
    }

    private static int endWithin(String text, int start, int remaining) {
        int end = start;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            int size = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (size > remaining) break;
            remaining -= size;
            end += Character.charCount(cp);
        }
        return end;
    }

    static List<String> chunks(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        for (int start = 0; start < text.length();) {
            int end = endWithin(text, start, MAX_BYTES);
            if (end < text.length()) {
                // Prefer a complete line. Keep the delimiter so scheduled text can be reconstructed.
                int newline = text.lastIndexOf('\n', end - 1);
                if (newline >= start && !text.substring(start, newline + 1).isBlank()) end = newline + 1;
            }
            String part = text.substring(start, end);
            if (!part.isBlank()) result.add(part);
            start = end;
        }
        return result;
    }

    static String page(String command, String title, List<String> entries, int requestedPage) {
        String heading = title + "（北京时间）\n\n";
        String single = heading + (entries.isEmpty() ? "暂无信息。" : String.join("\n\n", entries));
        if (byteLength(single) <= MAX_BYTES) {
            return requestedPage == 1 ? single : outsidePage(command, 1);
        }

        // Every page holds at least one entry. The largest possible page numbers bound the footer.
        int maxPage = entries.size();
        int budget = MAX_BYTES - byteLength(heading) - byteLength(footer(command, maxPage, maxPage, true));
        List<String> pages = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        int used = 0;
        for (String entry : entries) {
            String item = fitEntry(entry, budget);
            int bytes = byteLength(item);
            if (!body.isEmpty() && used + 2 + bytes > budget) {
                pages.add(body.toString());
                body.setLength(0);
                used = 0;
            }
            if (!body.isEmpty()) {
                body.append("\n\n");
                used += 2;
            }
            body.append(item);
            used += bytes;
        }
        pages.add(body.toString());
        if (requestedPage < 1 || requestedPage > pages.size()) return outsidePage(command, pages.size());
        return heading + pages.get(requestedPage - 1)
                + footer(command, requestedPage, pages.size(), requestedPage < pages.size());
    }

    private static String fitEntry(String entry, int budget) {
        int excess = byteLength(entry) - budget;
        if (excess <= 0) return entry;
        // List formatters put a complete, length-checked detail link on the last line.
        int lastLine = entry.lastIndexOf('\n');
        String link = lastLine >= 0 ? entry.substring(lastLine) : "";
        if (!link.contains("https://")) link = "";
        else if (byteLength(link) + byteLength("…") >= budget) link = "\n链接过长，请在官网列表查看。";
        String details = link.isEmpty() ? entry : entry.substring(0, lastLine);
        // When one field dominates (e.g. a long speaker list), keep the dates and other fields intact.
        String[] lines = details.split("\n", -1);
        int longest = 0;
        for (int i = 1; i < lines.length; i++) {
            if (byteLength(lines[i]) > byteLength(lines[longest])) longest = i;
        }
        int room = byteLength(lines[longest]) - excess;
        if (room >= 48) {
            lines[longest] = prefix(lines[longest], room - byteLength("…")).stripTrailing() + "…";
            return String.join("\n", lines) + link;
        }
        return prefix(details, budget - byteLength(link) - byteLength("…")).stripTrailing() + "…" + link;
    }

    private static String footer(String command, int page, int total, boolean next) {
        return "\n\n第 " + page + "/" + total + " 页" + (next ? "　下一页：" + command + " " + (page + 1) : "");
    }

    private static String outsidePage(String command, int total) {
        return "页码超出范围，共 " + total + " 页。发送 " + command + " 查看第 1 页。";
    }
}
