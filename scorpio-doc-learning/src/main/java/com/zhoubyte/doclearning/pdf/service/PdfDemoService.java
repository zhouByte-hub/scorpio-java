package com.zhoubyte.doclearning.pdf.service;

import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.multipdf.Splitter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PDFBox 学习示例：PDF 创建、文本提取、页面渲染、合并拆分、加解密的完整闭环。
 *
 * <h2>为什么选 PDFBox</h2>
 * <ul>
 *   <li>Apache 2.0 协议，商业闭源项目可免费使用；
 *       对比 iText：功能更强但 AGPL 协议要求开源，商业授权价格不菲；</li>
 *   <li>纯 Java 实现，无本地库依赖，跨平台部署无额外负担。</li>
 *   <li>如果需求只是"HTML 模板转 PDF"，也可以考虑 openhtmltopdf / wkhtmltopdf，
 *       PDFBox 的定位是"精确控制 PDF 底层结构"，两者不冲突。</li>
 * </ul>
 *
 * <h2>核心概念（看懂代码前必须先理解）</h2>
 * <ul>
 *   <li><b>PDDocument</b> 对应一个 PDF 文件。PDF 内部是"对象树"：
 *       Document → Page → Content Stream（+ 资源：字体、图片等）。</li>
 *   <li><b>内容流（Content Stream）</b>是类 PostScript 的绘图指令序列：
 *       beginText → 设置字体/坐标 → showText → endText。
 *       <b>坐标原点在页面左下角，y 轴向上</b> —— 与 Office 系的左上角原点、y 轴向下相反，
 *       这是写 PDF 排版代码最容易搞反的点。</li>
 *   <li><b>字体是 PDF 最大坑</b>：PDType1Font 只内置 14 种西文字体（Helvetica 等），
 *       直接写中文会抛 IllegalArgumentException（glyph not found）。
 *       写中文必须嵌入 TTF/OTF 字体（PDType0Font.load），且字体文件本身要含中文字形。</li>
 *   <li><b>版本差异</b>：2.x 用 {@code PDDocument.load()} 加载；3.x 改成 {@code Loader.loadPDF()}，
 *       且 3.x 新增了 {@code saveAsBytes()}。本模块用 2.0.31（2.x 末代稳定版），
 *       迁移 3.x 时所有 load/save 相关代码都要改。</li>
 *   <li><b>PDDocument 实现了 Closeable</b>：内部会创建临时文件、持有文件句柄，
 *       必须用 try-with-resources 关闭。</li>
 * </ul>
 *
 * <h2>怎么用（配套接口）</h2>
 * <ol>
 *   <li>调 {@code GET /demo/pdf/create} 生成 demo-created.pdf（含中文嵌入字体）；</li>
 *   <li>把生成的 PDF 依次上传到 extract-text / render / merge / split / encrypt
 *       接口，体验 PDFBox 的各项能力（完整 curl 见 PdfDemoController 类注释）。</li>
 * </ol>
 */
@Service
public class PdfDemoService {

    /**
     * macOS 常见的可用中文字体候选路径，用于演示"嵌入 TTF 写中文"。
     * <p>
     * 为什么做成候选列表：不同 macOS 版本预装的字体不同（有的没有 Arial Unicode），
     * 逐个尝试直到找到第一个存在的文件，是跨机器兼容的常见做法。
     * Linux/Windows 服务器需要补充各自的中文字体路径（如 Windows 的 simsun.ttc）。
     * </p>
     */
    private static final List<String> CJK_FONT_CANDIDATES = List.of(
            // 优先单文件 TTF：加载最简单，覆盖中文，且没有 TTC 集合字体的关闭时序问题
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            // 备选 TTC 集合字体（一个文件里打包多个字体）
            "/System/Library/Fonts/STHeiti Light.ttc",
            "/System/Library/Fonts/Hiragino Sans GB.ttc"
    );

