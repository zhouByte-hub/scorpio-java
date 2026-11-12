package com.zhoubyte.doclearning.excel.service;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.util.Units;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Excel（XSSF）学习示例：覆盖 .xlsx 文件从零创建到解析读取的完整闭环。
 *
 * <h2>为什么要学 POI 而不是别的库</h2>
 * <ul>
 *   <li>需要<b>精细控制样式/公式/图片/数据校验</b>时，POI 是唯一全覆盖的选择；
 *       EasyExcel（阿里）定位是"大数据量行列读写"，底层也是封装的 POI，但牺牲了样式等细节能力；</li>
 *   <li>理解了 POI 的对象模型，再上手 EasyExcel / Hutool ExcelUtil 等封装库会非常容易，
 *       因为它们只是 POI 的简化门面。</li>
 * </ul>
 *
 * <h2>核心概念（看懂代码前必须先理解）</h2>
 * <ul>
 *   <li><b>统一抽象</b>：POI 用统一的 Workbook 接口抽象 Excel 文件。
 *       XSSFWorkbook 是 .xlsx（OOXML）实现，HSSFWorkbook 是 .xls（老二进制格式）实现。
 *       .xlsx 是主流，日常推荐 XSSF；老格式只在对接遗留系统时用 HSSF。</li>
 *   <li><b>层级结构</b>：Workbook → Sheet → Row → Cell，行号列号都从 0 开始
 *       （但公式引用如 A1 是 1 基的，所以代码里常见 rowIndex+1 这种换算）。</li>
 *   <li><b>资源释放</b>：OOXML 本质是一个 zip 包（内部是若干 XML），
 *       XSSFWorkbook 构造/写出过程会产生临时解包文件，用完必须 close()，
 *       推荐始终用 try-with-resources。</li>
 *   <li><b>样式复用</b>：CellStyle/Font 是"工作簿级"对象，同一个 Workbook 内应先创建好再复用，
 *       不要每个单元格 new 一个 —— Excel 有样式数量上限（约 64000 个），
 *       超过后文件打不开，这是生产环境最常见的 POI 事故。</li>
 * </ul>
 *
 * <h2>怎么用（配套接口）</h2>
 * <ol>
 *   <li>调 {@code GET /demo/excel/create} 生成 demo-created.xlsx，
 *       用 Excel/WPS 打开对照本类代码逐段理解；</li>
 *   <li>把生成（或任意）xlsx 通过 {@code POST /demo/excel/read} 上传，
 *       观察公式被计算出结果、日期按显示格式输出的效果。</li>
 * </ol>
 */
@Service
public class ExcelDemoService {

