package com.zhoubyte.filetransfer.model;

import java.util.List;

/**
 * 初始化上传任务响应。
 *
 * <p>断点续传的关键：服务端返回"已经上传完成的分片编号列表"，
 * 前端只补传缺失的分片即可，无需从零开始。
 *
 * @param uploadId       上传任务 ID（由文件指纹决定，同一文件续传时 ID 不变）
 * @param uploadedChunks 已上传完成的分片编号（0 起始）
 * @param merged         该文件此前是否已经合并完成（秒传判断依据）
 */
public record InitUploadResponse(
        String uploadId,
        List<Integer> uploadedChunks,
        boolean merged
) {
}
