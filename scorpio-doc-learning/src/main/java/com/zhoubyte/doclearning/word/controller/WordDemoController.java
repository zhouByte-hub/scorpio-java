package com.zhoubyte.doclearning.word.controller;

import com.zhoubyte.doclearning.common.OutputFiles;
import com.zhoubyte.doclearning.word.service.WordDemoService;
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
 * Word 学习示例接口：触发 {@link WordDemoService} 中的两个演示方法。
 *
 * <h2>怎么用（启动后按顺序执行）</h2>
 * <ol>
 *   <li><b>生成演示文件</b>：
 * <pre>{@code
 * curl -o demo-created.docx http://localhost:8090/demo/word/create
 * }</pre>
 *       用 Word/WPS 打开，对照 Service 源码核对标题样式、
 *       一段内多种格式混排、表格、图片、页眉。</li>
 *   <li><b>解析上传文件</b>（可传上一步生成的文件或任意 docx）：
 * <pre>{@code
 * curl -F "file=@demo-created.docx" http://localhost:8090/demo/word/read
 * }</pre>
 *       form-data 参数名固定为 {@code file}；返回 JSON 的 {@code elements}
 *       是按文档实际顺序混排的段落/表格行/页眉文本列表。</li>
 * </ol>
 *
 * <p>接口写法与 ExcelDemoController 一致（落盘 → UrlResource 流式下载），
 * 差异只在 MIME 类型：.docx 对应
 * {@code application/vnd.openxmlformats-officedocument.wordprocessingml.document}。
 * 常见 Office 格式 MIME 对照可查 POI 官方文档或 IANA 注册表。</p>
 */
@RestController
@RequestMapping("/demo/word")
public class WordDemoController {

    private final WordDemoService wordDemoService;

    public WordDemoController(WordDemoService wordDemoService) {
        this.wordDemoService = wordDemoService;
    }

    /** 生成包含标题/富文本/表格/图片/页眉的演示 docx，落盘后作为附件下载。 */
    @GetMapping("/create")
    public ResponseEntity<Resource> create() throws Exception {
        Path target = OutputFiles.resolve("demo-created.docx");
        try (var output = Files.newOutputStream(target)) {
            wordDemoService.createDemoDocument(output);
        }
        Resource resource = new UrlResource(target.toUri());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=demo-created.docx")
                .body(resource);
    }

    /**
     * 上传 docx 并按文档顺序解析段落/表格/页眉。
     * <p>返回结构示例：{@code {"fileName": "x.docx", "elements": ["[段落] 标题", "[表格行] 姓名 | 部门 | 职位", ...]}}</p>
     */
    @PostMapping("/read")
    public Map<String, Object> read(@RequestParam("file") MultipartFile file) throws Exception {
        List<String> lines = wordDemoService.readDocument(file.getBytes());
        return Map.of(
                "fileName", file.getOriginalFilename() == null ? "" : file.getOriginalFilename(),
                "elements", lines
        );
    }
}
