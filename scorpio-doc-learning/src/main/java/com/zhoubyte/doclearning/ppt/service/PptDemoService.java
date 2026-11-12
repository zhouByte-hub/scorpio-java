package com.zhoubyte.doclearning.ppt.service;

import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.springframework.stereotype.Service;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PPT（XSLF）学习示例：创建 .pptx 演示文稿并逐页提取文本。
 *
 * <h2>什么时候用 XSLF</h2>
 * <ul>
 *   <li>程序化生成周报/数据看板式的 PPT（占位符模板填充、批量截图贴页）；</li>
 *   <li>批量提取 PPT 文本做内容审核或全文检索（检索场景同样可考虑 Tika）。</li>
 *   <li>老格式 .ppt（HSLF）除非对接遗留系统，否则不建议使用。</li>
 * </ul>
 *
 * <h2>核心概念（看懂代码前必须先理解）</h2>
 * <ul>
 *   <li><b>XMLSlideShow</b> 对应 .pptx（OOXML 的 presentationml 格式）。</li>
 *   <li><b>层级结构</b>：SlideShow → Slide（页）→ Shape（形状，文本框/图片/表格都是形状）。
 *       文本在 TextBox / 占位符（placeholder）里，再往下是 Paragraph → Run，
 *       与 Word 的段落/文本片段概念一致，理解了 Word 模型这里就是温习。</li>
 *   <li><b>坐标单位是"点"（point，1/72 英寸）</b>，与 Excel 的字符宽、Word 的 twip 都不同。
 *       页面默认 10x7.5 英寸（4:3），新版 PowerPoint 常为 13.33x7.5 英寸（16:9），
 *       可用 setPageSize 自定义（本演示用 960x540 点 = 16:9）。</li>
 *   <li><b>统一绘图抽象</b>：POI 的 org.apache.poi.sl 包对 XSLF 和 HSLF 做了统一抽象，
 *       所以 TextParagraph.TextAlign 等枚举是两种格式通用的。</li>
 * </ul>
 *
 * <h2>怎么用（配套接口）</h2>
 * <ol>
 *   <li>调 {@code GET /demo/ppt/create} 生成 demo-created.pptx，
 *       用 PowerPoint/WPS 打开对照本类代码理解；</li>
 *   <li>把生成的 pptx 通过 {@code POST /demo/ppt/read} 上传，
 *       观察逐页文本提取结果。</li>
 * </ol>
 */
@Service
public class PptDemoService {

