package com.cwnupaa.backend.service;

import com.cwnupaa.backend.dto.ObjectStorageConfigDTO;
import com.cwnupaa.backend.entity.FileSystem;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FileStorageServiceTests {

    @TempDir
    Path uploadDirectory;

    @Test void headReadsOnlySizeForLocalAndObjectAttachments() throws Exception {
        var config = mock(SystemConfigService.class);
        var storage = new FileStorageService(config);
        ReflectionTestUtils.setField(storage, "uploadPath", uploadDirectory.toString());
        var file = new FileSystem();
        file.setStorageKey("fixture.pdf");
        assertThat(storage.sizeIfPresent(file)).isNull();
        Files.write(uploadDirectory.resolve("fixture.pdf"),new byte[]{1, 2, 3});
        assertThat(storage.sizeIfPresent(file)).isEqualTo(3L);

        var methods = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0),0);
        server.createContext("/", exchange -> {
            try (exchange) {
                methods.add(exchange.getRequestMethod());
                if (exchange.getRequestURI().getPath().endsWith("/fixture.pdf")) {
                    exchange.getResponseHeaders().set("Content-Length","17");
                    exchange.sendResponseHeaders(200,-1);
                } else {
                    exchange.sendResponseHeaders(404,-1);
                }
            }
        });
        server.start();
        try {
            var object = new ObjectStorageConfigDTO();
            object.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());
            object.setPathStyleAccess(true);
            object.setRegion("us-east-1");
            object.setBucket("fixture");
            object.setAccessKey("fixture"); object.setSecretKey("fixture");
            when(config.getObjectStorageConfig()).thenReturn(object);
            file.setStorageType(FileStorageService.OBJECT);
            assertThat(storage.sizeIfPresent(file)).isEqualTo(17L);
            file.setStorageKey("absent.pdf");
            assertThat(storage.sizeIfPresent(file)).isNull();
            assertThat(methods).containsExactly("HEAD","HEAD");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void createsEncodedInternalRedirectOnlyForExistingLocalFile() throws Exception {
        FileStorageService service = new FileStorageService(mock(SystemConfigService.class));
        ReflectionTestUtils.setField(service, "uploadPath", uploadDirectory.toString());

        Path filePath = uploadDirectory.resolve("id-photos/file name.png");
        Files.createDirectories(filePath.getParent());
        Files.writeString(filePath, "test");

        FileSystem file = new FileSystem();
        file.setStorageType(FileStorageService.LOCAL);
        file.setStorageKey("id-photos/file name.png");

        assertThat(service.internalRedirectUri(file, true))
                .isEqualTo("/_protected_downloads/id-photos/file%20name.png");
        assertThat(service.internalRedirectUri(file, false))
                .isEqualTo("/_protected_media/id-photos/file%20name.png");

        file.setStorageKey("missing.png");
        assertThat(service.internalRedirectUri(file, true)).isNull();
    }
}
