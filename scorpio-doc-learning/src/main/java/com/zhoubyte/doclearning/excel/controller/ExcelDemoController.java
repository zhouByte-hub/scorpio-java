package com.zhoubyte.doclearning.excel.controller;

import com.zhoubyte.doclearning.common.OutputFiles;
import com.zhoubyte.doclearning.excel.service.ExcelDemoService;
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
import java.util.Map;

/**
 * Excel 学习示例接口：触发 {@link ExcelDemoService} 中的两个演示方法。
 *
 * <h2>怎么用（启动后按顺序执行）</h2>
 * <ol>
 *   <li><b>生成演示文件</b>（浏览器直接访问即可下载，或用 curl）：
 * <pre>{@code
 * curl -o demo-created.xlsx http://localhost:8090/demo/excel/create
 * }</pre>
 *       用 Excel/WPS 打开下载的文件，对照 Service 源码逐段理解
 *       样式、公式、合并单元格、下拉框、图片分别长什么样。</li>
 *   <li><b>解析上传文件</b>（把上一步生成的文件传回去，观察解析结果）：
 * <pre>{@code
 * curl -F "file=@demo-created.xlsx" http://localhost:8090/demo/excel/read
 * }</pre>
 *       form-data 参数名固定为 {@code file}；返回 JSON 中
 *       {@code sheets."订单明细"[0]} 是表头行，公式单元格已替换为计算结果
 *       （如金额列是 2550 而不是 "C2*D2"）。</li>
 * </ol>
 *
 * <h2>为什么"先落盘再下载"而不是直接把 workbook 写进响应流</h2>
 * <p>
 * 落盘一份到 target/output 后用 {@link UrlResource} 包装，有两个好处：
 * 一是接口调用完文件还在，方便对照源码查看；二是 {@code UrlResource} 支持
 * Spring 的 Range 请求和流式传输（不把整个文件读进内存再响应）。
 * 生产环境的"生成并下载"接口如果不需要留存文件，可以直接把 response 的
 * OutputStream 传给 Service，省一次磁盘 IO。
 * </p>
 */
@RestController
@RequestMapping("/demo/excel")
public class ExcelDemoController {

    private final ExcelDemoService excelDemoService;

    public ExcelDemoController(ExcelDemoService excelDemoService) {
        this.excelDemoService = excelDemoService;
    }

    /**
     * 生成一个包含样式/公式/合并单元格/下拉框/图片的演示 Excel。
     *
     * <p>处理流程：Service 把工作簿写进本地文件流 → 落盘到 target/output/demo-created.xlsx
     * → 再把该文件包装成 Resource 作为附件下载响应。</p>
     *
     * @return xlsx 文件流（Content-Type 为 OOXML spreadsheet MIME 类型）
     */
    @GetMapping("/create")
    public ResponseEntity<Resource> create() throws Exception {
        Path target = OutputFiles.resolve("demo-created.xlsx");
        try (var output = Files.newOutputStream(target)) {
            excelDemoService.createDemoWorkbook(output);
        }
        // UrlResource：把本地文件路径包装成 Spring 的 Resource 抽象，
        // 响应时按流读取，不会一次性把文件加载进内存
        Resource resource = new UrlResource(target.toUri());
        // Content-Type 必须是 .xlsx 的标准 MIME 类型，
        // 否则浏览器可能当成普通二进制流而无法识别为 Excel
        // Content-Disposition: attachment 让浏览器弹"下载"而不是尝试内嵌打开
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=demo-created.xlsx")
                .body(resource);
    }

    /**
     * 上传 Excel 并解析其内容（含公式计算结果），以 JSON 返回。
     *
     * <p>返回结构示例：</p>
     * <pre>{@code
     * {
     *   "fileName": "demo-created.xlsx",
     *   "sheets": {
     *     "订单明细": [
     *       ["订单号", "客户", "数量", "单价", "金额", "状态"],
     *       ["SO-2026-001", "北京科技", "100", "25.5", "￥2,550.00", "已付款"],
     *       ...
     *     ]
     *   }
     * }
     * }</pre>
     *
     * @param file form-data 中的上传文件，参数名必须是 file
     * @return 文件名 + 各 Sheet 的逐行解析结果
     */
    @PostMapping("/read")
    public Map<String, Object> read(@RequestParam("file") MultipartFile file) throws Exception {
        // getBytes() 一次性读入内存，演示场景够用；
        // 生产环境处理大文件应改用 file.getInputStream() 流式传给 POI，
        // 并考虑 EasyExcel 等 SAX 方案避免 OOM
        var parsed = excelDemoService.readWorkbook(file.getBytes());
        return Map.of(
                "fileName", file.getOriginalFilename() == null ? "" : file.getOriginalFilename(),
                "sheets", parsed
        );
    }
}
