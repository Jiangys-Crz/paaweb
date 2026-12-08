package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.entity.RatingComposition;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.service.FileStorageService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Data cards rendered locally with the website's public avatar and association wordmark. */
@Service
public class BotCardRenderer {
    private static final int WIDTH = 860;
    private static final int MARGIN = 44;
    private static final int RIGHT = WIDTH - MARGIN;
    private static final int HERO_TOP = 292;
    private static final int ROW_TOP = HERO_TOP + 367;
    private static final int ROW_HEIGHT = 64;
    private static final Color INK = new Color(0x152B33);
    private static final Color MUTED = new Color(0x50646A);
    private static final Color RULE = new Color(0xDDE5E4);
    private static final Color TRACK = new Color(0xE6ECEB);
    private static final Color TEAL = new Color(0x17665E);
    private static final Font SANS = new Font(Font.SANS_SERIF, Font.PLAIN, 28);
    private static final Font BOLD = SANS.deriveFont(Font.BOLD);
    private static final String[] PLATFORMS = {"Codeforces", "AtCoder", "牛客", "洛谷", "协会OJ"};
    private static final Color[] PLATFORM_COLORS = {
            new Color(0x376CA6), new Color(0x454C61), new Color(0x248273), new Color(0xC78034), new Color(0x7964A7)
    };
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd  HH:mm");

    private final FileSystemMapper fileMapper;
    private final FileStorageService storage;
    private final FileAccessPolicy filePolicy;
    private final Font displayFont;
    private final Font fallbackFont;
    private final Font platformLabelFont;
    private final BufferedImage logo;

    public BotCardRenderer(FileSystemMapper fileMapper, FileStorageService storage, FileAccessPolicy filePolicy) {
        this.fileMapper = fileMapper;
        this.storage = storage;
        this.filePolicy = filePolicy;
        displayFont = loadFont("fonts/EBGaramond-Regular.ttf", new Font(Font.SERIF, Font.PLAIN, 28));
        fallbackFont = loadFont("fonts/NotoSansSC.ttf", SANS);
        platformLabelFont = loadFont("qqbot/platform-labels.ttf", fallbackFont);
        BufferedImage loadedLogo = null;
        try (InputStream in = new ClassPathResource("qqbot/logo.png").getInputStream()) {
            loadedLogo = ImageIO.read(in);
        } catch (IOException ignored) { }
        logo = loadedLogo;
    }

    private enum SiteTier {
        SUPREME(4000, "Supreme", 0x000000),
        LEGEND(3000, "Legend", 0xff0000),
        VETERAN(2600, "Veteran", 0xff0000),
        APEX(2400, "Apex", 0xff0000),
        CORE_ELITE(2300, "Core Elite", 0xff8c00),
        ELITE(2100, "Elite", 0xff8c00),
        PROFICIENT(1900, "Proficient", 0xaa00aa),
        SKILLED(1600, "Skilled", 0x0000ff),
        PRACTITIONER(1400, "Practitioner", 0x03a89e),
        TRAINEE(1200, "Trainee", 0x008000),
        NOVICE(0, "Novice", 0x808080),
        UNRATED(0, "Unrated", 0x000000);

        final int min;
        final String label;
        final Color color;

        SiteTier(int min, String label, int color) {
            this.min = min;
            this.label = label;
            this.color = new Color(color);
        }

        static SiteTier forScore(int rating, int ratedCount) {
            if (ratedCount > 0) {
                for (SiteTier tier : values()) if (rating >= tier.min) return tier;
            }
            return UNRATED;
        }
    }

