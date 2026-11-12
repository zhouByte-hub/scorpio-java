package com.zhoubyte.doclearning;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 文档处理学习模块启动类。
 *
 * <h2>为什么要有这个模块</h2>
 * <p>
 * Java 生态里操作文档没有一套"通吃所有格式"的标准库，实际项目中通常按格式选库：
 * <ul>
 *   <li><b>Apache POI（poi-ooxml）</b>：操作 Office 2007+ 的 .xlsx / .docx / .pptx。
 *       选择它的理由：Apache 2.0 协议可免费商用、社区最活跃、能覆盖读写/样式/公式/图片等绝大多数场景；
 *       缺点是 API 偏底层，需要自己理解 OOXML 的对象模型。</li>
 *   <li><b>Apache PDFBox</b>：操作 PDF（创建、文本提取、渲染图片、合并拆分、加解密）。
 *       选择它的理由：同样是 Apache 2.0 协议（对比 iText 的 AGPL 对商业闭源项目不友好）、
 *       纯 Java 实现无本地依赖；缺点是底层 API 直接，写内容要自己处理坐标系和字体嵌入。</li>
 * </ul>
 * 本模块把这两个库最常用的能力封装成可一键触发的 REST 接口，
 * 每个接口都对应源码中的一段带注释的示例，边调接口边对照源码学习。
 *
 * <h2>模块结构（建议学习顺序）</h2>
 * <ol>
 *   <li>{@code excel}    ：Excel 读写 —— 最常用，从 Workbook→Sheet→Row→Cell 层级入手；</li>
 *   <li>{@code word}     ：Word 读写 —— 重点理解 Paragraph/Run 的富文本模型；</li>
 *   <li>{@code ppt}      ：PPT 读写 —— Slide/Shape 模型，与 Word 概念可互相印证；</li>
 *   <li>{@code pdf}      ：PDF 处理 —— 重点理解内容流坐标系与字体嵌入两大坑；</li>
 *   <li>{@code common}   ：各模块共用的输出目录工具 {@link com.zhoubyte.doclearning.common.OutputFiles}。</li>
 * </ol>
 *
 * <h2>怎么运行</h2>
 * <ol>
 *   <li>启动：{@code mvn spring-boot:run}（端口 8090，见 application.yml）；</li>
 *   <li>访问任一 Controller 的 {@code GET /demo/xxx/create} 生成演示文件并自动下载；</li>
 *   <li>把下载的文件通过 {@code POST /demo/xxx/read} 等接口上传，观察解析结果。</li>
 * </ol>
 */
@SpringBootApplication
public class DocLearningApplication {

    public static void main(String[] args) {
        SpringApplication.run(DocLearningApplication.class, args);
    }
}