    /**
     * 创建演示 PPT：标题页、项目符号列表页、图片页。
     *
     * <p>与 Word/Excel 最大的体感差异：PPT 新建的空白页上"什么都没有"，
     * 不像 Word 有文档流，所有内容都是要手动定位的形状（Shape）——
     * 这正是 PPT"自由排版"的本质。</p>
     *
     * @param output 输出流（由 Controller 层打开并负责关闭）
     * @throws Exception POI 操作或图片资源读取失败时抛出
     */
    public void createDemoPresentation(OutputStream output) throws Exception {
        // new XMLSlideShow() = 内存中的空演示文稿
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            // 设置 16:9 页面尺寸（单位：点）。不设置的话是 4:3 老比例，
            // 现代投影/屏幕基本都是 16:9，生成前应显式设置
            ppt.setPageSize(new Dimension(960, 540));

            // ---------- 1. 标题页 ----------
            XSLFSlide slide1 = ppt.createSlide();
            // 新建的空白页没有任何形状，文本框需要手动创建并定位
            XSLFTextBox title = slide1.createTextBox();
            // setAnchor 指定形状占据的矩形区域：x, y, width, height（单位：点，原点在页面左上角）
            title.setAnchor(new Rectangle(60, 180, 840, 80));
            // setText 会写入第一段并自动创建一个 Run
            title.setText("POI XSLF 学习示例");
            // 注意：对齐/行距等段落属性要设置在 TextParagraph 上，
            // XSLFTextShape（TextBox 的父类）本身不提供这些方法
            title.getTextParagraphs().get(0).setTextAlign(TextParagraph.TextAlign.CENTER);
            // 字号/颜色等字符属性则在 Run 上精确控制
            title.getTextParagraphs().get(0).getTextRuns().get(0).setFontSize(40d);
            title.getTextParagraphs().get(0).getTextRuns().get(0).setFontColor(
                    new java.awt.Color(0x1F, 0x4E, 0x79));

            // ---------- 2. 项目符号列表页 ----------
            XSLFSlide slide2 = ppt.createSlide();
            XSLFTextBox bullets = slide2.createTextBox();
            bullets.setAnchor(new Rectangle(80, 60, 800, 400));
            // 一个 TextBox 可包含多个 Paragraph，每个 Paragraph 可包含多个 Run；
            // setText 只写第一段，后续段落用 addNewTextParagraph() 追加
            bullets.setText("POI 核心概念一：SlideShow 是整个文档");
            var p2 = bullets.addNewTextParagraph();
            // 第二段起没有 setText 便捷方法，必须通过 addNewTextRun() 拿 Run 再写文字
            p2.addNewTextRun().setText("POI 核心概念二：Slide 是单页");
            p2.setBullet(true); // 打开项目符号（默认段前还有符号样式，可 setBulletFontSize 调整）
            p2.setLeftMargin(20d); // 左缩进，让符号与文字之间留出间距
            var p3 = bullets.addNewTextParagraph();
            p3.addNewTextRun().setText("POI 核心概念三：Shape 是页面元素");
            p3.setBullet(true);
            p3.setLeftMargin(20d);

            // ---------- 3. 图片页 ----------
            XSLFSlide slide3 = ppt.createSlide();
            byte[] png;
            try (var in = getClass().getResourceAsStream("/demo-image.png")) {
                if (in == null) {
                    throw new IllegalStateException("classpath 下找不到 /demo-image.png");
                }
                png = in.readAllBytes();
            }
            // 插图两步（与 Excel 的"三步"对比少一步，因为 createPicture 内部建好了画布）：
            // 1) 图片先注册进 SlideShow 的媒体库（去重：同一字节内容不会重复存储）得到 PictureData；
            // 2) 再往指定页面上贴成 PictureShape
            XSLFPictureData pictureData = ppt.addPicture(png, PictureData.PictureType.PNG);
            XSLFPictureShape picture = slide3.createPicture(pictureData);
            // createPicture 后默认按图片原始像素尺寸放置，
            // 通常要手动 setAnchor 指定位置和大小（单位：点）
            picture.setAnchor(new Rectangle(180, 120, 600, 200));

            // ---------- 4. 写出 ----------
            ppt.write(output);
            // try-with-resources 自动 close()
        }
    }

    /**
     * 读取 PPT：逐页提取所有形状里的文本。
     *
     * <p>关键点：{@code getShapes()} 返回页面上所有形状
     * （文本框、图片、表格、占位符、组合形状等），
     * 只有 TextShape 类型的形状才有文本，必须用 instanceof 过滤，
     * 直接对图片形状调 getText() 会返回 null 或抛异常。</p>
     *
     * @param bytes 上传的 pptx 文件内容
     * @return 第一行是页面尺寸，之后按页分组输出文本（非文本形状输出占位说明）
     * @throws Exception 文件不是合法 pptx 时抛出
     */
    public List<String> readPresentation(byte[] bytes) throws Exception {
        List<String> result = new ArrayList<>();
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            result.add("页面尺寸: " + ppt.getPageSize().width + " x " + ppt.getPageSize().height + " pt");
            List<XSLFSlide> slides = ppt.getSlides();
            for (int i = 0; i < slides.size(); i++) {
                result.add("--- 第 " + (i + 1) + " 页 ---");
                for (var shape : slides.get(i).getShapes()) {
                    if (shape instanceof org.apache.poi.xslf.usermodel.XSLFTextShape textShape) {
                        // getText() 汇总该形状内所有段落的文本（跨段落用换行拼接）
                        String text = textShape.getText();
                        if (text != null && !text.isBlank()) {
                            result.add(text);
                        }
                    } else {
                        // 图片/表格等非文本形状：演示中仅打印形状名，
                        // 实际项目可按需读取图片字节或表格数据
                        result.add("[非文本形状] " + shape.getShapeName());
                    }
                }
            }
        }
        return result;
    }
}
