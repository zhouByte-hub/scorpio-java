package com.zhoubyte.filetransfer.controller;

import com.zhoubyte.filetransfer.model.ApiResponse;
import com.zhoubyte.filetransfer.model.InitUploadRequest;
import com.zhoubyte.filetransfer.model.InitUploadResponse;
import com.zhoubyte.filetransfer.model.UploadProgress;
import com.zhoubyte.filetransfer.service.ChunkUploadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 分片上传 / 断点续传接口。
 *
 * <p>四步流程（前端配合）：
 * <pre>
 * 1. POST /api/upload/init            建立任务，拿到 uploadId 和已传分片列表
 * 2. POST /api/upload/chunk           逐片上传（可并发、可重试）
 * 3. GET  /api/upload/progress/{id}   中断后查询进度，从断点继续
 * 4. POST /api/upload/merge/{id}      全部片到齐后合并
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/upload")
@RequiredArgsConstructor
public class UploadController {

    private final ChunkUploadService chunkUploadService;

    /**
     * 初始化上传任务。
     *
     * <p>前端传入文件指纹等元信息；服务端返回 uploadId 与"已上传分片列表"。
     * 若该文件曾完整上传过，直接返回 merged=true（秒传）。
     */
    @PostMapping("/init")
    public ApiResponse<InitUploadResponse> init(@RequestBody InitUploadRequest request) {
        try {
            return ApiResponse.ok(chunkUploadService.init(request));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (IOException e) {
            log.error("init 上传任务失败", e);
            return ApiResponse.fail("服务端 IO 异常: " + e.getMessage());
        }
    }

    /**
     * 上传单个分片。
     *
     * @param uploadId   任务 ID
     * @param chunkIndex 分片编号（0 起始）
     * @param chunkMd5   该分片的 MD5（可选，传了就做分片级校验）
     * @param file       分片二进制内容
     */
    @PostMapping("/chunk")
    public ApiResponse<Void> uploadChunk(@RequestParam String uploadId,
                                         @RequestParam int chunkIndex,
                                         @RequestParam(required = false) String chunkMd5,
                                         @RequestParam("file") MultipartFile file) {
        try {
            chunkUploadService.saveChunk(uploadId, chunkIndex, chunkMd5, file);
            return ApiResponse.ok("分片 " + chunkIndex + " 上传成功", null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (IOException e) {
            log.error("分片保存失败 uploadId={}, index={}", uploadId, chunkIndex, e);
            return ApiResponse.fail("服务端 IO 异常: " + e.getMessage());
        }
    }

    /** 查询上传进度（断点续传时前端据此决定从哪一片继续） */
    @GetMapping("/progress/{uploadId}")
    public ApiResponse<UploadProgress> progress(@PathVariable String uploadId) {
        try {
            return ApiResponse.ok(chunkUploadService.progress(uploadId));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (IOException e) {
            log.error("查询进度失败 uploadId={}", uploadId, e);
            return ApiResponse.fail("服务端 IO 异常: " + e.getMessage());
        }
    }

    /** 合并所有分片为完整文件，并做整体 MD5 校验 */
    @PostMapping("/merge/{uploadId}")
    public ApiResponse<String> merge(@PathVariable String uploadId) {
        try {
            String fileName = chunkUploadService.merge(uploadId);
            return ApiResponse.ok("合并成功", fileName);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (IOException e) {
            log.error("合并失败 uploadId={}", uploadId, e);
            return ApiResponse.fail("服务端 IO 异常: " + e.getMessage());
        }
    }
}