    /**
     * 创建一个演示用 Excel，覆盖最常用的六大能力：
     * 表头样式、数据填充、公式、合并单元格、下拉列表、插入图片。
     *
     * <p>生成后建议用 Excel 打开，逐项核对：</p>
     * <ul>
     *   <li>表头是蓝底白字居中，数据行有细边框，金额列是 ￥ 货币格式；</li>
     *   <li>金额列与合计行点开单元格能看到公式（而非写死的数字）；</li>
     *   <li>状态列点击会出现下拉框，手动输入其他值会报错。</li>
     * </ul>
     *
     * @param output 输出流（由 Controller 层打开并负责关闭，本方法只负责写不负责关）
     * @throws Exception POI 操作或字体资源读取失败时抛出
     */
    public void createDemoWorkbook(OutputStream output) throws Exception {
        // new XSSFWorkbook() = 内存中的全新空工作簿；
        // 此时磁盘上还没有文件，直到下方 workbook.write(output) 才真正序列化落盘。
        // close() 放在 try-with-resources：清理 POI 写出时的临时解包文件
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {

            // ---------- 1. 准备样式（工作簿级，务必复用） ----------
            // 为什么先建样式再填数据：样式对象挂在工作簿上，单元格只是"引用"它；
            // 先建好所有样式，后面每个单元格 setCellStyle 引用同一个对象即可
            // 表头样式：加粗白字 + 蓝色背景 + 居中
            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            // 字体颜色只能用 IndexedColors 预定义的 64 色索引（Excel 老格式的兼容设计），
            // 想用任意 RGB 需要改用 XSSFColor
            headerFont.setColor(IndexedColors.WHITE.getIndex());
            headerFont.setFontHeightInPoints((short) 12);
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.ROYAL_BLUE.getIndex());
            // 背景色必须配合填充模式才生效 —— 这是 POI 新手最常踩的坑：
            // 只 setFillForegroundColor 不 setFillPattern，打开文件会发现没有背景色
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            // 数据行样式：四边细边框
            CellStyle dataStyle = workbook.createCellStyle();
            dataStyle.setBorderTop(BorderStyle.THIN);
            dataStyle.setBorderBottom(BorderStyle.THIN);
            dataStyle.setBorderLeft(BorderStyle.THIN);
            dataStyle.setBorderRight(BorderStyle.THIN);

            // 金额样式：在边框样式基础上"克隆后追加"数字格式，
            // 避免 dataStyle 被直接改动影响其他单元格（CellStyle 是共享引用！）
            // 数据格式用 Excel 内置格式串表达："￥#,##0.00" 表示千分位 + 两位小数 + ￥ 前缀
            CellStyle moneyStyle = workbook.createCellStyle();
            moneyStyle.cloneStyleFrom(dataStyle);
            moneyStyle.setDataFormat(workbook.createDataFormat().getFormat("￥#,##0.00"));

            // ---------- 2. 创建 Sheet 与表头 ----------
            Sheet sheet = workbook.createSheet("订单明细");
            String[] headers = {"订单号", "客户", "数量", "单价", "金额", "状态"};
            Row headerRow = sheet.createRow(0); // 第 0 行 = Excel 里看到的第 1 行
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
                // 列宽单位是 1/256 个字符宽度（Excel 历史遗留设计），
                // 14 * 256 = 14 个字符宽。Units 类在 poi-util 里，无需手动乘
                sheet.setColumnWidth(i, 14 * 256);
            }

            // ---------- 3. 填充数据行 + 公式 ----------
            // 公式写法与 Excel 内一致（如 C2*D2），POI 只负责把公式串写进文件，
            // 打开文件时由 Excel/WPS 负责计算显示；
            // 如果想在 Java 里直接拿到计算结果（不打开 Excel），
            // 需要用 FormulaEvaluator，见下方 readWorkbook 方法的演示。
            // Object[][] 而不是强类型：演示用，实际项目建议定义 DTO + 注解映射
            Object[][] data = {
                    {"SO-2026-001", "北京科技", 100, 25.5, "已付款"},
                    {"SO-2026-002", "上海贸易", 200, 12.8, "待付款"},
                    {"SO-2026-003", "广州制造", 150, 40.0, "已发货"},
            };
            int rowIndex = 1; // 数据从第 1 行开始（第 0 行是表头）
            for (Object[] rowData : data) {
                Row row = sheet.createRow(rowIndex);
                row.createCell(0).setCellValue((String) rowData[0]);
                row.createCell(1).setCellValue((String) rowData[1]);
                row.createCell(2).setCellValue((Integer) rowData[2]);
                row.createCell(3).setCellValue((Double) rowData[3]);
                // 金额列（第 4 列）用公式：数量 * 单价。
                // 公式里的行列引用是 1 基的：rowIndex=1 对应 Excel 的第 2 行，所以要 +1
                Cell amountCell = row.createCell(4);
                amountCell.setCellFormula("C" + (rowIndex + 1) + "*D" + (rowIndex + 1));
                amountCell.setCellStyle(moneyStyle);
                // 状态列（第 5 列）写入真实状态值，与后面下拉框的可选值一致
                row.createCell(5).setCellValue((String) rowData[4]);
                for (int c = 0; c < headers.length; c++) {
                    if (c != 4) { // 金额列已设置 moneyStyle，避免覆盖
                        row.getCell(c).setCellStyle(dataStyle);
                    }
                }
                rowIndex++;
            }

