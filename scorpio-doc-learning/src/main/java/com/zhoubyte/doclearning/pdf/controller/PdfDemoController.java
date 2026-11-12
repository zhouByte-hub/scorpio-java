package com.zhoubyte.doclearning.pdf.controller;

import com.zhoubyte.doclearning.common.OutputFiles;
import com.zhoubyte.doclearning.pdf.service.PdfDemoService;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * PDFBox 学习示例接口：PDF 模块的 7 个能力各对应一个接口。
 *
 * <h2>怎么用（启动后按顺序体验，先生成再体验其他能力）</h2>
 * <ol>
 *   <li><b>生成演示文件</b>：
 * <pre>{@code
 * curl -o demo-created.pdf http://localhost:8090/demo/pdf/create
 * }</pre>
 *       用阅读器打开，确认两页内容与中文正常显示（中文字体已嵌入）。</li>
 *   <li><b>文本提取</b>（支持页码范围，页码 1 基）：
 * <pre>{@code
 * curl -F "file=@demo-created.pdf" "http://localhost:8090/demo/pdf/extract-text?startPage=1&endPage=1"
 * }</pre></li>
 *   <li><b>页面渲染成 PNG 下载</b>（页码 page 为 0 基，注意与上一步不同）：
 * <pre>{@code
 * curl -o page1.png -F "file=@demo-created.pdf" "http://localhost:8090/demo/pdf/render?page=0&dpi=150"
 * }</pre></li>
 *   <li><b>合并</b>（演示：上传文件复制两份合并后下载）：
 * <pre>{@code
 * curl -o demo-merged.pdf -F "file=@demo-created.pdf" http://localhost:8090/demo/pdf/merge
 * }</pre></li>
 *   <li><b>拆分</b>（按页拆成单页文件，落盘到 target/output 后返回文件名列表）：
 * <pre>{@code
 * curl -F "file=@demo-created.pdf" http://localhost:8090/demo/pdf/split
 * }</pre></li>
 *   <li><b>加密</b>（默认禁止打印与复制文本，密码可用参数覆盖）：
 * <pre>{@code
 * curl -o demo-encrypted.pdf -F "file=@demo-created.pdf" http://localhost:8090/demo/pdf/encrypt
 * }</pre>
 *       用阅读器打开体验：能打开（userPassword 为 user123）但无法打印/复制。</li>
 *   <li><b>解密提取</b>（对上一步加密的文件用密码打开并提取文本）：
 * <pre>{@code
 * curl -F "file=@demo-encrypted.pdf" -F "password=user123" http://localhost:8090/demo/pdf/encrypted-text
 * }</pre></li>
 * </ol>
 *
 * <p>所有 POST 接口的 form-data 文件参数名固定为 {@code file}。
 * 涉及"落盘下载"的接口都复用私有方法 {@link #download}，
 * 三个 Office Controller 的写法与此一致。</p>
 */
@RestController
@RequestMapping("/demo/pdf")
public class PdfDemoController {

    private final PdfDemoService pdfDemoService;

    public PdfDemoController(PdfDemoService pdfDemoService) {
        this.pdfDemoService = pdfDemoService;
    }

    /** 生成两页演示 PDF（含嵌入中文字体），落盘后作为附件下载。 */
    @GetMapping("/create")
    public ResponseEntity<Resource> create() throws Exception {
        Path target = OutputFiles.resolve("demo-created.pdf");
        try (var output = Files.newOutputStream(target)) {
            pdfDemoService.createDemoPdf(output);
        }
        return download(target, "demo-created.pdf", MediaType.APPLICATION_PDF);
    }

    /**
     * 上传 PDF，提取文本（支持页码范围，均为 1 基、endPage 含边界）。
     * <p>返回结构示例：{@code {"text": "PDFBox Learning Demo - Page 1\n...\n"}}</p>
     */
    @PostMapping("/extract-text")
    public Map<String, Object> extractText(@RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "startPage", required = false) Integer startPage,
                                           @RequestParam(value = "endPage", required = false) Integer endPage) throws Exception {
        String text = pdfDemoService.extractText(file.getBytes(), startPage, endPage);
        return Map.of("text", text);
    }

    /**
     * 上传 PDF，把指定页渲染为 PNG 下载。
     * @param page 页码（0 基，与文本提取接口的 1 基不同）
     * @param dpi  渲染分辨率，默认 150（屏幕预览与清晰度的平衡点）
     */
    @PostMapping("/render")
    public ResponseEntity<Resource> render(@RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "page", defaultValue = "0") int page,
                                           @RequestParam(value = "dpi", defaultValue = "150") float dpi) throws Exception {
        BufferedImage image = pdfDemoService.renderPageToImage(file.getBytes(), page, dpi);
        // 文件名带页号（转成 1 基），方便与 PDF 页对应
        Path target = OutputFiles.resolve("demo-rendered-page-" + (page + 1) + ".png");
        try (var output = Files.newOutputStream(target)) {
            pdfDemoService.writePng(image, output);
        }
        return download(target, target.getFileName().toString(), MediaType.IMAGE_PNG);
    }

    /** 上传 PDF，合并（演示：复制两份合并）后下载。 */
    @PostMapping("/merge")
    public ResponseEntity<Resource> merge(@RequestParam("file") MultipartFile file) throws Exception {
        Path target = OutputFiles.resolve("demo-merged.pdf");
        try (var output = Files.newOutputStream(target)) {
            pdfDemoService.mergePdf(file.getBytes(), output);
        }
        return download(target, "demo-merged.pdf", MediaType.APPLICATION_PDF);
    }

    /**
     * 上传 PDF，按页拆分。
     * <p>拆分结果先落盘到 target/output（因为拆分产物是多个文件，无法直接作为单个下载响应），
     * 再把文件路径列表以 JSON 返回，方便到磁盘上查看。</p>
     */
    @PostMapping("/split")
    public Map<String, Object> split(@RequestParam("file") MultipartFile file) throws Exception {
        List<byte[]> pages = pdfDemoService.splitPdf(file.getBytes());
        List<String> fileNames = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            Path target = OutputFiles.resolve("demo-split-page-" + (i + 1) + ".pdf");
            Files.write(target, pages.get(i));
            fileNames.add(target.toString());
        }
        return Map.of("pages", fileNames);
    }

    /**
     * 上传 PDF，加密后下载（默认密码 owner123/user123，禁止打印与复制文本）。
     * <p>体验方式：用阅读器打开，输入 user123 能打开但无法打印/复制；
     * 用 owner123 打开则可以修改权限。</p>
     */
    @PostMapping("/encrypt")
    public ResponseEntity<Resource> encrypt(@RequestParam("file") MultipartFile file,
                                            @RequestParam(value = "ownerPassword", defaultValue = "owner123") String ownerPassword,
                                            @RequestParam(value = "userPassword", defaultValue = "user123") String userPassword) throws Exception {
        byte[] encrypted = pdfDemoService.encryptPdf(file.getBytes(), ownerPassword, userPassword);
        Path target = OutputFiles.resolve("demo-encrypted.pdf");
        Files.write(target, encrypted);
        return download(target, "demo-encrypted.pdf", MediaType.APPLICATION_PDF);
    }

    /** 上传加密 PDF，用密码打开并提取文本（密码错误会抛 InvalidPasswordException）。 */
    @PostMapping("/encrypted-text")
    public Map<String, Object> encryptedText(@RequestParam("file") MultipartFile file,
                                             @RequestParam(value = "password", defaultValue = "user123") String password) throws Exception {
        String text = pdfDemoService.extractTextFromEncrypted(file.getBytes(), password);
        return Map.of("text", text);
    }

    /**
     * 公共下载响应封装：把本地文件包装成附件下载响应。
     * <p>提取成私有方法的原因：本 Controller 有 4 个下载类接口，
     * 差异只在文件名和 MIME 类型，统一收口避免复制粘贴。</p>
     */
    private ResponseEntity<Resource> download(Path target, String fileName, MediaType type) throws Exception {
        Resource resource = new UrlResource(target.toUri());
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fileName)
                .body(resource);
    }
}
