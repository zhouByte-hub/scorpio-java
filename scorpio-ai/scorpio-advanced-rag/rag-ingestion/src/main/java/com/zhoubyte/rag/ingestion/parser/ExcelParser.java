package com.zhoubyte.rag.ingestion.parser;

import com.zhoubyte.rag.ingestion.block.Block;
import com.zhoubyte.rag.ingestion.block.ParsedDocument;
import com.zhoubyte.rag.ingestion.util.MarkdownTables;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Excel（.xlsx）解析器（POI XSSF）：每个 sheet 整表转 Markdown 表格块，永不跨块切碎。
 *
 * <p>财务标准、参数配置这类"答案就在表里"的文档，整表入库是检索准确率的关键。</p>
 */
@Component
public class ExcelParser implements DocumentParser {

    private static final int MAX_ROWS = 800;
    private static final int MAX_COLUMNS = 40;

    private final DataFormatter formatter = new DataFormatter();

    @Override
    public boolean supports(String extension) {
        return extension.equals("xlsx") || extension.equals("xlsm");
    }

    @Override
    public ParsedDocument parse(byte[] data, String fileName) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
            List<Block> blocks = new ArrayList<>();
            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                XSSFSheet sheet = workbook.getSheetAt(s);
                String markdown = sheetToMarkdown(sheet);
                if (markdown != null) {
                    blocks.add(Block.table("### Sheet: " + sheet.getSheetName() + "\n\n" + markdown, null));
                }
            }
            String title = fileName.replaceAll("\\.[^.]+$", "");
            return new ParsedDocument(title, blocks);
        }
    }

    private String sheetToMarkdown(XSSFSheet sheet) {
        int lastRow = Math.min(sheet.getLastRowNum(), MAX_ROWS);
        Map<String, String> mergedValues = collectMergedValues(sheet, lastRow);
        List<String> headers = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();

        for (int r = 0; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (int c = 0; c < Math.min(row.getLastCellNum(), MAX_COLUMNS); c++) {
                cells.add(mergedValues.getOrDefault(r + "," + c, cellText(row, c)));
            }
            if (cells.stream().allMatch(String::isEmpty)) {
                continue;
            }
            if (headers.isEmpty()) {
                headers.addAll(cells);
            } else {
                rows.add(cells);
            }
        }
        if (headers.isEmpty()) {
            return null;
        }
        return MarkdownTables.toMarkdown(headers, rows);
    }

    private String cellText(Row row, int column) {
        return formatter.formatCellValue(row.getCell(column)).trim();
    }

    /**
     * 收集合并区域：POI 只在区域左上角存值，其余格子为空。这里把左上角的值填充到区域内
     * 每个坐标（"r,c" -> 值），保证纵向/横向合并拆散成 Markdown 单元格后每行仍自带完整语义。
     */
    private Map<String, String> collectMergedValues(XSSFSheet sheet, int lastRow) {
        Map<String, String> mergedValues = new HashMap<>();
        for (int i = 0; i < sheet.getNumMergedRegions(); i++) {
            CellRangeAddress region = sheet.getMergedRegion(i);
            Row topRow = sheet.getRow(region.getFirstRow());
            if (topRow == null) {
                continue;
            }
            String value = cellText(topRow, region.getFirstColumn());
            for (int r = Math.max(region.getFirstRow(), 0); r <= Math.min(region.getLastRow(), lastRow); r++) {
                for (int c = region.getFirstColumn(); c <= Math.min(region.getLastColumn(), MAX_COLUMNS - 1); c++) {
                    mergedValues.put(r + "," + c, value);
                }
            }
        }
        return mergedValues;
    }
}
