package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.service.qqbot.SafeHttpBody;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** The roster and public profile expose a site URL only. The Tencent URL is resolved server-side. */
public final class QqAvatarService {
    private QqAvatarService() {}
    private static final Pattern ACCOUNT = Pattern.compile("[1-9][0-9]{4,11}");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Cache<String,byte[]> IMAGES = Caffeine.newBuilder().maximumWeight(16*1024*1024)
            .weigher((String key, byte[] bytes) -> bytes.length).expireAfterWrite(Duration.ofMinutes(10)).build();

    public static String apply(Users target,String number,String source) {
        String current = number==null ? target.getQqNumber() : number.strip();
        if (current!=null && !current.isEmpty() && !ACCOUNT.matcher(current).matches()) return "QQ 号须为 5 至 12 位数字";
        if (source!=null && !List.of("upload","qq").contains(source)) return "头像来源无效";
        String selected = source==null ? target.getAvatarSource() : source;
        if (current==null || current.isEmpty()) {
            if ("qq".equals(source) && number==null) return "请先填写 QQ 号";
            selected = "upload";
        }
        if (number!=null) target.setQqNumber(current);
        target.setAvatarSource(selected==null ? "upload" : selected);
        return null;
    }

    public static boolean usesQq(Users user) {
        return user!=null && "qq".equals(user.getAvatarSource());
    }
    public static String url(Users user) {
        if (usesQq(user)) return "/api/user/qq-avatar/"+user.getUserId();
        return user==null || user.getAvatarFileId()==null ? null : "/api/file/image/"+user.getAvatarFileId();
    }

    public static byte[] image(Users user) {
        String number = user.getQqNumber();
        return !usesQq(user) || number==null || !ACCOUNT.matcher(number).matches() ? null : IMAGES.get(number,QqAvatarService::load);
    }

    private static byte[] load(String number) {
        URI url=URI.create("https://q1.qlogo.cn/g?b=qq&nk="+number+"&s=160");
        try {
            var response=HTTP.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5)).GET().build(),SafeHttpBody.limited(512*1024));
            if (response.statusCode()!=200) return null;
            try (var input=ImageIO.createImageInputStream(new ByteArrayInputStream(response.body()))) {
                var readers=ImageIO.getImageReaders(input);
                if (!readers.hasNext()) return null;
                var reader=readers.next();
                try {
                    reader.setInput(input,true,true);
                    if (reader.getWidth(0)>512 || reader.getHeight(0)>512) return null;
                    var output=new ByteArrayOutputStream();
                    ImageIO.write(reader.read(0),"png",output);
                    return output.toByteArray();
                } finally { reader.dispose(); }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | IllegalArgumentException e) { return null; }
    }
}