    /**
     * 创建演示 PDF：两页 A4 内容，包含英文（内置字体）+ 中文（嵌入系统字体）。
     *
     * <p>本方法演示 PDF 创建的三大要点：</p>
     * <ol>
     *   <li>内置字体 vs 嵌入字体的选择；</li>
     *   <li>内容流的坐标操作（原点在左下角）；</li>
     *   <li>TTC 集合字体的特殊加载方式与关闭时序。</li>
     * </ol>
     *
     * @param output 输出流（由 Controller 层打开并负责关闭）
     * @throws Exception 字体加载或写出失败时抛出
     */
    public void createDemoPdf(OutputStream output) throws Exception {
        // 关键时序说明：TTC 集合字体的句柄要"活到" document.save() 之后才能关 ——
        // PDType0Font 的子集嵌入是延迟到 save 时才真正读取字形表的，
        // 提前关闭会导致 save 抛 IOException。
        // 所以这里不能用 try-with-resources 包住 ttc，改用 finally 统一关闭
        org.apache.fontbox.ttf.TrueTypeCollection ttc = null;
        try (PDDocument document = new PDDocument()) {
            // ---------- 第 1 页 ----------
            // PDRectangle 内置 A4/Letter 等纸张常量；也可以 new PDRectangle(w, h) 自定义（单位：点）
            PDPage page1 = new PDPage(PDRectangle.A4);
            document.addPage(page1); // 页面必须先 addPage 挂到文档上

            // 中文字体：必须嵌入 TTF（PDType0Font = CID 字体 + 子集嵌入，
            // 只嵌入文档里实际用到的字形，控制文件体积）。
            // 单文件 TTF 直接 load；.ttc 集合需要 TrueTypeCollection 展开（见分支内处理）
            PDFont cjk = null;
            for (String path : CJK_FONT_CANDIDATES) {
                File fontFile = new File(path);
                if (!fontFile.exists()) {
                    continue; // 该机器上没有这个字体，尝试下一个候选
                }
                if (path.endsWith(".ttc")) {
                    try {
                        var collection = new org.apache.fontbox.ttf.TrueTypeCollection(fontFile);
                        var holder = new org.apache.fontbox.ttf.TrueTypeFont[1];
                        // fontbox 2.x 没有按索引取字体的 API，
                        // 用 processAllFonts 遍历集合、回调里取第一个字体（数组做可变闭包）
                        collection.processAllFonts(ttf -> {
                            if (holder[0] == null) {
                                holder[0] = ttf;
                            }
                        });
                        if (holder[0] == null) {
                            collection.close();
                            continue;
                        }
                        // 保存集合引用到外层，延迟到 finally（save 之后）再关闭
                        ttc = collection;
                        // 第三个参数 embedSubset=true：子集嵌入，只打包用到的字形
                        cjk = PDType0Font.load(document, holder[0], true);
                        break;
                    } catch (Exception ignored) {
                        // 该 TTC 加载失败（损坏/无中文字形等），尝试下一个候选
                    }
                } else {
                    // 普通 .ttf：load(document, File) 内部会持有文件句柄，
                    // 句柄的生命周期归 PDDocument 管，随 document 关闭而释放
                    cjk = PDType0Font.load(document, fontFile);
                    break;
                }
            }

            // ContentStream 构造即"开始向该页写入"；
            // 默认是覆盖模式（清空页面已有内容），传 appendContent=true 才是追加。
            // 每个页面通常一个 ContentStream，写完即关闭
            try (PDPageContentStream cs = new PDPageContentStream(document, page1)) {
                // 内置 14 字体之一：无需嵌入文件，任何阅读器都能显示，
                // 但只支持西文（写中文直接抛异常，所以中文必须走上面的 cjk）
                PDFont latin = PDType1Font.HELVETICA;

                // 写文本固定套路：beginText → setFont → newLineAtOffset(x, y) → showText → endText。
                // newLineAtOffset 是相对原点（页面左下角）移动到 (x, y)，y 向上为正：
                // A4 高约 842 点，所以 y=780 已经接近页面顶部
                cs.beginText();
                cs.setFont(latin, 18);
                cs.newLineAtOffset(50, 780);
                cs.showText("PDFBox Learning Demo - Page 1");
                cs.endText();

                cs.beginText();
                cs.setFont(latin, 12);
                cs.newLineAtOffset(50, 750);
                cs.showText("Created by Apache PDFBox 2.0.x (PDPageContentStream).");
                cs.endText();

                // 找到中文字体才写中文；找不到时降级为英文提示（保证接口在任意机器可用）
                if (cjk != null) {
                    cs.beginText();
                    cs.setFont(cjk, 14);
                    cs.newLineAtOffset(50, 700);
                    // 注意：showText 不做换行/裁剪，长文本要自己按宽度拆行
                    cs.showText("第一页：这是嵌入字体渲染的中文文本。");
                    cs.endText();
                } else {
                    cs.beginText();
                    cs.setFont(latin, 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText("(CJK font not found on this machine, Chinese demo skipped)");
                    cs.endText();
                }
            }

            // ---------- 第 2 页（供后续拆分/合并演示用） ----------
            PDPage page2 = new PDPage(PDRectangle.A4);
            document.addPage(page2);
            try (PDPageContentStream cs = new PDPageContentStream(document, page2)) {
                cs.beginText();
                cs.setFont(PDType1Font.HELVETICA, 18);
                cs.newLineAtOffset(50, 780);
                cs.showText("PDFBox Learning Demo - Page 2");
                cs.endText();
            }

            // save 触发真正的序列化：此时才执行字体子集嵌入、写 xref 表等
            document.save(output); // 传 OutputStream；save(File) 则直接落盘
        } finally {
            // 必须在 document.save() 之后关闭 TTC（原因见方法开头的时序说明）
            if (ttc != null) {
                ttc.close();
            }
        }
    }

    /**
     * 文本提取：PDFTextStripper 是 PDFBox 的文本抽取引擎。
     *
     * <p>关键点：</p>
     * <ul>
     *   <li><b>setSortByPosition(true)</b>：PDF 内部文字是按"绘制指令顺序"存储的，
     *       不一定等于人的阅读顺序（例如某些生成器先画所有行再画所有列），
     *       开启位置排序可修正大多数乱序场景，代价是稍慢；</li>
     *   <li><b>扫描版 PDF</b>（整页是一张图片）没有文本层，提取结果是空的，
     *       需要 OCR（如 Tesseract），PDFBox 不负责 OCR；</li>
     *   <li><b>页码是 1 基的</b>（与渲染接口的 0 基不同，容易混），
     *       setStartPage/setEndPage 支持范围提取。</li>
     * </ul>
     *
     * @param bytes     PDF 文件内容
     * @param startPage 起始页（1 基），null 表示从第 1 页开始
     * @param endPage   结束页（1 基，含），null 表示到最后
     * @return 提取出的纯文本（页与页之间有换行分隔）
     */
    public String extractText(byte[] bytes, Integer startPage, Integer endPage) throws Exception {
        // 2.x 的加载入口：PDDocument.load；3.x 换成 Loader.loadPDF
        try (PDDocument document = PDDocument.load(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            if (startPage != null) {
                stripper.setStartPage(startPage); // 页码从 1 开始
            }
            if (endPage != null) {
                stripper.setEndPage(endPage);
            }
            return stripper.getText(document);
        }
    }

    /**
     * 页面渲染：把指定页渲染成位图（PNG 的前置步骤）。
     *
     * <p>PDFRenderer 是纯 Java 渲染器（无本地依赖），支持嵌入字体的绘制。
     * DPI 参数决定输出像素数：A4 在 72 DPI 下约 595x842 px，
     * 150 DPI 约 1240x1754 px。常用取值：96（屏幕预览）/ 150（默认均衡）/ 300（打印）。
     * DPI 越高越清晰，但内存与耗时近似按面积增长，大文档慎用高 DPI。</p>
     *
     * @param bytes     PDF 文件内容
     * @param pageIndex 页码（<b>0 基</b>，注意与文本提取的 1 基不同）
     * @param dpi       渲染分辨率
     * @return 渲染出的图片对象（由 Controller 写出为 PNG）
     */
    public BufferedImage renderPageToImage(byte[] bytes, int pageIndex, float dpi) throws Exception {
        try (PDDocument document = PDDocument.load(bytes)) {
            PDFRenderer renderer = new PDFRenderer(document);
            // renderImageWithDPI 每次调用渲染一页；页码从 0 开始
            return renderer.renderImageWithDPI(pageIndex, dpi);
        }
    }

    /** 把 BufferedImage 编码为 PNG 写出（ImageIO 是 JDK 自带的图片编解码门面）。 */
    public void writePng(BufferedImage image, OutputStream output) throws Exception {
        ImageIO.write(image, "png", output);
    }

    /**
     * 合并多个 PDF：PDFMergerUtility 是官方提供的合并工具。
     * <p>本方法演示"同一份文档复制两份再合并"，实际场景传入多个不同文件的流即可
     * （addSource 可调用任意次，按调用顺序拼接）。</p>
     *
     * @param bytes  PDF 文件内容
     * @param output 合并结果输出流
     */
    public void mergePdf(byte[] bytes, OutputStream output) throws Exception {
        PDFMergerUtility merger = new PDFMergerUtility();
        merger.addSource(new ByteArrayInputStream(bytes));
        merger.addSource(new ByteArrayInputStream(bytes)); // 复制一份演示
        merger.setDestinationStream(output);
        // MemoryUsageSetting 控制合并过程的内存策略：
        // setupMainMemoryOnly() 全内存（快，适合小文件）；
        // setupTempFileOnly() 走临时文件（省内存，适合大文件合并）
        merger.mergeDocuments(org.apache.pdfbox.io.MemoryUsageSetting.setupMainMemoryOnly());
    }

    /**
     * 拆分 PDF：Splitter 默认"每页拆成一个独立文档"，
     * 可用 setSplitAtPages(n) 改为"每 N 页一个文档"。
     *
     * <p>注意：拆出来的每个 PDDocument 都是持有独立资源的对象，
     * 必须逐个关闭（本方法在循环里用 try-with-resources 立即关闭），
     * 不能只关闭源文档。</p>
     *
     * @param bytes PDF 文件内容
     * @return 每个拆分结果的字节数组，顺序与原页码一致
     */
    public List<byte[]> splitPdf(byte[] bytes) throws Exception {
        List<byte[]> result = new ArrayList<>();
        try (PDDocument document = PDDocument.load(bytes)) {
            Splitter splitter = new Splitter();
            List<PDDocument> pages = splitter.split(document);
            for (PDDocument page : pages) {
                try (page) {
                    // 2.x 没有 saveAsBytes()（3.x 才有），
                    // 先 save 到内存流再取出字节数组
                    var buffer = new java.io.ByteArrayOutputStream();
                    page.save(buffer);
                    result.add(buffer.toByteArray());
                }
            }
        }
        return result;
    }

    /**
     * 加密 PDF：StandardProtectionPolicy 设置所有者密码/用户密码与权限位。
     *
     * <p>三个密码/权限概念必须区分：</p>
     * <ul>
     *   <li><b>ownerPassword</b>：拥有者密码，拥有全部权限（可改密码、改权限位）；</li>
     *   <li><b>userPassword</b>：用户密码，打开文档用的密码。
     *       可以为空 —— 效果是"任何人都能打开，但受权限位限制"（如禁止打印）；</li>
     *   <li><b>AccessPermission</b>：权限位（打印/复制文本/修改/注释等），
     *       权限位依赖加密才生效，只设权限不加密的 PDF 没有约束力。</li>
     * </ul>
     *
     * @param bytes         PDF 文件内容
     * @param ownerPassword 拥有者密码
     * @param userPassword  打开密码（可为空串）
     * @return 加密后的 PDF 字节
     */
    public byte[] encryptPdf(byte[] bytes, String ownerPassword, String userPassword) throws Exception {
        try (PDDocument document = PDDocument.load(bytes)) {
            AccessPermission ap = new AccessPermission();
            ap.setCanPrint(false);          // 禁止打印
            ap.setCanExtractContent(false); // 禁止复制文本
            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy(ownerPassword, userPassword, ap);
            // 密钥长度：128 位 AES 兼容性最好；
            // 256 位更安全但要求 PDF 1.7+，老阅读器可能打不开
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            // 2.x 没有 saveAsBytes()，save 到内存流再取出
            var buffer = new java.io.ByteArrayOutputStream();
            document.save(buffer);
            return buffer.toByteArray();
        }
    }

    /**
     * 打开加密 PDF：带密码加载即可正常解析/提取文本。
     * <p>传 userPassword 或 ownerPassword 都能打开；
     * 密码错误会抛 InvalidPasswordException，生产代码要捕获并转为业务提示。</p>
     *
     * @param bytes    加密的 PDF 文件内容
     * @param password 解密密码
     * @return 提取出的纯文本
     */
    public String extractTextFromEncrypted(byte[] bytes, String password) throws Exception {
        // load 的重载：第二参传密码即可解密打开，后续 API 用法与普通 PDF 完全一致
        try (PDDocument document = PDDocument.load(bytes, password)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(document);
        }
    }
}