            // ---------- 4. 合并单元格 ----------
            // 在数据下面一行做合计：合并前 3 列居中显示"合计"。
            // CellRangeAddress 参数：firstRow, lastRow, firstCol, lastCol
            // （都含边界、都从 0 开始，与 Excel 界面上的"A1:C3"写法差 1）
            Row totalRow = sheet.createRow(rowIndex);
            Cell totalLabel = totalRow.createCell(0);
            totalLabel.setCellValue("合计");
            totalLabel.setCellStyle(headerStyle);
            sheet.addMergedRegion(new CellRangeAddress(rowIndex, rowIndex, 0, 2));
            // 合计公式：SUM 整个金额列的数据区间（E2 到最后一行数据）
            Cell totalAmount = totalRow.createCell(4);
            totalAmount.setCellFormula("SUM(E2:E" + rowIndex + ")");
            totalAmount.setCellStyle(moneyStyle);

            // ---------- 5. 下拉列表（数据校验） ----------
            // 数据校验是 Excel 的"输入限制"功能：限制状态列只能从列表里选。
            // 注意：显式列表所有选项拼接后最长 255 字符，
            // 更长的选项应写到隐藏 Sheet 里用名称引用（本演示选项少，直接写死）
            DataValidationHelper helper = sheet.getDataValidationHelper();
            DataValidationConstraint constraint =
                    helper.createExplicitListConstraint(new String[]{"已付款", "待付款", "已发货"});
            // 校验范围覆盖状态列的数据区（对应 Excel 的 F2:F4）。
            // 注意：这里用的是 CellRangeAddressList（不是 CellRangeAddress），
            // 构造参数同样是 firstRow/lastRow/firstCol/lastCol
            CellRangeAddressList range = new CellRangeAddressList(1, data.length, 5, 5);
            DataValidation validation = helper.createValidation(constraint, range);
            // 出错时的行为：setShowErrorBox(true) 阻止非法输入并弹窗提示；
            // 不设置的话 Excel 默认只弹"输入值非法"的通用提示
            validation.setShowErrorBox(true);
            validation.createErrorBox("输入无效", "请从下拉列表中选择状态");
            sheet.addValidationData(validation);

            // ---------- 6. 插入图片 ----------
            // POI 插图固定三步：Drawing（画布）→ ClientAnchor（锚定到哪个矩形区域）→ addPicture。
            // 为什么不直接"在某格插图"：OOXML 模型里图片是浮动在页面上的形状，
            // 只是通过 anchor 换算后"看起来"位于某些单元格内
            XSSFDrawing drawing = (XSSFDrawing) sheet.createDrawingPatriarch();
            // anchor 坐标单位是 EMU（English Metric Unit，1 厘米 = 360000 EMU，1 像素 ≈ 9525 EMU），
            // 前 4 个参数是相对第一个单元格的偏移，后 4 个参数是"起始列, 起始行, 结束列, 结束行"
            XSSFClientAnchor anchor = new XSSFClientAnchor(
                    0, 0, 0, 0,
                    0, rowIndex + 2, 2, rowIndex + 6); // 占据 A 到 B 列、合计下方 4 行的区域
            // 锚定类型决定图片跟随单元格的行为：
            // MOVE_AND_RESIZE = 随单元格移动并缩放（默认双击图片属性里可改）
            anchor.setAnchorType(XSSFClientAnchor.AnchorType.MOVE_AND_RESIZE);
            // 读取演示图片（来自 classpath 的 resources 目录）。
            // 实际项目里图片通常来自上传接口或对象存储（OSS），本质都是拿到 byte[]
            byte[] png;
            try (var in = getClass().getResourceAsStream("/demo-image.png")) {
                if (in == null) {
                    throw new IllegalStateException("classpath 下找不到 /demo-image.png");
                }
                png = in.readAllBytes();
            }
            // 图片字节数组先注册进工作簿媒体库得到索引（OOXML 把图片存在包内 media/ 目录），
            // 再由 createPicture 在画布上按 anchor 画出来。同一张图复用时不要重复 addPicture
            int pictureIdx = workbook.addPicture(png, Workbook.PICTURE_TYPE_PNG);
            drawing.createPicture(anchor, pictureIdx);

