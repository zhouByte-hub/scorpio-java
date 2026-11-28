package com.zhoubyte.filetransfer.model;

import java.util.List;

/**
 * 上传进度查询响应。
 *
 * @param uploadId       上传任务 ID
 * @param fileName       文件名
 * @param totalChunks    总分片数
 * @param uploadedChunks 已上传完成的分片编号（0 起始）
 */
public record UploadProgress(
        String uploadId,
        String fileName,
        int totalChunks,
        List<Integer> uploadedChunks
) {
}
