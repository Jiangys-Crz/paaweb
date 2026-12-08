package com.cwnupaa.backend.service;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ExternalBoardWorkbook {
    private static final int MAX_DATA_ROWS = 5000;
    private static final long MAX_FILE_SIZE = 5 * 1024 * 1024;

    private ExternalBoardWorkbook() {}

    public record Row(int line, List<String> values) {}

    public static byte[] template(String sheetName, List<String> headers, Set<Integer> textColumns) {
        return template(sheetName, headers, textColumns, Map.of());
    }

    static byte[] template(String sheetName, List<String> headers, Set<Integer> textColumns,
                           Map<Integer, List<String>> columnChoices) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet(sheetName);
            var header = sheet.createRow(0);
            var bold = workbook.createFont();
            bold.setBold(true);
            var headingStyle = workbook.createCellStyle();
            headingStyle.setFont(bold);
            var textStyle = workbook.createCellStyle();
            textStyle.setDataFormat(workbook.createDataFormat().getFormat("@"));
            for (int column = 0; column < headers.size(); column++) {
                var cell = header.createCell(column);
                cell.setCellValue(headers.get(column));
                cell.setCellStyle(headingStyle);
                sheet.setColumnWidth(column, 24 * 256);
                if (textColumns.contains(column)) sheet.setDefaultColumnStyle(column, textStyle);
            }
            var validations = sheet.getDataValidationHelper();
            columnChoices.forEach((column, choices) -> {
                var constraint = validations.createExplicitListConstraint(choices.toArray(String[]::new));
                var validation = validations.createValidation(constraint,
                        new CellRangeAddressList(1, MAX_DATA_ROWS, column, column));
                validation.setShowErrorBox(true);
                validation.createErrorBox("选项无效", "请选择下拉列表中提供的选项。");
                sheet.addValidationData(validation);
            });
            sheet.createFreezePane(0, 1);
            workbook.write(output);
            return output.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("无法生成 Excel 模板", e);
        }
    }

    public static List<Row> read(MultipartFile file, List<String> headers) {
        return read(file, headers, List.of());
    }

    public static List<Row> read(MultipartFile file, List<String> headers, List<String> optionalHeaders) {
        return read(file, headers, optionalHeaders, Map.of());
    }

    public static List<Row> read(MultipartFile file, List<String> headers, List<String> optionalHeaders,
                                 Map<String, String> headerAliases) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_SIZE) {
            throw invalid("请上传大小不超过 5 MB 的 Excel 文件");
        }
        try (var input = file.getInputStream(); XSSFWorkbook workbook = new XSSFWorkbook(input)) {
            if (workbook.getNumberOfSheets() != 1) throw invalid("请保留模板的一个工作表");
            var sheet = workbook.getSheetAt(0);
            if (sheet.getLastRowNum() > MAX_DATA_ROWS) throw invalid("每次最多导入 5000 行");
            var formatter = new DataFormatter(Locale.ROOT);
            var heading = sheet.getRow(0);
            List<String> fullHeaders = new ArrayList<>(headers);
            fullHeaders.addAll(optionalHeaders);
            List<String> actualHeaders = heading == null ? List.of() : readRow(heading, fullHeaders.size(), formatter).stream()
                    .map(value -> headerAliases.getOrDefault(value, value)).toList();
            int width = actualHeaders.size();
            while (width > 0 && actualHeaders.get(width - 1).isEmpty()) width--;
            if (width < headers.size() || !actualHeaders.subList(0, width).equals(fullHeaders.subList(0, width))) {
                throw invalid("Excel 表头不匹配，请重新下载模板。需要的表头为：" + String.join("、", fullHeaders));
            }

            List<Row> rows = new ArrayList<>();
            for (int index = 1; index <= sheet.getLastRowNum(); index++) {
                var row = sheet.getRow(index);
                if (row == null) continue;
                List<String> values = readRow(row, width, formatter);
                for (int column = width; column < fullHeaders.size(); column++) values.add("");
                if (values.stream().anyMatch(value -> !value.isEmpty())) rows.add(new Row(index + 1, values));
            }
            if (rows.isEmpty()) throw invalid("Excel 中没有可导入的数据");
            return rows;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalid("无法读取 Excel 文件，请使用下载的 .xlsx 模板");
        }
    }

    private static List<String> readRow(org.apache.poi.ss.usermodel.Row row, int width, DataFormatter formatter) {
        int line = row.getRowNum() + 1;
        for (Cell cell : row) {
            if (cell.getColumnIndex() >= width && !cellValue(cell, line, formatter).isEmpty()) {
                throw invalid("第 " + line + " 行含有模板以外的列");
            }
        }
        List<String> values = new ArrayList<>(width);
        for (int column = 0; column < width; column++) values.add(cellValue(row.getCell(column), line, formatter));
        return values;
    }

    private static String cellValue(Cell cell, int line, DataFormatter formatter) {
        if (cell == null || cell.getCellType() == CellType.BLANK) return "";
        if (cell.getCellType() != CellType.STRING && cell.getCellType() != CellType.NUMERIC) {
            throw invalid("第 " + line + " 行只支持文本或数字，请将公式替换为值");
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            double number = cell.getNumericCellValue();
            if (!Double.isFinite(number) || Math.abs(number) >= 1e15) {
                throw invalid("第 " + line + " 行的长数字请以文本格式填写，避免 Excel 改写");
            }
            String format = cell.getCellStyle().getDataFormatString();
            if ("General".equalsIgnoreCase(format) || "@".equals(format)) {
                return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
            }
        }
        return formatter.formatCellValue(cell).strip();
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