            // ---------- 7. 写出 ----------
            workbook.write(output);
            // try-with-resources 在这里自动调用 workbook.close()，
            // 清理 OOXML 序列化过程的临时解包文件，不关会泄漏临时目录
        }
    }

    /**
     * 读取一个 Excel 文件，把每个 Sheet 的内容解析成结构化数据。
     *
     * <p>读取比写入的坑多，本方法演示了三个最关键的问题：</p>
     * <ol>
     *   <li><b>单元格类型多样</b>（数字/字符串/公式/布尔/空）：
     *       手动方式是 getCellType() 逐类型分支处理；
     *       省心方式是统一用 {@link DataFormatter} 按"Excel 里显示的样子"转文本；</li>
     *   <li><b>公式单元格默认拿到的是公式串</b>而不是计算结果，
     *       需要传入 FormulaEvaluator 才能拿到算好的值；</li>
     *   <li><b>合并单元格</b>只有左上角单元格有值，其余位置是 null，必须判空兜底。</li>
     * </ol>
     *
     * @param bytes 上传的 Excel 文件内容（小文件直接读内存；大文件建议改用 InputStream 流式）
     * @return key 为 Sheet 名，value 为该 Sheet 逐行、逐列的文本表示
     * @throws Exception 文件不是合法的 xlsx（如上传了 xls）时抛出
     */
    public Map<String, List<List<String>>> readWorkbook(byte[] bytes) throws Exception {
        // 从字节数组构造工作簿 = 解析已有文件（内部解压 zip 并加载各 XML）。
        // 注意：XSSFWorkbook 只能读 .xlsx，读 .xls 要换 HSSFWorkbook；
        // 两种格式通吃可以用 WorkbookFactory.create(...) 按文件头自动选择
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {

            // FormulaEvaluator：负责在 Java 侧执行公式。
            // 为什么要它：文件里存的是公式串（"C2*D2"），不评估只能拿到字符串本身。
            // 注意它只支持 POI 实现了的函数，个别新函数会抛 NotImplementedException，
            // 生产代码要考虑降级策略（如返回公式原文）
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            // DataFormatter：读取场景最省心的工具 ——
            // 按"Excel 界面上显示的样子"把任意类型单元格转成字符串。
            // 例如日期单元格底层存的是数字 46023，直接 getNumericCellValue() 会拿到 46023，
            // 而 DataFormatter 能按单元格格式输出 "2026-01-01"
            DataFormatter formatter = new DataFormatter();

            // LinkedHashMap：保持 Sheet 的出现顺序，返回的 JSON 顺序与文件一致
            Map<String, List<List<String>>> result = new LinkedHashMap<>();
            for (Sheet sheet : workbook) { // Workbook 实现了 Iterable<Sheet>，可直接 for-each
                List<List<String>> rowsData = new ArrayList<>();
                // for-each 遍历的是"物理存在"的行；
                // 如果 Sheet 中间删过行，行对象可能整体缺失（不补 null），
                // 如果需要严格行号对齐，应改用 sheet.getRow(r) 按索引取并判空
                for (Row row : sheet) {
                    List<String> cellsData = new ArrayList<>();
                    // 按列号 0..lastCellNum-1 顺序取，而不是用 cellIterator()：
                    // 迭代器会跳过从未创建过的单元格，导致中间空格被挤掉、列错位
                    for (int c = 0; c < row.getLastCellNum(); c++) {
                        Cell cell = row.getCell(c);
                        if (cell == null) { // 从未写过的空单元格返回 null（合并单元格的从属格也是 null）
                            cellsData.add("");
                            continue;
                        }
                        String text;
                        if (cell.getCellType() == CellType.FORMULA) {
                            // 公式单元格：把 evaluator 传给 DataFormatter，
                            // 它会先评估公式、再按结果单元格的类型格式化输出
                            text = formatter.formatCellValue(cell, evaluator);
                        } else {
                            text = formatter.formatCellValue(cell);
                        }
                        cellsData.add(text);
                    }
                    rowsData.add(cellsData);
                }
                result.put(sheet.getSheetName(), rowsData);
            }
            return result;
        }
    }
}
