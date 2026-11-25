package com.cwnupaa.backend.service;

import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

@Service
public class BoardReactionService {
    private static final Logger log = LoggerFactory.getLogger(BoardReactionService.class);
    private static final String RID_PREFIX = "^(proctor:|novajudge:[^:]+:|hydro:[^:]+:[0-9a-f]{16}:)";
    private static final Pattern SOURCE_PREFIX = Pattern.compile(RID_PREFIX);
    private static final Pattern VIDEO_NAME = Pattern.compile("[A-Za-z0-9_-]+(?::[A-Za-z0-9_-]+)*\\.mp4");
    private static final int MAX_ENTRIES = 10_000;

    private final NamedParameterJdbcTemplate jdbc;
    private final ExternalBoardMapper boards;
    private final TransactionTemplate transaction;
    private final Path root;
    private final long maxBytes;
    private final Semaphore imports = new Semaphore(2);

    public BoardReactionService(NamedParameterJdbcTemplate jdbc, ExternalBoardMapper boards,
                                PlatformTransactionManager manager,
                                @Value("${file.upload.path}") String uploadPath,
                                @Value("${board.reaction.max-bytes:17179869184}") long maxBytes) {
        this.jdbc = jdbc;
        this.boards = boards;
        this.transaction = new TransactionTemplate(manager);
        this.root = Path.of(uploadPath).resolve(".board-reactions");
        this.maxBytes = maxBytes;
    }

    public record ImportResult(int imported, int replaced, int unmatched, List<String> unmatchedExamples) {}

    static String downloadFilename(String rid) {
        return SOURCE_PREFIX.matcher(rid).replaceFirst("") + ".mp4";
    }

    public Set<Long> available(List<Long> submissionIds) {
        if (submissionIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.queryForList("""
                SELECT submission_id FROM external_board_reaction WHERE submission_id IN (:ids)
                """, Map.of("ids", submissionIds), Long.class));
    }

