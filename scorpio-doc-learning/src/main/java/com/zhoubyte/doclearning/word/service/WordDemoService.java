package com.zhoubyte.doclearning.word.service;

import org.apache.poi.util.Units;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.UnderlinePatterns;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Word（XWPF）学习示例：覆盖 .docx 文档的富文本创建与结构化解析。
 *
 * <h2>什么时候用 XWPF</h2>
 * <ul>
 *   <li>生成合同/报告/工单等结构化 Word 文档（模板填充、动态表格）；</li>
 *   <li>解析上传的 .docx 提取正文内容（如文档入库、全文检索预处理）。
 *       全文检索场景也可以考虑 Apache Tika（底层就是 POI，屏蔽了格式差异）。</li>
 * </ul>
 *
 * <h2>核心概念（看懂代码前必须先理解）</h2>
 * <ul>
 *   <li><b>XWPFDocument</b> 对应一个 .docx 文件（OOXML 的 wordprocessingml 格式）。</li>
 *   <li><b>内容层级</b>：Document → 段落（Paragraph）/ 表格（Table），段落内是 Run（文本片段）。</li>
 *   <li><b>Run 是 Word 里最小的格式单元</b>：同一加粗、同一字体的一串文字是一个 Run。
 *       所以"一段话内部分加粗"必须拆成多个 Run 分别设置格式 ——
 *       这是 Word 模型与 HTML 的最大差异（HTML 可以在任意位置插 span）。</li>
 *   <li><b>样式引用</b>：标题级别、编号、目录等高级样式定义在文档的 styles.xml 里，
 *       POI 通过 {@code setStyle("Heading1")} 引用已有样式，
 *       但 POI 新建的空文档只预置了极少量样式，复杂样式建议用"模板 + 替换"方式实现。</li>
 * </ul>
 *
 * <h2>怎么用（配套接口）</h2>
 * <ol>
 *   <li>调 {@code GET /demo/word/create} 生成 demo-created.docx，
 *       用 Word/WPS 打开对照本类代码逐段理解；</li>
 *   <li>把生成的 docx 通过 {@code POST /demo/word/read} 上传，
 *       观察段落/表格/页眉按文档实际顺序输出的效果。</li>
 * </ol>
 */
@Service
public class WordDemoService {