    public byte[] siteRating(Users user, RatingComposition summary) {
        int count = summary == null || summary.getRatedCount() == null ? 0 : summary.getRatedCount();
        int current = count == 0 ? 0 : summary.getRatingAll();
        int peak = count == 0 ? 0 : summary.getMaxRating();
        SiteTier tier = SiteTier.forScore(current, count);
        int height = HERO_TOP + 269 + 106;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image, mix(Color.WHITE, tier.color, 0.02));
        try {
            g.setColor(tier.color);
            g.fillRect(0, 0, WIDTH, 7);
            header(g, user, "官网校内线下赛 Rating", tier.color);
            ratingHero(g, current, peak, count, tier.label, tier.color);
            footer(g, height);
        } finally {
            g.dispose();
        }
        return png(image);
    }

    public byte[] rating(Users user, HydroBotClient.HydroProfile profile) {
        Color rank = profile.color() != null && profile.color().matches("#[0-9A-Fa-f]{6}")
                ? Color.decode(profile.color()) : MUTED;
        List<HydroBotClient.Difficulty> rows = profile.difficulty() == null ? List.of() : profile.difficulty();
        boolean showRows = profile.solvedCount() > 0 && !rows.isEmpty();
        int height = ROW_TOP + (showRows ? rows.size() : 1) * ROW_HEIGHT + 82;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image, mix(Color.WHITE, rank, 0.02));
        try {
            g.setColor(rank);
            g.fillRect(0, 0, WIDTH, 7);
            header(g, user, "协会 OJ Rating", rank);
            ratingHero(g, profile.rating(), profile.maxRating(), profile.ratedCount(), profile.level(), rank);
            text(g, "Problems solved", MARGIN, ROW_TOP - 24, displayFont.deriveFont(49f), INK);
            right(g, Integer.toString(profile.solvedCount()), RIGHT, ROW_TOP - 24, BOLD.deriveFont(42f), INK);
            rule(g, ROW_TOP, INK);
            if (showRows) {
                Color bar = mix(rank, INK, 0.34);
                for (int i = 0; i < rows.size(); i++) {
                    HydroBotClient.Difficulty bucket = rows.get(i);
                    double percent = Double.isFinite(bucket.percent()) ? Math.clamp(bucket.percent(), 0, 100) : 0;
                    chartRow(g, i, englishDifficulty(bucket.label()), percent / 100,
                            String.format(Locale.ROOT, "%.1f%%", percent), bar, false);
                }
            } else {
                text(g, profile.solvedCount() == 0 ? "No solved problems yet" : "Difficulty data unavailable",
                        MARGIN, ROW_TOP + 43, SANS.deriveFont(30f), MUTED);
            }
            footer(g, height);
        } finally {
            g.dispose();
        }
        return png(image);
    }

    private void ratingHero(Graphics2D g, int rating, int peak, int count, String level, Color rank) {
        Color surface = mix(Color.WHITE, rank, 0.12);
        Color shade = mix(Color.WHITE, rank, 0.24);
        Color edge = mix(Color.WHITE, rank, 0.38);
        Color scoreInk = readableOn(rank, shade, 3.2);
        Color muted = mix(INK, shade, 0.18);
        int width = RIGHT - MARGIN;
        Graphics2D hero = (Graphics2D) g.create();
        try {
            hero.translate(MARGIN, HERO_TOP);
            Shape panel = new RoundRectangle2D.Double(0, 0, width, 269, 32, 32);
            hero.clip(panel);
            hero.setPaint(new GradientPaint(0, 0, surface, width, 269, shade));
            hero.fill(panel);
            hero.setColor(mix(shade, rank, 0.11));
            hero.setStroke(new BasicStroke(1.5f));
            for (int radius = 80; radius <= 164; radius += 28) {
                hero.draw(new Ellipse2D.Double(width + 48 - radius, -45 - radius, radius * 2, radius * 2));
            }
            hero.setColor(edge);
            hero.draw(new RoundRectangle2D.Double(0.75, 0.75, width - 1.5, 267.5, 32, 32));
            text(hero, "Contest rating", 34, 60, BOLD.deriveFont(32f), muted);
            fitted(hero, Integer.toString(rating), 30, 177, 432, displayFont.deriveFont(142f), scoreInk);

            if (level == null || level.isBlank()) level = "Unrated";
            Font levelFont = BOLD.deriveFont(29f);
            int badgeWidth = Math.min(433, hero.getFontMetrics(fontFor(levelFont, level)).stringWidth(level) + 40);
            hero.setColor(Color.WHITE);
            hero.fillRoundRect(35, 196, badgeWidth, 50, 18, 18);
            hero.setColor(edge);
            hero.drawRoundRect(35, 196, badgeWidth, 50, 18, 18);
            Color badgeInk = readableOn(rank, Color.WHITE, 4.5);
            Color initial = switch (level) {
                case "Veteran", "Legend" -> Color.BLACK;
                case "Supreme" -> readableOn(Color.RED, Color.WHITE, 4.5);
                default -> badgeInk;
            };
            fitted(hero, level, 55, 231, badgeWidth - 40, levelFont, badgeInk);
            if (!initial.equals(badgeInk)) text(hero, level.substring(0, 1), 55, 231, levelFont, initial);

            hero.setColor(edge);
            hero.drawLine(487, 34, 487, 235);
            text(hero, "Peak rating", 524, 65, SANS.deriveFont(29f), muted);
            fitted(hero, Integer.toString(peak), 522, 117, 213, BOLD.deriveFont(47f), INK);
            text(hero, "Rated contests", 524, 171, SANS.deriveFont(29f), muted);
            fitted(hero, Integer.toString(count), 522, 223, 213, BOLD.deriveFont(47f), INK);
        } finally {
            hero.dispose();
        }
    }

    public byte[] tracker(Users user, Map<Long, Long> counts) {
        long[] amounts = new long[PLATFORMS.length];
        long total = 0;
        int withSolves = 0;
        for (int i = 0; i < amounts.length; i++) {
            amounts[i] = counts.getOrDefault((long) i + 1, 0L);
            total += amounts[i];
            if (amounts[i] > 0) withSolves++;
        }
        int height = ROW_TOP + amounts.length * ROW_HEIGHT + 82;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image, Color.WHITE);
        try {
            header(g, user, "Practice profile", new Color(0xABCFC4));
            g.setPaint(new GradientPaint(MARGIN, HERO_TOP, new Color(0xE3F2E9), RIGHT, HERO_TOP + 269, new Color(0xEEF4EF)));
            g.fillRoundRect(MARGIN, HERO_TOP, RIGHT - MARGIN, 269, 32, 32);
            text(g, "CP Tracker", 78, HERO_TOP + 62, BOLD.deriveFont(35f), TEAL);
            fitted(g, Long.toString(total), 74, HERO_TOP + 180, 465, displayFont.deriveFont(142f), INK);
            text(g, "Total problems solved", 80, HERO_TOP + 237, SANS.deriveFont(32f), MUTED);
            platformRing(g, amounts, total, withSolves);
            text(g, "By platform", MARGIN, ROW_TOP - 24, displayFont.deriveFont(49f), INK);
            right(g, "Solved", RIGHT, ROW_TOP - 26, SANS.deriveFont(29f), MUTED);
            rule(g, ROW_TOP, INK);
            for (int i = 0; i < amounts.length; i++) {
                double share = total > 0 ? (double) amounts[i] / total : 0;
                chartRow(g, i, PLATFORMS[i], share, Long.toString(amounts[i]), PLATFORM_COLORS[i], true);
            }
            footer(g, height);
        } finally {
            g.dispose();
        }
        return png(image);
    }

    private void platformRing(Graphics2D g, long[] amounts, long total, int withSolves) {
        int x = 574, y = HERO_TOP + 35, diameter = 198;
        Graphics2D ring = (Graphics2D) g.create();
        try {
            ring.setStroke(new BasicStroke(17f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
            ring.setColor(new Color(0xCEDDD5));
            ring.drawOval(x, y, diameter, diameter);
            double angle = 90;
            for (int i = 0; i < amounts.length; i++) {
                if (amounts[i] == 0 || total == 0) continue;
                double sweep = 360d * amounts[i] / total;
                double gap = withSolves == 1 ? 0 : Math.min(3, sweep * 0.12);
                ring.setColor(PLATFORM_COLORS[i]);
                ring.draw(new Arc2D.Double(x, y, diameter, diameter, angle - gap / 2, gap - sweep, Arc2D.OPEN));
                angle -= sweep;
            }
        } finally {
            ring.dispose();
        }
        centered(g, withSolves + " / " + amounts.length, x + diameter / 2, y + 101, BOLD.deriveFont(40f), INK);
        centered(g, "OJs used", x + diameter / 2, y + 136, SANS.deriveFont(24f), MUTED);
    }

    private void chartRow(Graphics2D g, int index, String label, double share, String value, Color bar, boolean marker) {
        int top = ROW_TOP + index * ROW_HEIGHT;
        if (index > 0) rule(g, top, RULE);
        int labelX = MARGIN;
        if (marker) {
            g.setColor(bar);
            g.fillRoundRect(labelX, top + 25, 15, 15, 4, 4);
            labelX += 29;
        }
        Font labelFont = marker && platformLabelFont.canDisplayUpTo(label) < 0 ? platformLabelFont : BOLD;
        fitted(g, label, labelX, top + 44, 242, labelFont.deriveFont(32f), INK);
        Font amount = BOLD.deriveFont(32f);
        int trackX = 319;
        int trackWidth = Math.clamp(RIGHT - g.getFontMetrics(amount).stringWidth(value) - 22 - trackX, 0, 329);
        g.setColor(TRACK);
        g.fillRoundRect(trackX, top + 27, trackWidth, 12, 12, 12);
        if (share > 0 && trackWidth > 0) {
            g.setColor(bar);
            int filled = Math.max(1, (int) Math.round(Math.min(1, share) * trackWidth));
            g.fillRoundRect(trackX, top + 27, filled, 12, 12, 12);
        }
        right(g, value, RIGHT, top + 44, amount, INK);
    }

    private void header(Graphics2D g, Users user, String context, Color frame) {
        String name = user.getUserAccount() == null || user.getUserAccount().isBlank() ? "PAA User" : user.getUserAccount();
        int outer = 238, padding = 8, size = outer - 2 * padding;
        int x = MARGIN + padding, y = 33 + padding;
        g.setColor(frame);
        g.fillRoundRect(MARGIN, 33, outer, outer, 48, 48);
        g.setColor(Color.WHITE);
        g.fillRoundRect(x - 3, y - 3, size + 6, size + 6, 39, 39);
        Graphics2D face = (Graphics2D) g.create();
        try {
            face.clip(new RoundRectangle2D.Double(x, y, size, size, 36, 36));
            face.setColor(mix(frame, Color.WHITE, 0.80));
            face.fillRect(x, y, size, size);
            BufferedImage avatar = loadAvatar(user);
            if (avatar == null) {
                String initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
                centered(face, initial, x + size / 2, y + 155, displayFont.deriveFont(145f), INK);
            } else {
                int side = Math.min(avatar.getWidth(), avatar.getHeight());
                int sx = (avatar.getWidth() - side) / 2, sy = (avatar.getHeight() - side) / 2;
                face.drawImage(avatar, x, y, x + size, y + size, sx, sy, sx + side, sy + side, null);
            }
        } finally {
            face.dispose();
        }
        fitted(g, name, 315, 187, RIGHT - 315, BOLD.deriveFont(54f), INK);
        text(g, context, 317, 232, SANS.deriveFont(32f), MUTED);
        if (logo != null) {
            double scale = Math.min(310d / logo.getWidth(), 60d / logo.getHeight());
            int w = (int) Math.round(logo.getWidth() * scale), h = (int) Math.round(logo.getHeight() * scale);
            g.drawImage(logo, RIGHT - w, 37, w, h, null);
        } else {
            right(g, "PAA Web", RIGHT, 67, BOLD.deriveFont(28f), INK);
        }
    }

    private void footer(Graphics2D g, int height) {
        rule(g, height - 81, RULE);
        text(g, LocalDateTime.now(ZoneId.of("Asia/Shanghai")).format(STAMP),
                MARGIN, height - 32, SANS.deriveFont(23f), MUTED);
        right(g, "UTC+8", RIGHT, height - 32, SANS.deriveFont(23f), MUTED);
    }

    private static Graphics2D graphics(BufferedImage image, Color paper) {
        Graphics2D g = image.createGraphics();
        g.setColor(paper);
        g.fillRect(0, 0, WIDTH, image.getHeight());
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        return g;
    }

    private static void rule(Graphics2D g, int y, Color ink) {
        g.setColor(ink);
        g.fillRect(MARGIN, y, RIGHT - MARGIN, 2);
    }

    private static Color mix(Color a, Color b, double weight) {
        return new Color((int) Math.round(a.getRed() * (1 - weight) + b.getRed() * weight),
                (int) Math.round(a.getGreen() * (1 - weight) + b.getGreen() * weight),
                (int) Math.round(a.getBlue() * (1 - weight) + b.getBlue() * weight));
    }

    private static Color readableOn(Color rank, Color surface, double minimumContrast) {
        Color ink = rank;
        while (contrast(ink, surface) < minimumContrast) ink = mix(ink, Color.BLACK, 0.08);
        return ink;
    }

    private static double contrast(Color first, Color second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * linearChannel(color.getRed()) + 0.7152 * linearChannel(color.getGreen())
                + 0.0722 * linearChannel(color.getBlue());
    }

    private static double linearChannel(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static Font loadFont(String path, Font fallback) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (IOException | FontFormatException e) {
            return fallback;
        }
    }

    private Font fontFor(Font font, String value) {
        return font.canDisplayUpTo(value) < 0 ? font : fallbackFont.deriveFont(font.getStyle(), font.getSize2D());
    }

    private void text(Graphics2D g, String value, int x, int baseline, Font font, Color ink) {
        g.setFont(fontFor(font, value));
        g.setColor(ink);
        g.drawString(value, x, baseline);
    }

    private void fitted(Graphics2D g, String value, int x, int baseline, int maxWidth, Font font, Color ink) {
        font = fontFor(font, value);
        int width = g.getFontMetrics(font).stringWidth(value);
        if (width > maxWidth) {
            font = font.deriveFont(Math.max(26f, font.getSize2D() * maxWidth / width));
            FontMetrics metrics = g.getFontMetrics(font);
            if (metrics.stringWidth(value) > maxWidth) {
                String suffix = "…";
                int end = value.length();
                while (end > 0 && metrics.stringWidth(value.substring(0, end) + suffix) > maxWidth) {
                    end = value.offsetByCodePoints(end, -1);
                }
                value = value.substring(0, end) + suffix;
            }
        }
        text(g, value, x, baseline, font, ink);
    }

    private void right(Graphics2D g, String value, int x, int baseline, Font font, Color ink) {
        text(g, value, x - g.getFontMetrics(fontFor(font, value)).stringWidth(value), baseline, font, ink);
    }

    private void centered(Graphics2D g, String value, int x, int baseline, Font font, Color ink) {
        text(g, value, x - g.getFontMetrics(fontFor(font, value)).stringWidth(value) / 2, baseline, font, ink);
    }

    private static String englishDifficulty(String value) {
        if (value == null || value.isBlank() || value.equals("待评级") || value.equals("未分级") || value.equals("未评级")) return "Unrated";
        return value;
    }

    private BufferedImage loadAvatar(Users user) {
        if (com.cwnupaa.backend.service.QqAvatarService.usesQq(user)) {
            byte[] image=com.cwnupaa.backend.service.QqAvatarService.image(user);
            try { return image==null ? null : decodeImage(image); } catch (IOException ignored) { return null; }
        }
        if (user.getAvatarFileId() == null) return null;
        try {
            FileSystem file = fileMapper.selectById(user.getAvatarFileId());
            if (file == null || !filePolicy.canAccess(file, null)) return null;
            Resource resource = storage.readResource(file);
            if (resource == null) return null;
            byte[] bytes;
            try (InputStream in = resource.getInputStream()) {
                bytes = in.readNBytes(5 * 1024 * 1024 + 1);
            }
            if (bytes.length > 5 * 1024 * 1024) return null;
            return decodeImage(bytes);
        } catch (Exception ignored) { return null; }
    }

    static BufferedImage decodeImage(byte[] bytes) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > 4096 || height > 4096 || (long) width * height > 12_000_000) return null;
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }

    private static byte[] png(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("资料卡生成失败", e);
        }
    }
}
