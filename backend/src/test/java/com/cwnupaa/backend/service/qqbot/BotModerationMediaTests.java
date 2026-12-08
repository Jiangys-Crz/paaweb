package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BotModerationMediaTests {
    @Test void readsOnlyDirectOfficialAttachmentUrlsAndSendsPixelsWithoutLocation() throws Exception {
        assertThat(BotModerationMedia.trusted("https://multimedia.nt.qq.com.cn/download?appid=123")).isTrue();
        for (String url:List.of("http://multimedia.nt.qq.com.cn/download","https://example.test/download",
                "https://multimedia.nt.qq.com.cn/download/else","https://multimedia.nt.qq.com.cn:444/download"))
            assertThat(BotModerationMedia.trusted(url)).isFalse();
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1600,800,BufferedImage.TYPE_INT_RGB),"png",bytes);
        String data=BotModerationMedia.encodeImage(bytes.toByteArray());
        assertThat(data).startsWith("data:image/jpeg;base64,");
        var image=ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data.substring(data.indexOf(',')+1))));
        assertThat(image.getWidth()).isEqualTo(1280);
        assertThat(image.getHeight()).isEqualTo(640);
        assertThat(BotModerationMedia.encodeImage(new byte[]{1,2,3})).isNull();
    }

    @Test void includesSpeechAndCardTextAndMarksMissingMediaAsUnavailable() {
        var event=new ObjectMapper().createObjectNode().put("content","").put("timestamp",Instant.now().toString());
        event.putObject("ark_data").putObject("fields").put("title","培训通知");
        var files=event.putArray("attachments");
        files.addObject().put("asr_refer_text","本周五开始").put("content_type","audio/silk");
        files.addObject().put("content_type","image/jpeg").put("url","https://example.test/file?private=123");
        var m=QqBotConnection.moderationMessage("app","group","user","msg",event);
        assertThat(m.content()).contains("培训通知","本周五开始").doesNotContain("private");
        assertThat(m.imageUrls()).containsExactly("");
    }
}
