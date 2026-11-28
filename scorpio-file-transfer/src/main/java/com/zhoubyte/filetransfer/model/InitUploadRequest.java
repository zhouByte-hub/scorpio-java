package com.zhoubyte.filetransfer.model;

/**
 * 初始化上传任务请求。
 *
 * <p>前端在选择文件后，先计算整个文件的 MD5（文件指纹），连同文件名、大小、
 * 总分片数一起提交，用于在服务端唯一标识一次上传任务。
 *
 * @param fileName    文件名
 * @param fileSize    文件总字节数
 * @param totalChunks 总分片数
 * @param chunkSize   每个分片的大小（最后一个分片可以小于该值）
 * @param fileMd5     整个文件的 MD5 指纹
 */
public record InitUploadRequest(
        String fileName,
        long fileSize,
        int totalChunks,
        long chunkSize,
        String fileMd5
) {
}