    public FileSystemResource video(long boardId, long submissionId) {
        List<UUID> ids = jdbc.query("""
                SELECT r.object_id FROM external_board_reaction r
                JOIN submit_record s ON s.submit_record_id = r.submission_id
                WHERE s.board_id = :board AND r.submission_id = :submission
                """, Map.of("board", boardId, "submission", submissionId), (row, i) -> row.getObject(1, UUID.class));
        if (!ids.isEmpty()) {
            Path file = videoPath(boardId, ids.getFirst());
            if (Files.isRegularFile(file)) return new FileSystemResource(file);
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Reaction 录像不存在");
    }

    public ImportResult upload(long boardId, InputStream input, long length) {
        if (boards.selectById(boardId) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在");
        if (length > maxBytes) throw tooLarge();
        if (!imports.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "正在导入其他 Reaction 录像，请稍后重试");

        Path archive = null;
        Map<String, Path> staged = new LinkedHashMap<>();
        try {
            Files.createDirectories(root);
            archive = Files.createTempFile(root, "archive-", ".zip");
            try (OutputStream output = Files.newOutputStream(archive)) {
                copy(input, output, maxBytes);
            }
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                Map<String, ZipEntry> entries = entries(zip);
                Map<String, Long> matches = match(boardId, entries.keySet());
                long expanded = 0;
                for (var item : entries.entrySet()) {
                    if (!matches.containsKey(item.getKey())) continue;
                    Path file = Files.createTempFile(root, "video-", ".mp4");
                    staged.put(item.getKey(), file);
                    expanded += extract(zip, item.getValue(), file, maxBytes - expanded);
                }
                return publish(boardId, entries.keySet(), matches, staged);
            }
        } catch (ZipException e) {
            throw invalid("ZIP 文件损坏或格式不受支持");
        } catch (IOException e) {
            log.warn("Could not import Reaction ZIP for board {}", boardId, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Reaction 录像导入失败，请检查文件和服务器存储空间");
        } finally {
            deleteFile(archive);
            staged.values().forEach(this::deleteFile);
            imports.release();
        }
    }

    private Map<String, ZipEntry> entries(ZipFile zip) {
        if (zip.size() == 0 || zip.size() > MAX_ENTRIES) throw invalid("ZIP 需包含 1 至 10000 个 MP4 文件");
        Map<String, ZipEntry> entries = new LinkedHashMap<>();
        long size = 0;
        for (ZipEntry entry : Collections.list(zip.entries())) {
            String name = entry.getName();
            if (name.length() > 204 || !VIDEO_NAME.matcher(name).matches() || entry.getSize() < 12)
                throw invalid("ZIP 根目录中的文件须命名为 {rid}.mp4");
            if (entry.getSize() > maxBytes - size) throw tooLarge();
            size += entry.getSize();
            if (entries.putIfAbsent(name.substring(0, name.length() - 4), entry) != null)
                throw invalid("ZIP 内包含重复的提交 ID");
        }
        return entries;
    }

    private Map<String, Long> match(long boardId, Set<String> rids) {
        if (rids.isEmpty()) return Map.of();
        Map<String, Long> exact = new HashMap<>();
        Map<String, List<Long>> aliases = new HashMap<>();
        jdbc.query("""
                SELECT rid, submit_record_id, REGEXP_REPLACE(rid, :prefix, '') AS original_id
                FROM submit_record WHERE board_id = :board AND (
                    rid IN (:ids) OR (rid LIKE '%:%' AND REGEXP_REPLACE(rid, :prefix, '') IN (:ids))
                )
                """, Map.of("board", boardId, "ids", rids, "prefix", RID_PREFIX), row -> {
            String rid = row.getString("rid");
            String original = row.getString("original_id");
            long submission = row.getLong("submit_record_id");
            if (rids.contains(rid)) exact.put(rid, submission);
            if (!original.equals(rid) && rids.contains(original)) {
                aliases.computeIfAbsent(original, ignored -> new ArrayList<>()).add(submission);
            }
        });
        Map<String, Long> matches = new HashMap<>(exact);
        Set<Long> submissions = new HashSet<>(exact.values());
        for (String id : rids) {
            List<Long> candidates = aliases.get(id);
            if (candidates == null) continue;
            if (exact.containsKey(id) || candidates.size() > 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Reaction 提交 ID 对应多条记录：" + id + "，请使用完整 RID");
            long submission = candidates.getFirst();
            if (!submissions.add(submission))
                throw invalid("ZIP 内有多个视频对应同一提交：" + id);
            matches.put(id, submission);
        }
        return matches;
    }

    private long extract(ZipFile zip, ZipEntry entry, Path file, long remaining) throws IOException {
        try (var input = new CheckedInputStream(zip.getInputStream(entry), new CRC32());
             var output = Files.newOutputStream(file)) {
            byte[] header = input.readNBytes(12);
            if (header.length != 12 || Integer.toUnsignedLong(ByteBuffer.wrap(header).getInt()) < 12
                    || header[4] != 'f' || header[5] != 't' || header[6] != 'y' || header[7] != 'p')
                throw invalid(entry.getName() + " 不是有效的 MP4 文件");
            output.write(header);
            long size = header.length + copy(input, output, Math.min(remaining, entry.getSize()) - header.length);
            if (size != entry.getSize() || input.getChecksum().getValue() != entry.getCrc())
                throw invalid(entry.getName() + " 未通过 ZIP 完整性校验");
            return size;
        }
    }

    private ImportResult publish(long boardId, Set<String> ids, Map<String, Long> matches, Map<String, Path> staged) {
        return transaction.execute(status -> {
            if (boards.lockById(boardId) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外榜不存在");
            if (!matches.equals(match(boardId, ids)))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "提交记录已变化，请重新导入 ZIP");
            int unmatched = ids.size() - matches.size();
            List<String> examples = ids.stream().filter(id -> !matches.containsKey(id)).limit(20).toList();
            if (staged.isEmpty()) return new ImportResult(0, 0, unmatched, examples);

            List<Path> published = new ArrayList<>();
            List<Path> replaced = new ArrayList<>();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int result) {
                    if (result == STATUS_COMMITTED) replaced.forEach(BoardReactionService.this::deleteFile);
                    if (result == STATUS_ROLLED_BACK) published.forEach(BoardReactionService.this::deleteFile);
                }
            });
            try {
                Files.createDirectories(root.resolve(Long.toString(boardId)));
                for (var entry : staged.entrySet()) {
                    UUID object = UUID.randomUUID();
                    Path target = videoPath(boardId, object);
                    long submissionId = matches.get(entry.getKey());
                    List<UUID> previous = jdbc.query("SELECT object_id FROM external_board_reaction WHERE submission_id = :id",
                            Map.of("id", submissionId), (row, index) -> row.getObject(1, UUID.class));
                    Files.move(entry.getValue(), target, StandardCopyOption.ATOMIC_MOVE);
                    published.add(target);
                    var params = Map.of("id", submissionId, "object", object);
                    if (previous.isEmpty()) {
                        jdbc.update("INSERT INTO external_board_reaction (submission_id, object_id) VALUES (:id, :object)", params);
                    } else {
                        jdbc.update("UPDATE external_board_reaction SET object_id = :object WHERE submission_id = :id", params);
                        replaced.add(videoPath(boardId, previous.getFirst()));
                    }
                }
            } catch (IOException e) {
                log.warn("Could not publish Reaction videos for board {}", boardId, e);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "无法保存 Reaction 录像");
            }
            return new ImportResult(staged.size(), replaced.size(), unmatched, examples);
        });
    }

    void deleteBoardAfterCommit(long boardId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                Path directory = root.resolve(Long.toString(boardId));
                if (!Files.isDirectory(directory)) return;
                try (var files = Files.newDirectoryStream(directory)) {
                    files.forEach(BoardReactionService.this::deleteFile);
                } catch (IOException e) {
                    log.warn("Could not list Reaction videos for deleted board {}", boardId, e);
                }
                deleteFile(directory);
            }
        });
    }

    private Path videoPath(long boardId, UUID object) {
        return root.resolve(Long.toString(boardId)).resolve(object + ".mp4");
    }

    private void deleteFile(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not clean up Reaction file {}", file, e);
        }
    }

    private long copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        for (int read; (read = input.read(buffer)) != -1; ) {
            total += read;
            if (total > limit) throw tooLarge();
            output.write(buffer, 0, read);
        }
        return total;
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Reaction ZIP 或解压后文件超过大小限制");
    }
}
