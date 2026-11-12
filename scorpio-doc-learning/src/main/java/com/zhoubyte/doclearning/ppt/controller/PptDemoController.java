package com.zhoubyte.doclearning.ppt.controller;

import com.zhoubyte.doclearning.common.OutputFiles;
import com.zhoubyte.doclearning.ppt.service.PptDemoService;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * PPT 学习示例接口：触发 {@link PptDemoService} 中的两个演示方法。
 *
 * <h2>怎么用（启动后按顺序执行）</h2>
 * <ol>
 *   <li><b>生成演示文件</b>：
 * <pre>{@code
 * curl -o demo-created.pptx http://localhost:8090/demo/ppt/create
 * }</pre>
 *       用 PowerPoint/WPS 打开，对照 Service 源码核对标题页、
 *       项目符号列表页、图片页的排版效果。</li>
 *   <li><b>解析上传文件</b>（可传上一步生成的文件或任意 pptx）：
 * <pre>{@code
 * curl -F "file=@demo-created.pptx" http://localhost:8090/demo/ppt/read
 * }</pre>
 *       form-data 参数名固定为 {@code file}；返回 JSON 的 {@code content}
 *       是逐页的文本提取结果。</li>
 * </ol>
 *
 * <p>接口写法与 Excel/Word 模块一致，MIME 类型为
 * {@code application/vnd.openxmlformats-officedocument.presentationml.presentation}。</p>
 */
@RestController
@RequestMapping("/demo/ppt")
public class PptDemoController {

    private final PptDemoService pptDemoService;

    public PptDemoController(PptDemoService pptDemoService) {
        this.pptDemoService = pptDemoService;
    }

    /** 生成包含标题页/列表页/图片页的演示 pptx，落盘后作为附件下载。 */
    @GetMapping("/create")
    public ResponseEntity<Resource> create() throws Exception {
        Path target = OutputFiles.resolve("demo-created.pptx");
        try (var output = Files.newOutputStream(target)) {
            pptDemoService.createDemoPresentation(output);
        }
        Resource resource = new UrlResource(target.toUri());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=demo-created.pptx")
                .body(resource);
    }

    /**
     * 上传 pptx 并逐页提取文本。
     * <p>返回结构示例：{@code {"fileName": "x.pptx", "content": ["页面尺寸: 960 x 540 pt", "--- 第 1 页 ---", ...]}}</p>
     */
    @PostMapping("/read")
    public Map<String, Object> read(@RequestParam("file") MultipartFile file) throws Exception {
        List<String> content = pptDemoService.readPresentation(file.getBytes());
        return Map.of(
                "fileName", file.getOriginalFilename() == null ? "" : file.getOriginalFilename(),
                "content", content
        );
    }
}
