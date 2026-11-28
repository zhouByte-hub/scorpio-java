package com.zhoubyte.filetransfer.controller;

import com.zhoubyte.filetransfer.model.ApiResponse;
import com.zhoubyte.filetransfer.model.FileInfo;
import com.zhoubyte.filetransfer.service.FileDownloadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/**
 * 文件下载接口：分片下载与断点下载共用。
 *
 * <p>分片下载和断点下载在后端看来是同一件事 —— 处理 HTTP Range 请求，
 * 区别只在客户端策略：
 * <ul>
 *     <li>分片下载：客户端按固定块（如 1MB）主动切块请求</li>
 *     <li>断点下载：客户端从上次记录的字节偏移处继续请求（bytes=offset-）</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/download")
@RequiredArgsConstructor
public class DownloadController {

    private final FileDownloadService fileDownloadService;

    /** 列出服务端已存在的完整文件，供前端选择下载 */
    @GetMapping("/list")
    public ApiResponse<List<FileInfo>> list() {
        try {
            List<FileInfo> files = fileDownloadService.listFiles().stream()
                    .map(path -> {
                        try {
                            String name = path.getFileName().toString();
                            return new FileInfo(name, java.nio.file.Files.size(path), null);
                        } catch (IOException e) {
                            return new FileInfo(path.getFileName().toString(), 0, null);
                        }
                    })
                    .toList();
            return ApiResponse.ok(files);
        } catch (IOException e) {
            log.error("文件列表查询失败", e);
            return ApiResponse.fail("服务端 IO 异常: " + e.getMessage());
        }
    }

    /**
     * 下载文件（支持 Range 区间请求）。
     *
     * @param fileName 文件名
     * @param range    浏览器/前端自动携带的 Range 请求头，如 "bytes=1048576-"
     * @return 200 完整文件，或 206 区间内容，或 416 区间非法
     */
    @GetMapping("/{fileName}")
    public ResponseEntity<byte[]> download(@PathVariable String fileName,
                                           @RequestHeader(value = "Range", required = false) String range) {
        try {
            return fileDownloadService.download(fileName, range);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.notFound().build();
        } catch (IOException e) {
            log.error("下载失败 fileName={}", fileName, e);
            return ResponseEntity.internalServerError().build();
        }
    }
}