    /**
     * 创建演示 Word 文档：居中大标题、富文本段落（一段内多种格式）、
     * 内置样式标题（Heading 1）、三列表格、居中图片、右对齐页眉。
     *
     * <p>生成后用 Word 打开重点核对：</p>
     * <ul>
     *   <li>第二段一句话里同时有加粗/斜体/删除线/下划线 —— 理解多 Run 模型的效果；</li>
     *   <li>"第一章"标题在 Word 的导航窗格里能被识别为一级标题（内置样式生效）；</li>
     *   <li>页眉右下角有固定文字。</li>
     * </ul>
     *
     * @param output 输出流（由 Controller 层打开并负责关闭）
     * @throws Exception POI 操作或图片资源读取失败时抛出
     */
    public void createDemoDocument(OutputStream output) throws Exception {
        // new XWPFDocument() = 内存中的空文档，write(output) 时才序列化为 .docx
        try (XWPFDocument document = new XWPFDocument()) {

            // ---------- 1. 居中大标题 ----------
            // POI 新建的文档 body 是空的，createParagraph 按调用顺序依次往后追加段落
            XWPFParagraph title = document.createParagraph();
            title.setAlignment(ParagraphAlignment.CENTER); // 对齐是段落级属性，不是 Run 的
            XWPFRun titleRun = title.createRun(); // 段落内文字必须通过 Run 写入
            titleRun.setText("POI XWPF 文档学习示例");
            titleRun.setBold(true);
            titleRun.setFontSize(22);
            titleRun.setFontFamily("微软雅黑"); // 依赖打开文档的机器上有该字体，否则回退默认字体
            titleRun.setColor("1F4E79"); // 颜色是 RRGGBB 十六进制串，不带 # 前缀

            // ---------- 2. 富文本段落：同一段内不同格式的多个 Run ----------
            // 这是 Run 模型的典型应用：连续调用 rich.createRun() 会在段内顺序追加文本片段，
            // 每个 Run 可独立设置格式，最终在 Word 里显示为"一句话内格式混排"
            XWPFParagraph rich = document.createParagraph();
            rich.setFirstLineIndent(480); // 首行缩进，单位 twip（1/20 磅），480 twip ≈ 2 个字符
            rich.createRun().setText("这一段演示同段落内的多种格式：");
            XWPFRun bold = rich.createRun();
            bold.setText("加粗文本");
            bold.setBold(true);
            XWPFRun italic = rich.createRun();
            italic.setText("、斜体文本");
            italic.setItalic(true);
            XWPFRun strike = rich.createRun();
            strike.setText("、删除线文本");
            strike.setStrikeThrough(true);
            XWPFRun underlined = rich.createRun();
            underlined.setText("、下划线文本");
            underlined.setUnderline(UnderlinePatterns.SINGLE);

            // ---------- 3. 内置样式标题（Heading 1） ----------
            // styleId 是否生效取决于文档 styles.xml 中是否注册了该样式：
            // POI 新建文档会预置少量常用样式，Word 打开后能看到大纲级别、
            // 导航窗格也能识别；WPS 对预置样式的识别偶有差异，重要文档要实测
            XWPFParagraph heading = document.createParagraph();
            heading.setStyle("Heading1");
            heading.createRun().setText("第一章 表格示例");

            // ---------- 4. 表格 ----------
            // createTable(rows, cols) 先建好固定行列数的框架，再逐格填充；
            // 动态行数的场景可以 createTable(1, cols) 建表头，再 addRow() 追加
            XWPFTable table = document.createTable(3, 3);
            // 表格宽度：XWPFTable 没有直接设宽的 API，要操作底层 CTTblWidth ——
            // 这是 OOXML 的 XML 映射对象（CT 前缀 = Content Type），POI 高层 API 覆盖不到的地方都靠它。
            // 单位 dxa（ twentieths of a point，1/20 磅），5000 dxa ≈ 8.8 cm；
            // 也可以用 STTblWidth.PCT 类型按百分比设置
            CTTblWidth width = table.getCTTbl().addNewTblPr().addNewTblW();
            width.setType(STTblWidth.DXA);
            width.setW(BigInteger.valueOf(5000));

            String[][] data = {
                    {"姓名", "部门", "职位"},
                    {"张三", "研发部", "Java 工程师"},
                    {"李四", "产品部", "产品经理"},
            };
            for (int r = 0; r < data.length; r++) {
                XWPFTableRow row = table.getRow(r);
                for (int c = 0; c < data[r].length; c++) {
                    XWPFTableCell cell = row.getCell(c);
                    // 关键点：表格单元格内也是"段落"，新建表格时每格已自带一个空段落，
                    // cell.getText() 拿不到新写入的内容，必须操作 cell 内部的 Paragraph/Run。
                    // 这里在已有空段落上 createRun 写入，避免多出空行
                    cell.getParagraphs().get(0).createRun().setText(data[r][c]);
                    if (r == 0) { // 表头行加粗
                        cell.getParagraphs().get(0).getRuns().get(0).setBold(true);
                    }
                }
            }

            // ---------- 5. 插入图片 ----------
            // Word 插图与 Excel 不同：图片直接挂在某个 Run 上（成为段落内容的一部分，
            // 随文字排版流动），而不是像 Excel 那样浮动在页面上
            XWPFParagraph picPara = document.createParagraph();
            picPara.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun picRun = picPara.createRun();
            byte[] png;
            try (var in = getClass().getResourceAsStream("/demo-image.png")) {
                if (in == null) {
                    throw new IllegalStateException("classpath 下找不到 /demo-image.png");
                }
                png = in.readAllBytes();
            }
            // addPicture(图片类型, 字节流, 文件名, 宽, 高)：宽高单位是 EMU（1 厘米 = 360000 EMU），
            // 用 Units.EMU_PER_CENTIMETER 换算出 12cm x 4cm（原图 240x80 px 会被拉伸到该尺寸）。
            // 必须传流而不是字节数组，所以再包一层 ByteArrayInputStream
            try (var in = new java.io.ByteArrayInputStream(png)) {
                picRun.addPicture(in, XWPFDocument.PICTURE_TYPE_PNG, "demo.png",
                        Units.EMU_PER_CENTIMETER * 12, Units.EMU_PER_CENTIMETER * 4);
            }

            // ---------- 6. 页眉 ----------
            // 页眉页脚按"节"（Section）组织：DEFAULT = 所有页，
            // FIRST = 仅首页，EVEN = 偶数页（需文档开启奇偶页不同才生效）
            XWPFHeader header = document.createHeader(
                    org.apache.poi.wp.usermodel.HeaderFooterType.DEFAULT);
            XWPFParagraph headerPara = header.createParagraph();
            headerPara.setAlignment(ParagraphAlignment.RIGHT);
            headerPara.createRun().setText("scorpio-doc-learning 内部文档");

            document.write(output);
            // try-with-resources 自动 close()，清理临时文件
        }
    }

    /**
     * 读取 Word 文档：按文档实际顺序遍历段落与表格，输出扁平化的文本行列表。
     *
     * <p>关键点：{@code document.getParagraphs()} 与 {@code getTables()} 是
     * <b>两个独立的列表</b>，只能分别拿到"所有段落"和"所有表格"，
     * 如果要按文档里的先后顺序混排输出（本方法的需求），
     * 必须改用 {@code getBodyElements()} 判断每个元素的类型。</p>
     *
     * @param bytes 上传的 docx 文件内容
     * @return 形如 "[段落] xxx"、"[表格行] a | b | c"、"[页眉] xxx" 的文本行
     * @throws Exception 文件不是合法 docx 时抛出
     */
    public List<String> readDocument(byte[] bytes) throws Exception {
        List<String> lines = new ArrayList<>();
        try (XWPFDocument document = new XWPFDocument(new java.io.ByteArrayInputStream(bytes))) {
            for (var element : document.getBodyElements()) {
                switch (element.getElementType()) {
                    case PARAGRAPH -> {
                        XWPFParagraph p = (XWPFParagraph) element;
                        // getText() 会自动拼接段落内所有 Run 的文本，
                        // 无需自己遍历 getRuns()（写入时拆成多个 Run，读取时重新合并）
                        lines.add("[段落] " + p.getText());
                    }
                    case TABLE -> {
                        XWPFTable t = (XWPFTable) element;
                        for (XWPFTableRow row : t.getRows()) {
                            // 单元格的 getText() 直接返回格内所有段落的拼接文本，
                            // 读取时比写入时省事（写入必须操作内部 Paragraph）
                            lines.add("[表格行] " + String.join(" | ",
                                    row.getTableCells().stream().map(XWPFTableCell::getText).toList()));
                        }
                    }
                    default -> lines.add("[其他] " + element.getElementType());
                }
            }
            // 页眉页脚不在 body 元素里，要单独遍历；一个文档可能有多个页眉（首页/偶数页等）
            document.getHeaderList().forEach(h ->
                    h.getParagraphs().forEach(p -> lines.add("[页眉] " + p.getText())));
//            document.getFooterList()
        }
        return lines;
    }
}
