package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.RatingComposition;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotCardRendererTests {
    private final FileSystemMapper files = mock(FileSystemMapper.class);
    private final FileStorageService storage = mock(FileStorageService.class);
    private final FileAccessPolicy policy = mock(FileAccessPolicy.class);
    private final BotCardRenderer renderer = new BotCardRenderer(files, storage, policy);

    @Test void rendersReadablePngCardsWithRatingAndWhiteTrackerBackgrounds() throws Exception {
        Users user = new Users(); user.setUserAccount("Alice");
        var profile = new HydroBotClient.HydroProfile(1675, 1800, 8, "Skilled", "#0000ff", 262,
                List.of(new HydroBotClient.Difficulty("800–1100", 96, 36.6),
                        new HydroBotClient.Difficulty("1200–1500", 70, 26.7),
                        new HydroBotClient.Difficulty("1600–1900", 48, 18.3),
                        new HydroBotClient.Difficulty("2000–2300", 28, 10.7),
                        new HydroBotClient.Difficulty("2400–3500", 14, 5.3),
                        new HydroBotClient.Difficulty("待评级", 6, 2.3)));
        byte[] rating = renderer.rating(user, profile), tracker = renderer.tracker(user, Map.of(1L, 100L, 2L, 30L, 3L, 10L, 4L, 40L, 5L, 50L));
        var ratingImage = ImageIO.read(new ByteArrayInputStream(rating));
        var trackerImage = ImageIO.read(new ByteArrayInputStream(tracker));
        assertThat(ratingImage.getWidth()).isEqualTo(860);
        assertThat(ratingImage.getRGB(0, 0) & 0xffffff).isEqualTo(0x0000ff);
        assertThat(trackerImage.getRGB(0, 0) & 0xffffff).isEqualTo(0xffffff);
        assertThat(rating.length).isBetween(15000, QqBotApi.MAX_IMAGE_BYTES);
        assertThat(tracker.length).isBetween(15000, QqBotApi.MAX_IMAGE_BYTES);
        var zeroBuckets = profile.difficulty().stream()
                .map(d -> new HydroBotClient.Difficulty(d.label(), 0, 0)).toList();
        var unrated = new HydroBotClient.HydroProfile(0, 0, 0, "Unrated", "#000000", 0, zeroBuckets);
        var emptyCard = ImageIO.read(new ByteArrayInputStream(renderer.rating(user, unrated)));
        assertThat(emptyCard.getHeight()).isLessThan(ratingImage.getHeight());
        Path output = Path.of("target", "qqbot-preview"); Files.createDirectories(output);
        Files.write(output.resolve("rating.png"), rating); Files.write(output.resolve("tracker.png"), tracker);
    }

    @Test void localRatingCardUsesTheOfficialTierColorAndHandlesNoContestHistory() throws Exception {
        Users user = new Users();
        user.setUserAccount("Alice");
        RatingComposition summary = new RatingComposition();
        summary.setRatingAll(1750);
        summary.setMaxRating(1800);
        summary.setRatedCount(3);
        byte[] rated = renderer.siteRating(user, summary);
        var card = ImageIO.read(new ByteArrayInputStream(rated));
        assertThat(rated.length).isBetween(15000, QqBotApi.MAX_IMAGE_BYTES);
        assertThat(card.getRGB(0, 0) & 0xffffff).isEqualTo(0x0000ff);
        var unrated = ImageIO.read(new ByteArrayInputStream(renderer.siteRating(user, null)));
        assertThat(unrated.getWidth()).isEqualTo(card.getWidth());
        assertThat(unrated.getRGB(0, 0) & 0xffffff).isZero();
    }

    @Test void bothSourcesRenderLightSurfacesTintedInTheOfficialTierColor() throws Exception {
        record Tier(int rating, String level, int rgb) {}
        var tiers = List.of(new Tier(0, "Unrated", 0), new Tier(650, "Novice", 0x808080),
                new Tier(1200, "Trainee", 0x008000), new Tier(1400, "Practitioner", 0x03a89e),
                new Tier(1600, "Skilled", 0x0000ff), new Tier(1900, "Proficient", 0xaa00aa),
                new Tier(2163, "Elite", 0xff8c00), new Tier(2300, "Core Elite", 0xff8c00),
                new Tier(2400, "Apex", 0xff0000), new Tier(2600, "Veteran", 0xff0000),
                new Tier(3000, "Legend", 0xff0000), new Tier(4000, "Supreme", 0x000000));
        Users user = new Users();
        user.setUserAccount("Alice");
        Path previews = Path.of("target", "qqbot-preview");
        Files.createDirectories(previews);
        for (Tier tier : tiers) {
            var summary = new RatingComposition();
            int count = tier.rating() == 0 ? 0 : 8;
            summary.setRatedCount(count);
            summary.setRatingAll(tier.rating());
            summary.setMaxRating(tier.rating());
            var site = renderer.siteRating(user, summary);
            var profile = new HydroBotClient.HydroProfile(tier.rating(), tier.rating(), count, tier.level(),
                    String.format("#%06x", tier.rgb()), 4, List.of(new HydroBotClient.Difficulty("800–1100", 4, 100)));
            var oj = renderer.rating(user, profile);
            for (byte[] bytes : List.of(site, oj)) {
                BufferedImage card = ImageIO.read(new ByteArrayInputStream(bytes));
                assertThat(card.getRGB(0, 0) & 0xffffff).isEqualTo(tier.rgb());
                Color surface = new Color(card.getRGB(785, 540));
                int[] panel = {surface.getRed(), surface.getGreen(), surface.getBlue()};
                Color rank = new Color(tier.rgb());
                int[] accent = {rank.getRed(), rank.getGreen(), rank.getBlue()};
                assertThat(Math.min(panel[0], Math.min(panel[1], panel[2]))).isBetween(185, 249);
                for (int c = 0; c < 3; c++) {
                    int next = (c + 1) % 3;
                    assertThat(Integer.compare(panel[c], panel[next])).isEqualTo(Integer.compare(accent[c], accent[next]));
                }
            }
            if (tier.level().equals("Elite")) {
                Files.write(previews.resolve("rating-elite.png"), site);
                Files.write(previews.resolve("oj-rating-elite.png"), oj);
            }
        }
    }

    @Test void bundledFontCoversChinesePlatformNamesInHeadlessRendering() throws Exception {
        try (var stream = new ClassPathResource("qqbot/platform-labels.ttf").getInputStream()) {
            Font font = Font.createFont(Font.TRUETYPE_FONT, stream);
            for (String label : List.of("牛客", "洛谷", "协会OJ")) {
                assertThat(font.canDisplayUpTo(label)).as(label).isEqualTo(-1);
            }
        }
    }

    @Test void privateAvatarNeverReachesFileStorage() {
        Users user = new Users(); user.setUserAccount("Alice"); user.setAvatarFileId(9L);
        FileSystem file = new FileSystem(); file.setFileId(9L); file.setUrl("http://127.0.0.1/private");
        when(files.selectById(9L)).thenReturn(file); when(policy.canAccess(file, null)).thenReturn(false);
        renderer.tracker(user, Map.of());
        verifyNoInteractions(storage);
    }

    @Test void nonImageAvatarIsRejectedWithoutRemoteLoading() throws Exception {
        assertThat(BotCardRenderer.decodeImage("http://169.254.169.254/latest/meta-data".getBytes())).isNull();
    }
}
