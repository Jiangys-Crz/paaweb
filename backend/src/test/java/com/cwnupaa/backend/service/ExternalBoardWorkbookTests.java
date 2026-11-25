package com.cwnupaa.backend.service;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalBoardWorkbookTests {
    private static final List<String> REQUIRED = List.of("学号", "姓名");
    private static final List<String> OPTIONAL = List.of("是否参与组别评奖");

    @Test
    void readsLegacyAndCurrentHeadersWithoutLosingExplicitEligibility() throws IOException {
        var legacy = ExternalBoardWorkbook.read(file(REQUIRED, List.of("0001", "甲")), REQUIRED, OPTIONAL);
        assertThat(legacy.getFirst().values()).containsExactly("0001", "甲", "");
        var current = ExternalBoardWorkbook.read(file(List.of("学号", "姓名", "是否参与组别评奖"),
                List.of("0001", "甲", "否")), REQUIRED, OPTIONAL);
        assertThat(current.getFirst().values()).containsExactly("0001", "甲", "否");
        var expanded = ExternalBoardWorkbook.read(file(List.of("学号", "姓名", "是否参与组别评奖"),
                List.of("0001", "甲", "否")), REQUIRED, List.of("是否参与组别评奖", "学校或学院"));
        assertThat(expanded.getFirst().values()).containsExactly("0001", "甲", "否", "");
    }

    @Test
    void rejectsUnlabelledEligibilityAndUnknownHeaders() throws IOException {
        var unlabelled = file(REQUIRED, List.of("0001", "甲", "否"));
        assertThatThrownBy(() -> ExternalBoardWorkbook.read(unlabelled, REQUIRED, OPTIONAL))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("模板以外的列");
        var unknown = file(List.of("学号", "姓名", "随意字段"), List.of("0001", "甲", "是"));
        assertThatThrownBy(() -> ExternalBoardWorkbook.read(unknown, REQUIRED, OPTIONAL))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("表头不匹配");
    }

    @Test
    void missingHeaderHasAValidationErrorAndStrictReadersStillRejectExtraColumns() throws IOException {
        var missing = file(List.of(), List.of("0001", "甲"));
        assertThatThrownBy(() -> ExternalBoardWorkbook.read(missing, REQUIRED, OPTIONAL))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("表头不匹配");
        var extra = file(List.of("学号", "姓名", "是否参与组别评奖"), List.of("0001", "甲", "是"));
        assertThatThrownBy(() -> ExternalBoardWorkbook.read(extra, REQUIRED))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("模板以外的列");
    }

    @Test
    void legacySchoolHeadingAliasDoesNotRewriteSchoolOrStudentNumberValues() throws IOException {
        var rows = ExternalBoardWorkbook.read(file(List.of("学校或学院", "学号"), List.of("甲大学", "0001")),
                List.of("学校", "学号"), List.of(), java.util.Map.of("学校或学院", "学校"));
        assertThat(rows.getFirst().values()).containsExactly("甲大学", "0001");
    }

    private MockMultipartFile file(List<String> headers, List<String> values) throws IOException {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("名单");
            if (!headers.isEmpty()) {
                var header = sheet.createRow(0);
                for (int column = 0; column < headers.size(); column++) header.createCell(column).setCellValue(headers.get(column));
            }
            var row = sheet.createRow(1);
            for (int column = 0; column < values.size(); column++) row.createCell(column).setCellValue(values.get(column));
            workbook.write(output);
            return new MockMultipartFile("file", "名单.xlsx", "application/octet-stream", output.toByteArray());
        }
    }
}
