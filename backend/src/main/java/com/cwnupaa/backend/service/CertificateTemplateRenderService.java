package com.cwnupaa.backend.service;

import com.cwnupaa.backend.dto.CertificateTemplateSchemaDTO;
import com.cwnupaa.backend.dto.CertificateTextBlockDTO;
import com.cwnupaa.backend.dto.CertificateQrCodeBlockDTO;
import com.cwnupaa.backend.entity.CertificateIssue;
import com.cwnupaa.backend.entity.CertificateIssueMember;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.util.Matrix;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.BreakIterator;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CertificateTemplateRenderService {
    private static final DateTimeFormatter CHINESE_DATE = DateTimeFormatter.ofPattern("yyyy年M月d日");
    private static final int MAX_BLOCKS = 30;
    private static final float CERTIFICATE_DPI = 300;
    private static final float PREVIEW_DPI = 120;
    private static final float CERTIFICATE_JPEG_QUALITY = 0.92f;
    private static final double MAX_RASTER_PIXELS = 12_000_000;
    private static final double MAX_RASTER_DIMENSION = 8192;
    private static final String VERIFY_BASE_URL = com.cwnupaa.backend.utils.DeploymentUrls.site() + "/certificate/verify";
    private static final String SAMPLE_NUMBER = "PAA-2026-0001";
    private static final Pattern PLACEHOLDER = Pattern.compile("<([^<>\\r\\n]+)>");
    private static final Map<String, List<String>> FONT_FILES = Map.of(
            "SIMSUN", List.of("simsun.ttc", "simsun.ttf"),
            "SIMKAI", List.of("simkai.ttf"),
            "STXINGKA", List.of("STXINGKA.TTF", "STXingkai.ttf"),
            "FANGSONG", List.of("simfang.ttf", "FangSong.ttf"),
            "TIMES_NEW_ROMAN", List.of("times.ttf", "Times New Roman.ttf"),
            "SIMHEI", List.of("simhei.ttf"),
            "STZHONGSONG", List.of("STZHONGS.TTF", "STZhongsong.ttf"),
            "MICROSOFT_YAHEI", List.of("msyh.ttc", "msyh.ttf", "Microsoft YaHei.ttc", "Microsoft YaHei.ttf"),
            "GARAMOND", List.of("GARA.TTF", "garamond.ttf"));
    private static final String DEFAULT_FONT_RESOURCE = "NotoSansSC.ttf";
    private static final String LATIN_SERIF_RESOURCE = "EBGaramond-Regular.ttf";
    private final CertificatePdfCache pdfCache = new CertificatePdfCache();

    @Autowired
    private FileSystemMapper fileMapper;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private FileStorageService fileStorageService;

    @Value("${file.upload.path:/tmp/uploads/}")
    private String uploadPath;
    @Value("${certificate.fonts.path:/app/certificate-fonts}")
    private String fontPath = "/app/certificate-fonts";

    public String normalizeAndValidateSchema(String schemaJson) {
        try {
            CertificateTemplateSchemaDTO schema = readSchema(schemaJson, false);
            Set<String> selectedFonts = new HashSet<>();
            for (CertificateTextBlockDTO block : schema.getBlocks()) {
                selectedFonts.add(block.getChineseFontFamily());
                selectedFonts.add(block.getLatinFontFamily());
            }
            for (String family : selectedFonts) {
                if (findFontFile(family) == null && bundledFont(family) == null) throw unavailableFont(family);
            }
            return objectMapper.writeValueAsString(schema);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模板占位符配置格式错误", e);
        }
    }

    private CertificateTemplateSchemaDTO readSchema(String schemaJson, boolean editing) {
        if (!StringUtils.hasText(schemaJson)) throw new IllegalArgumentException("请至少添加一个文字占位符");
        try {
            CertificateTemplateSchemaDTO schema = objectMapper.readValue(schemaJson, CertificateTemplateSchemaDTO.class);
            if (schema == null) throw new IllegalArgumentException("模板占位符配置格式错误");
            if (!editing && (schema.getBlocks() == null || schema.getBlocks().isEmpty()) && !isQrEnabled(schema.getQrCode())) {
                throw new IllegalArgumentException("请至少添加一个文字占位符");
            }
            if (schema.getBlocks() == null) schema.setBlocks(new ArrayList<>());
            if (schema.getBlocks().size() > MAX_BLOCKS) throw new IllegalArgumentException("文字块不能超过 " + MAX_BLOCKS + " 个");
            for (int i = 0; i < schema.getBlocks().size(); i++) normalizeBlock(schema.getBlocks().get(i), i, editing);
            normalizeQrCode(schema.getQrCode());
            schema.setVersion(schema.getVersion() != null && schema.getVersion() >= 3 ? 3 : 2);
            return schema;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模板占位符配置格式错误", e);
        }
    }

    public byte[] renderBackground(Long fileId) throws Exception {
        return renderBackgroundImage(fileId, 3).bytes();
    }

    public PreviewImage renderBackgroundImage(Long fileId, int schemaVersion) throws Exception {
        try (PDDocument document = PDDocument.load(resolvePdfFile(fileId))) {
            ensureSinglePage(document);
            removeFormFields(document);
            int rotation = schemaVersion >= 3 ? 0 : pageRotation(document.getPage(0));
            return new PreviewImage(renderPng(document), rotation);
        }
    }

    public byte[] renderPreview(Long fileId, String schemaJson, boolean team, LocalDate issueDate) throws Exception {
        CertificateTemplateSchemaDTO schema = readSchema(schemaJson, false);
        return cachedPdf(resolvePdfFile(fileId), schema, sampleContents(schema, team, issueDate), SAMPLE_NUMBER);
    }

    public PreviewImage renderPreviewImage(Long fileId, String schemaJson, boolean team, LocalDate issueDate) throws Exception {
        CertificateTemplateSchemaDTO schema = readSchema(schemaJson, true);
        File template = resolvePdfFile(fileId);
        byte[] pdf = cachedPdf(template, schema, sampleContents(schema, team, issueDate), SAMPLE_NUMBER);
        int rotation = 0;
        if (schema.getVersion() < 3) {
            try (PDDocument background = PDDocument.load(template)) {
                rotation = pageRotation(background.getPage(0));
            }
        }
        try (PDDocument preview = PDDocument.load(pdf)) {
            return new PreviewImage(renderPng(preview), rotation);
        }
    }

    public record PreviewImage(byte[] bytes, int rotation) { }

    private List<String> sampleContents(CertificateTemplateSchemaDTO schema, boolean team, LocalDate issueDate) {
        CertificateIssue sample = new CertificateIssue();
        sample.setCertificateNo(SAMPLE_NUMBER);
        sample.setAwardName("一等奖（金奖）");
        sample.setAwardNameEn("First Prize (Gold Medal)");
        sample.setTeamName(team ? "星辰算法队" : null);
        sample.setCertificateKind(team ? 1 : 0);
        sample.setIssueDate(issueDate == null ? LocalDate.now() : issueDate);
        List<CertificateIssueMember> members = new ArrayList<>();
        int count = team ? 4 : 1;
        for (int i = 0; i < count; i++) {
            CertificateIssueMember member = new CertificateIssueMember();
            member.setMemberName(List.of("张三", "李四", "王五", "赵六").get(i));
            member.setStudentId("2026000" + (i + 1));
            member.setSchoolName("示例大学");
            member.setSortOrder(i);
            members.add(member);
        }
        return resolveBlockContents(schema, sample, members, true);
    }

    public byte[] renderIssuedCertificate(File templateFile, String schemaJson, CertificateIssue issue,
                                          List<CertificateIssueMember> members) throws Exception {
        CertificateTemplateSchemaDTO schema = readSchema(schemaJson, false);
        List<String> contents = resolveBlockContents(schema, issue, members, false);
        return cachedPdf(templateFile, schema, contents, issue.getCertificateNo());
    }

    private byte[] cachedPdf(File templateFile, CertificateTemplateSchemaDTO schema,
                             List<String> contents, String issueNumber) throws Exception {
        String certificateNo = isQrEnabled(schema.getQrCode()) ? issueNumber : null;
        String key = CertificatePdfCache.key(templateFile, objectMapper.writeValueAsString(schema),
                objectMapper.writeValueAsString(contents), certificateNo);
        return pdfCache.get(key, () -> renderDocument(templateFile, schema, contents, certificateNo, this::renderImageOnlyPdf));
    }

    public File resolvePdfFile(Long fileId) {
        if (fileId == null) throw new IllegalArgumentException("PDF 模板文件不能为空");
        FileSystem fileInfo = fileMapper.selectById(fileId);
        if (fileInfo == null || !StringUtils.hasText(fileInfo.getName()) || !fileInfo.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IllegalArgumentException("模板文件不存在或不是 PDF");
        }
        File file;
        try {
            if (fileStorageService != null) {
                file = fileStorageService.materialize(fileInfo);
            } else {
                String cleanUrl = fileInfo.getUrl();
                if (cleanUrl.startsWith("/api/uploads/")) cleanUrl = cleanUrl.substring("/api/uploads/".length());
                else if (cleanUrl.startsWith("/uploads/")) cleanUrl = cleanUrl.substring("/uploads/".length());
                String base = uploadPath.endsWith(File.separator) || uploadPath.endsWith("/") ? uploadPath : uploadPath + File.separator;
                file = new File(base, cleanUrl);
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("PDF 模板文件读取失败", e);
        }
        if (!file.exists() || !file.isFile()) throw new IllegalArgumentException("PDF 模板物理文件不存在");
        return file;
    }

    public void validateSinglePagePdf(Long fileId) {
        File file = resolvePdfFile(fileId);
        try (PDDocument document = PDDocument.load(file)) {
            ensureSinglePage(document);
        } catch (Exception e) {
            if (e instanceof IllegalArgumentException) throw (IllegalArgumentException) e;
            throw new IllegalArgumentException("无法读取 PDF 模板文件：" + e.getMessage(), e);
        }
    }

    private List<String> resolveBlockContents(CertificateTemplateSchemaDTO schema, CertificateIssue issue,
                                              List<CertificateIssueMember> members, boolean preview) {
        Map<String, String> values = placeholderValues(issue, members);
        return schema.getBlocks().stream()
                .map(block -> preview && block.getPreviewText() != null
                        ? block.getPreviewText() : replacePlaceholders(block.getContent(), values))
                .toList();
    }

    private <T> T renderDocument(File templateFile, CertificateTemplateSchemaDTO schema, List<String> contents,
                                 String certificateNo, DocumentOutput<T> output) throws Exception {
        try (PDDocument document = PDDocument.load(templateFile)) {
            ensureSinglePage(document);
            PDPage page = document.getPage(0);
            PageGeometry geometry = pageGeometry(page, schema.getVersion() >= 3);
            try (DocumentFonts fonts = new DocumentFonts(document)) {
                for (int index = 0; index < schema.getBlocks().size(); index++) {
                    drawBlock(document, page, geometry, fonts, schema.getBlocks().get(index), contents.get(index));
                }
                if (isQrEnabled(schema.getQrCode())) {
                    drawQrCode(document, page, geometry, schema.getQrCode(), certificateNo);
                }
                removeFormFields(document);
                return output.render(document);
            }
        }
    }

    @FunctionalInterface
    private interface DocumentOutput<T> {
        T render(PDDocument document) throws Exception;
    }

    private byte[] renderPng(PDDocument document) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            BufferedImage image = renderer.renderImage(0, rasterScale(document.getPage(0), PREVIEW_DPI), ImageType.RGB);
            try {
                ImageIO.write(image, "png", output);
                return output.toByteArray();
            } finally {
                image.flush();
            }
        }
    }

    private float rasterScale(PDPage page, float dpi) {
        PDRectangle box = page.getCropBox();
        float unit = page.getUserUnit();
        if (!Float.isFinite(box.getWidth()) || !Float.isFinite(box.getHeight())
                || box.getWidth() <= 0 || box.getHeight() <= 0 || !Float.isFinite(unit) || unit <= 0) {
            throw new IllegalArgumentException("证书 PDF 页面尺寸无效");
        }
        double scale = dpi / 72d * unit;
        double width = box.getWidth() * scale;
        double height = box.getHeight() * scale;
        double limit = Math.min(1d, Math.sqrt(MAX_RASTER_PIXELS / (width * height)));
        limit = Math.min(limit, MAX_RASTER_DIMENSION / Math.max(width, height));
        return (float) (scale * limit);
    }

    private PageGeometry pageGeometry(PDPage page, boolean visibleCoordinates) {
        PDRectangle crop = page.getCropBox();
        float left = crop.getLowerLeftX();
        float right = crop.getUpperRightX();
        float bottom = crop.getLowerLeftY();
        float top = crop.getUpperRightY();
        int rotation = visibleCoordinates ? pageRotation(page) : 0;
        Matrix transform = switch (rotation) {
            case 90 -> new Matrix(0, 1, -1, 0, right, bottom);
            case 180 -> new Matrix(-1, 0, 0, -1, right, top);
            case 270 -> new Matrix(0, -1, 1, 0, left, top);
            default -> Matrix.getTranslateInstance(left, bottom);
        };
        boolean sideways = rotation == 90 || rotation == 270;
        return new PageGeometry(sideways ? crop.getHeight() : crop.getWidth(),
                sideways ? crop.getWidth() : crop.getHeight(), visibleCoordinates ? page.getUserUnit() : 1f, transform);
    }

    private int pageRotation(PDPage page) {
        return Math.floorMod(page.getRotation(), 360);
    }

    private record PageGeometry(float width, float height, float unit, Matrix transform) { }

    /** Fresh pages retain only the rendered pixels, never the source text, forms or attachments. */
    public byte[] renderImageOnlyPdf(PDDocument source) throws Exception {
        try (PDDocument prepared = prepareForRasterization(source);
             PDDocument result = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            result.setVersion(1.7f);
            PDFRenderer renderer = new PDFRenderer(prepared);
            renderer.setSubsamplingAllowed(true);
            for (int index = 0; index < prepared.getNumberOfPages(); index++) {
                PDPage original = prepared.getPage(index);
                PDRectangle box = original.getCropBox();
                float unit = original.getUserUnit();
                BufferedImage image = renderer.renderImage(index, rasterScale(original, CERTIFICATE_DPI), ImageType.RGB);
                try {
                    int rotation = pageRotation(original);
                    boolean sideways = rotation == 90 || rotation == 270;
                    PDRectangle size = new PDRectangle(sideways ? box.getHeight() : box.getWidth(),
                            sideways ? box.getWidth() : box.getHeight());
                    PDPage page = new PDPage(size);
                    page.setUserUnit(unit);
                    result.addPage(page);
                    PDImageXObject bitmap = hasContinuousTone(image)
                            ? JPEGFactory.createFromImage(result, image, CERTIFICATE_JPEG_QUALITY, (int) CERTIFICATE_DPI)
                            : LosslessFactory.createFromImage(result, image);
                    try (PDPageContentStream stream = new PDPageContentStream(result, page)) {
                        stream.drawImage(bitmap, 0, 0, size.getWidth(), size.getHeight());
                    }
                } finally {
                    image.flush();
                }
            }
            AccessPermission permissions = new AccessPermission();
            permissions.setCanPrint(true);
            permissions.setCanPrintDegraded(true);
            permissions.setCanModify(false);
            permissions.setCanExtractContent(false);
            permissions.setCanExtractForAccessibility(false);
            permissions.setCanModifyAnnotations(false);
            permissions.setCanFillInForm(false);
            permissions.setCanAssembleDocument(false);
            // An empty user password permits normal viewing/printing; compliant editors
            // require the separate random owner password for modification or extraction.
            StandardProtectionPolicy protection = new StandardProtectionPolicy(UUID.randomUUID().toString(), "", permissions);
            protection.setEncryptionKeyLength(128);
            protection.setPreferAES(true);
            result.protect(protection);
            result.save(output);
            return output.toByteArray();
        }
    }

    private boolean hasContinuousTone(BufferedImage image) {
        // Sampling avoids the costly PNG predictor/compression pass on photographic
        // backgrounds. Flat artwork and text keep their exact pixels losslessly.
        var colors = new HashSet<Integer>();
        int stepX = Math.max(1, image.getWidth() / 128);
        int stepY = Math.max(1, image.getHeight() / 128);
        for (int y = 0; y < image.getHeight(); y += stepY) {
            for (int x = 0; x < image.getWidth(); x += stepX) {
                colors.add(image.getRGB(x, y));
                if (colors.size() > 512) return true;
            }
        }
        return false;
    }

    private PDDocument prepareForRasterization(PDDocument source) throws IOException {
        // Saving completes subset font embedding and the CID-to-glyph maps. Rendering
        // an unfinished in-memory font would substitute or lose Chinese characters.
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            source.save(bytes);
            return PDDocument.load(bytes.toByteArray());
        }
    }

    private void ensureSinglePage(PDDocument document) {
        if (document.getNumberOfPages() != 1) {
            throw new IllegalArgumentException("证书模板 PDF 必须且只能包含 1 页");
        }
    }

    /** 签发成品不得保留模板中的任何可交互 PDF 表单域。 */
    private void removeFormFields(PDDocument document) throws Exception {
        PDAcroForm acroForm = document.getDocumentCatalog().getAcroForm();
        if (acroForm == null) return;
        for (PDPage page : document.getPages()) {
            page.getAnnotations().removeIf(annotation -> annotation instanceof PDAnnotationWidget);
        }
        document.getDocumentCatalog().setAcroForm(null);
    }

    private void drawBlock(PDDocument document, PDPage page, PageGeometry geometry, DocumentFonts fonts,
                           CertificateTextBlockDTO block, String renderedText) throws Exception {
        if (renderedText.isEmpty()) return;
        boolean bounded = block.getHeight() != null;
        List<List<TextRun>> paragraphs = new ArrayList<>();
        for (String line : renderedText.split("\\R", -1)) {
            paragraphs.add(textRuns(bounded ? line.replace("\t", "    ") : line, fonts, block, geometry.unit()));
        }
        float maxWidth = (float) (geometry.width() * block.getWidth() / 100d);
        float maxHeight = bounded ? (float) (geometry.height() * block.getHeight() / 100d) : 0;
        float floor = block.getMinFontSize().floatValue() / geometry.unit();
        boolean autoFit = Boolean.TRUE.equals(block.getAutoFit());
        BlockLayout layout = bounded
                ? boundedLayout(paragraphs, block, maxWidth, maxHeight, floor, autoFit)
                : legacyLayout(paragraphs, maxWidth, floor, autoFit);
        if (layout.fontSize() == 0) return;

        float baseX = (float) (geometry.width() * block.getX() / 100d);
        float top = (float) (geometry.height() * (1 - block.getY() / 100d));
        float firstBaseline = top - layout.ascent();
        if (bounded) {
            float freeHeight = maxHeight - layout.height();
            firstBaseline -= switch (block.getVerticalAlignment()) {
                case "MIDDLE" -> freeHeight / 2f;
                case "BOTTOM" -> freeHeight;
                default -> 0;
            };
        }
        Color color = parseColor(block.getColor());
        try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
            stream.saveGraphicsState();
            stream.transform(geometry.transform());
            if (bounded) {
                stream.addRect(baseX, top - maxHeight, maxWidth, maxHeight);
                stream.clip();
            }
            stream.setNonStrokingColor(color);
            stream.setStrokingColor(color);
            for (int lineIndex = 0; lineIndex < layout.lines().size(); lineIndex++) {
                List<TextRun> line = layout.lines().get(lineIndex);
                if (line.isEmpty()) continue;
                float y = firstBaseline - lineIndex * layout.lineAdvance();
                if (bounded && (y + layout.ascent() < top - maxHeight || y - layout.descent() > top)) continue;
                float lineWidth = lineWidth(line, layout.scale(), floor);
                float x = switch (block.getAlignment()) {
                    case "RIGHT" -> baseX + maxWidth - lineWidth;
                    case "CENTER" -> baseX + (maxWidth - lineWidth) / 2f;
                    default -> baseX;
                };
                float cursor = x;
                for (TextRun run : line) {
                    float runSize = run.sizeAt(layout.scale(), floor);
                    stream.setLineWidth(Math.max(0.15f / geometry.unit(), runSize / 40f));
                    stream.beginText();
                    stream.setFont(run.font(), runSize);
                    stream.setRenderingMode(Boolean.TRUE.equals(block.getBold()) ? RenderingMode.FILL_STROKE : RenderingMode.FILL);
                    stream.newLineAtOffset(cursor, y);
                    stream.showText(run.text());
                    stream.endText();
                    cursor += run.widthAt(layout.scale(), floor);
                }
                if (Boolean.TRUE.equals(block.getUnderline()) && lineWidth > 0) {
                    float underlineY = y - layout.fontSize() * 0.15f;
                    stream.setLineWidth(Math.max(0.4f / geometry.unit(), layout.fontSize() / 20f));
                    stream.moveTo(x, underlineY);
                    stream.lineTo(x + lineWidth, underlineY);
                    stream.stroke();
                }
            }
            stream.restoreGraphicsState();
        }
    }

    private BlockLayout legacyLayout(List<List<TextRun>> lines, float maxWidth, float floor, boolean autoFit) {
        float scale = autoFit ? fitScale(lines, maxWidth, floor) : 1f;
        float fontSize = 0;
        for (List<TextRun> line : lines) {
            for (TextRun run : line) fontSize = Math.max(fontSize, run.sizeAt(scale, floor));
        }
        // Templates saved without a box height use the original baseline and interline spacing.
        return new BlockLayout(lines, scale, fontSize, fontSize, 0, fontSize * 1.35f);
    }

    private BlockLayout boundedLayout(List<List<TextRun>> paragraphs, CertificateTextBlockDTO block,
                                      float width, float height, float floor, boolean autoFit) throws IOException {
        List<List<Glyph>> glyphs = new ArrayList<>();
        for (List<TextRun> paragraph : paragraphs) glyphs.add(glyphs(paragraph));
        List<FontMetrics> metrics = paragraphs.stream().flatMap(List::stream).map(FontMetrics::from).distinct().toList();
        if (metrics.isEmpty()) return new BlockLayout(List.of(), 1f, 0, 0, 0, 0);
        boolean underline = Boolean.TRUE.equals(block.getUnderline());
        MeasuredLayout layout = measure(glyphs, metrics, width, 1f, floor, underline);
        if (autoFit && !layout.fits(width, height)) {
            layout = measure(glyphs, metrics, width, 0, floor, underline);
            if (layout.fits(width, height)) {
                float low = 0;
                float high = 1f;
                for (int iteration = 0; iteration < 16; iteration++) {
                    float scale = (low + high) / 2;
                    MeasuredLayout candidate = measure(glyphs, metrics, width, scale, floor, underline);
                    if (candidate.fits(width, height)) {
                        low = scale;
                        layout = candidate;
                    } else high = scale;
                }
            }
        }
        return new BlockLayout(layout.lines().stream().map(WrappedLine::runs).toList(), layout.scale(),
                layout.fontSize(), layout.ascent(), layout.descent(), layout.lineAdvance());
    }

    private List<Glyph> glyphs(List<TextRun> runs) throws IOException {
        List<Glyph> glyphs = new ArrayList<>();
        String text = String.join("", runs.stream().map(TextRun::text).toList());
        BreakIterator lineBreaks = BreakIterator.getLineInstance(Locale.ROOT);
        lineBreaks.setText(text);
        int nextBreak = lineBreaks.next();
        int position = 0;
        for (TextRun run : runs) {
            for (int offset = 0; offset < run.text().length();) {
                int codePoint = run.text().codePointAt(offset);
                int end = offset + Character.charCount(codePoint);
                String value = run.text().substring(offset, end);
                position += end - offset;
                boolean breakAfter = position == nextBreak;
                if (breakAfter) nextBreak = lineBreaks.next();
                glyphs.add(new Glyph(run, value, run.font().getStringWidth(value) / 1000f, breakAfter,
                        Character.isWhitespace(codePoint)));
                offset = end;
            }
        }
        return glyphs;
    }

    private MeasuredLayout measure(List<List<Glyph>> paragraphs, List<FontMetrics> metrics, float width,
                                   float scale, float floor, boolean underline) {
        float ascent = 0;
        float descent = 0;
        float fontSize = 0;
        for (FontMetrics font : metrics) {
            float size = sizeAt(font.size(), scale, floor);
            fontSize = Math.max(fontSize, size);
            ascent = Math.max(ascent, size * font.ascent());
            descent = Math.max(descent, size * font.descent());
        }
        if (underline) descent = Math.max(descent, fontSize * .18f);
        List<WrappedLine> lines = new ArrayList<>();
        for (List<Glyph> paragraph : paragraphs) wrap(paragraph, width, scale, floor, lines);
        return new MeasuredLayout(lines, scale, fontSize, ascent, descent, ascent + descent + fontSize * .18f);
    }

    private void wrap(List<Glyph> paragraph, float width, float scale, float floor, List<WrappedLine> lines) {
        if (paragraph.isEmpty()) lines.add(new WrappedLine(paragraph, 0));
        int start = 0;
        while (start < paragraph.size()) {
            int end = start;
            int lastBreak = start;
            float lineWidth = 0;
            while (end < paragraph.size()) {
                Glyph glyph = paragraph.get(end);
                float nextWidth = lineWidth + glyph.widthAt(scale, floor);
                if (end > start && nextWidth > width) break;
                lineWidth = nextWidth;
                end++;
                if (glyph.breakAfter()) lastBreak = end;
            }
            boolean softWrap = end < paragraph.size();
            if (softWrap && lastBreak > start) end = lastBreak;
            int textEnd = end;
            if (softWrap) {
                while (textEnd > start && paragraph.get(textEnd - 1).space()) textEnd--;
            }
            List<Glyph> line = paragraph.subList(start, textEnd);
            float visibleWidth = 0;
            for (Glyph glyph : line) visibleWidth += glyph.widthAt(scale, floor);
            lines.add(new WrappedLine(line, visibleWidth));
            start = end;
            if (softWrap) {
                while (start < paragraph.size() && paragraph.get(start).space()) start++;
            }
        }
    }

    private record Glyph(TextRun style, String text, float width, boolean breakAfter, boolean space) {
        float widthAt(float scale, float floor) {
            return width * style.sizeAt(scale, floor);
        }
    }

    private record WrappedLine(List<Glyph> glyphs, float width) {
        List<TextRun> runs() {
            List<TextRun> runs = new ArrayList<>();
            int start = 0;
            while (start < glyphs.size()) {
                TextRun style = glyphs.get(start).style();
                StringBuilder text = new StringBuilder();
                float width = 0;
                do {
                    Glyph glyph = glyphs.get(start++);
                    text.append(glyph.text());
                    width += glyph.width();
                } while (start < glyphs.size() && glyphs.get(start).style() == style);
                runs.add(new TextRun(style.font(), style.size(), text.toString(), width));
            }
            return runs;
        }
    }

    private record FontMetrics(float size, float ascent, float descent) {
        static FontMetrics from(TextRun run) {
            var descriptor = run.font().getFontDescriptor();
            float ascent = descriptor == null ? .8f : descriptor.getAscent() / 1000f;
            float descent = descriptor == null ? .2f : -descriptor.getDescent() / 1000f;
            return new FontMetrics(run.size(), ascent > 0 ? ascent : .8f, descent >= 0 ? descent : .2f);
        }
    }

    private record MeasuredLayout(List<WrappedLine> lines, float scale, float fontSize, float ascent,
                                  float descent, float lineAdvance) {
        boolean fits(float width, float height) {
            return ascent + descent + Math.max(0, lines.size() - 1) * lineAdvance <= height
                    && lines.stream().noneMatch(line -> line.width() > width);
        }
    }

    private record BlockLayout(List<List<TextRun>> lines, float scale, float fontSize, float ascent,
                               float descent, float lineAdvance) {
        float height() { return ascent + descent + Math.max(0, lines.size() - 1) * lineAdvance; }
    }

    private List<TextRun> textRuns(String line, DocumentFonts fonts, CertificateTextBlockDTO block,
                                    float unit) throws IOException {
        List<TextRun> runs = new ArrayList<>();
        PDType0Font runFont = null;
        float runSize = 0;
        StringBuilder runText = new StringBuilder();
        for (int offset = 0; offset < line.length();) {
            int codePoint = line.codePointAt(offset);
            offset += Character.charCount(codePoint);
            boolean chinese = usesChineseStyle(codePoint);
            String family = chinese ? block.getChineseFontFamily() : block.getLatinFontFamily();
            float size = (chinese ? block.getChineseFontSize() : block.getLatinFontSize()).floatValue() / unit;
            PDType0Font font = fonts.get(family);
            String glyph = new String(Character.toChars(codePoint));
            if (!canEncode(font, glyph)) {
                if (!"SIMKAI".equals(family)) font = fonts.get("SIMKAI");
                if (!canEncode(font, glyph)) glyph = "?";
            }
            if (runFont != null && (font != runFont || size != runSize)) {
                runs.add(textRun(runFont, runSize, runText.toString()));
                runText.setLength(0);
            }
            runFont = font;
            runSize = size;
            runText.append(glyph);
        }
        if (runFont != null) runs.add(textRun(runFont, runSize, runText.toString()));
        return runs;
    }

    private boolean usesChineseStyle(int codePoint) {
        if (Character.isDigit(codePoint)) return false;
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || Character.UnicodeBlock.of(codePoint) == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || (codePoint >= 0xFF01 && codePoint <= 0xFF60 && script != Character.UnicodeScript.LATIN);
    }

    private boolean canEncode(PDType0Font font, String glyph) {
        try {
            font.encode(glyph);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    private TextRun textRun(PDType0Font font, float size, String text) throws IOException {
        return new TextRun(font, size, text, font.getStringWidth(text) / 1000f);
    }

    private float fitScale(List<List<TextRun>> lines, float maxWidth, float floor) {
        if (fits(lines, maxWidth, 1f, floor)) return 1f;
        float low = 0;
        float high = 1;
        for (int iteration = 0; iteration < 20; iteration++) {
            float middle = (low + high) / 2f;
            if (fits(lines, maxWidth, middle, floor)) low = middle;
            else high = middle;
        }
        return low;
    }

    private boolean fits(List<List<TextRun>> lines, float maxWidth, float scale, float floor) {
        for (List<TextRun> line : lines) {
            if (lineWidth(line, scale, floor) > maxWidth) return false;
        }
        return true;
    }

    private float lineWidth(List<TextRun> line, float scale, float floor) {
        float width = 0;
        for (TextRun run : line) width += run.widthAt(scale, floor);
        return width;
    }

    private record TextRun(PDType0Font font, float size, String text, float widthPerUnit) {
        float sizeAt(float scale, float floor) {
            return CertificateTemplateRenderService.sizeAt(size, scale, floor);
        }

        float widthAt(float scale, float floor) {
            return widthPerUnit * sizeAt(scale, floor);
        }
    }

    private static float sizeAt(float size, float scale, float floor) {
        return Math.max(Math.min(floor, size), size * scale);
    }

    private Map<String, String> placeholderValues(CertificateIssue issue, List<CertificateIssueMember> members) {
        List<CertificateIssueMember> ordered = members == null ? List.of() : members.stream()
                .sorted((a, b) -> Integer.compare(a.getSortOrder() == null ? 99 : a.getSortOrder(), b.getSortOrder() == null ? 99 : b.getSortOrder()))
                .toList();
        String names = String.join("、", ordered.stream().map(CertificateIssueMember::getMemberName).map(this::emptyIfNull).toList());
        String ids = String.join("、", ordered.stream().map(CertificateIssueMember::getStudentId).map(this::emptyIfNull).toList());
        String schools = String.join("、", ordered.stream().map(CertificateIssueMember::getSchoolName).filter(StringUtils::hasText).toList());
        CertificateIssueMember first = ordered.isEmpty() ? new CertificateIssueMember() : ordered.get(0);
        Map<String, String> values = new HashMap<>(issue.getCustomFields());
        putPlaceholder(values, issue.getTeamName(), "teamname", "队伍名称");
        putPlaceholder(values, names, "members", "获奖人姓名");
        putPlaceholder(values, ids, "studentids", "获奖人学号");
        putPlaceholder(values, schools, "schools", "获奖人学校");
        putPlaceholder(values, first.getMemberName(), "name", "姓名");
        putPlaceholder(values, first.getStudentId(), "studentid", "学号");
        putPlaceholder(values, first.getSchoolName(), "school", "学校");
        putPlaceholder(values, issue.getAwardName(), "award", "奖项", "awardZh", "奖项中文名");
        putPlaceholder(values, issue.getAwardNameEn(), "awardEn", "奖项英文名");
        putPlaceholder(values, issue.getCertificateNo(), "number", "编号");
        putPlaceholder(values, issue.getIssueDate() == null ? "" : CHINESE_DATE.format(issue.getIssueDate()), "date", "落款日期");
        for (int i = 1; i <= 10; i++) {
            CertificateIssueMember member = ordered.size() >= i ? ordered.get(i - 1) : null;
            putPlaceholder(values, member == null ? null : member.getMemberName(), "member" + i + "name", "队员" + i + "姓名");
            putPlaceholder(values, member == null ? null : member.getStudentId(), "member" + i + "id", "队员" + i + "学号");
            putPlaceholder(values, member == null ? null : member.getSchoolName(), "member" + i + "school", "队员" + i + "学校");
        }
        return values;
    }

    private String replacePlaceholders(String content, Map<String, String> values) {
        return PLACEHOLDER.matcher(emptyIfNull(content)).replaceAll(match ->
                Matcher.quoteReplacement(emptyIfNull(values.get(match.group(1).strip()))));
    }

    private void putPlaceholder(Map<String, String> values, String value, String... names) {
        for (String name : names) values.put(name, emptyIfNull(value));
    }

    private String emptyIfNull(String value) {
        return value == null ? "" : value;
    }

    private void normalizeBlock(CertificateTextBlockDTO block, int index, boolean editing) {
        if (block == null) throw new IllegalArgumentException("第 " + (index + 1) + " 个文字块为空");
        if (!StringUtils.hasText(block.getId())) block.setId(UUID.randomUUID().toString());
        if (!editing && !StringUtils.hasText(block.getContent())) throw new IllegalArgumentException("第 " + (index + 1) + " 个文字块内容不能为空");
        block.setX(clamp(block.getX(), 0, 99, 10));
        block.setY(clamp(block.getY(), 0, block.getHeight() == null ? 96 : 99, 40));
        block.setWidth(clamp(block.getWidth(), 1, 100, 80));
        if (block.getX() + block.getWidth() > 100) block.setWidth(100 - block.getX());
        if (block.getHeight() != null) {
            block.setHeight(clamp(block.getHeight(), 1, 100 - block.getY(), 8));
            String alignment = StringUtils.hasText(block.getVerticalAlignment())
                    ? block.getVerticalAlignment().strip().toUpperCase(Locale.ROOT) : "TOP";
            block.setVerticalAlignment(List.of("TOP", "MIDDLE", "BOTTOM").contains(alignment) ? alignment : "TOP");
        } else block.setVerticalAlignment(null);
        block.setFontSize(clamp(block.getFontSize(), 6, 120, 28));
        block.setFontFamily(normalizeFont(block.getFontFamily()));
        block.setChineseFontFamily(StringUtils.hasText(block.getChineseFontFamily()) ? normalizeFont(block.getChineseFontFamily()) : block.getFontFamily());
        block.setLatinFontFamily(StringUtils.hasText(block.getLatinFontFamily()) ? normalizeFont(block.getLatinFontFamily()) : block.getFontFamily());
        block.setChineseFontSize(clamp(block.getChineseFontSize(), 6, 120, block.getFontSize()));
        block.setLatinFontSize(clamp(block.getLatinFontSize(), 6, 120, block.getFontSize()));
        block.setMinFontSize(clamp(block.getMinFontSize(), 6, Math.max(block.getChineseFontSize(), block.getLatinFontSize()), 12));
        String alignment = StringUtils.hasText(block.getAlignment()) ? block.getAlignment().toUpperCase(Locale.ROOT) : "CENTER";
        if (!List.of("LEFT", "CENTER", "RIGHT").contains(alignment)) alignment = "CENTER";
        block.setAlignment(alignment);
        block.setColor(normalizeColor(block.getColor()));
        if (block.getAutoFit() == null) block.setAutoFit(true);
        if (block.getBold() == null) block.setBold(false);
        if (block.getUnderline() == null) block.setUnderline(false);
    }

    private boolean isQrEnabled(CertificateQrCodeBlockDTO qrCode) {
        return qrCode != null && Boolean.TRUE.equals(qrCode.getEnabled());
    }

    private void normalizeQrCode(CertificateQrCodeBlockDTO qrCode) {
        if (qrCode == null) return;
        if (qrCode.getEnabled() == null) qrCode.setEnabled(false);
        qrCode.setSize(clamp(qrCode.getSize(), 5, 40, 14));
        qrCode.setX(clamp(qrCode.getX(), 0, 100 - qrCode.getSize(), 82));
        qrCode.setY(clamp(qrCode.getY(), 0, 96, 72));
        if (qrCode.getX() + qrCode.getSize() > 100) qrCode.setX(100 - qrCode.getSize());
    }

    private void drawQrCode(PDDocument document, PDPage page, PageGeometry geometry, CertificateQrCodeBlockDTO qrCode,
                            String certificateNo) throws Exception {
        if (!StringUtils.hasText(certificateNo)) return;
        BufferedImage image = createQrImage(verifyUrl(certificateNo), 512);
        PDImageXObject pdfImage = LosslessFactory.createFromImage(document, image);
        float size = (float) (geometry.width() * qrCode.getSize() / 100d);
        float x = (float) (geometry.width() * qrCode.getX() / 100d);
        float y = (float) (geometry.height() * (1 - qrCode.getY() / 100d)) - size;
        try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
            stream.saveGraphicsState();
            stream.transform(geometry.transform());
            stream.drawImage(pdfImage, x, Math.max(0, y), size, size);
            stream.restoreGraphicsState();
        }
    }

    private String verifyUrl(String certificateNo) {
        return VERIFY_BASE_URL + "?number=" + URLEncoder.encode(certificateNo, StandardCharsets.UTF_8);
    }

    private BufferedImage createQrImage(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, StandardCharsets.UTF_8.name());
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);
        BitMatrix matrix = new MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        int transparent = new Color(255, 255, 255, 0).getRGB();
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                image.setRGB(x, y, matrix.get(x, y) ? Color.BLACK.getRGB() : transparent);
            }
        }
        return image;
    }

    private double clamp(Double value, double min, double max, double fallback) {
        double normalized = value == null || !Double.isFinite(value) ? fallback : value;
        return Math.max(min, Math.min(max, normalized));
    }

    private String normalizeFont(String fontFamily) {
        if (!StringUtils.hasText(fontFamily)) return "SIMKAI";
        String normalized = fontFamily.strip().toUpperCase(Locale.ROOT).replace(' ', '_');
        return FONT_FILES.containsKey(normalized) ? normalized : "SIMKAI";
    }

    private String normalizeColor(String color) {
        if (color != null && color.matches("#[0-9a-fA-F]{6}")) return color.toUpperCase(Locale.ROOT);
        return "#000000";
    }

    private Color parseColor(String color) {
        try { return Color.decode(normalizeColor(color)); }
        catch (Exception ignored) { return Color.BLACK; }
    }

    private final class DocumentFonts implements AutoCloseable {
        private final PDDocument document;
        private final Map<String, LoadedFont> fonts = new HashMap<>();

        private DocumentFonts(PDDocument document) {
            this.document = document;
        }

        private PDType0Font get(String family) {
            return fonts.computeIfAbsent(family, key -> loadFont(document, key)).font();
        }

        @Override
        public void close() {
            for (LoadedFont font : fonts.values()) font.close();
        }
    }

    private LoadedFont loadFont(PDDocument document, String family) {
        Path external = findFontFile(family);
        String fileName = external == null ? bundledFont(family) : external.getFileName().toString();
        if (fileName == null) throw unavailableFont(family);
        try (InputStream input = external == null ? getClass().getResourceAsStream("/fonts/" + fileName) : Files.newInputStream(external)) {
            if (fileName.toLowerCase(Locale.ROOT).endsWith(".ttc")) return loadFontCollection(document, family, input);
            return new LoadedFont(PDType0Font.load(document, input, true), null);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法加载证书字体 " + family + "（" + fileName + "）", e);
        }
    }

    private LoadedFont loadFontCollection(PDDocument document, String family, InputStream input) throws IOException {
        TrueTypeCollection collection = new TrueTypeCollection(input);
        try {
            List<String> names = switch (family) {
                case "SIMSUN" -> List.of("SimSun", "SimSun-Regular", "NSimSun", "NSimSun-Regular");
                case "MICROSOFT_YAHEI" -> List.of("MicrosoftYaHei", "MicrosoftYaHei-Regular", "MSYaHei", "MSYaHei-Regular");
                default -> List.of();
            };
            for (String name : names) {
                TrueTypeFont selected = collection.getFontByName(name);
                if (selected != null) return new LoadedFont(PDType0Font.load(document, selected, true), collection);
            }
            AtomicReference<TrueTypeFont> first = new AtomicReference<>();
            collection.processAllFonts(font -> first.compareAndSet(null, font));
            if (first.get() == null) throw new IOException("字体集合为空");
            return new LoadedFont(PDType0Font.load(document, first.get(), true), collection);
        } catch (IOException | RuntimeException e) {
            collection.close();
            throw e;
        }
    }

    private String bundledFont(String family) {
        // Existing public templates keep their stored family identifiers and the redistributable font fallback.
        String fileName = "GARAMOND".equals(family) ? LATIN_SERIF_RESOURCE : DEFAULT_FONT_RESOURCE;
        return getClass().getResource("/fonts/" + fileName) != null ? fileName : null;
    }

    private Path findFontFile(String family) {
        if (!StringUtils.hasText(fontPath)) return null;
        List<String> fileNames = FONT_FILES.get(family);
        Path directory = Path.of(fontPath);
        if (!Files.isDirectory(directory)) return null;
        for (String fileName : fileNames) {
            Path candidate = directory.resolve(fileName);
            if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) return candidate;
        }
        try (var files = Files.list(directory)) {
            return files.filter(Files::isRegularFile).filter(Files::isReadable)
                    .filter(path -> fileNames.stream().anyMatch(name -> name.equalsIgnoreCase(path.getFileName().toString())))
                    .findFirst().orElse(null);
        } catch (IOException ignored) {
            return null;
        }
    }

    private IllegalArgumentException unavailableFont(String family) {
        return new IllegalArgumentException("服务器未安装证书字体 " + family + "，请在证书字体目录配置 "
                + String.join(" 或 ", FONT_FILES.get(family)));
    }

    private record LoadedFont(PDType0Font font, TrueTypeCollection collection) implements AutoCloseable {
        @Override
        public void close() {
            if (collection != null) {
                try { collection.close(); } catch (Exception ignored) { }
            }
        }
    }
}
