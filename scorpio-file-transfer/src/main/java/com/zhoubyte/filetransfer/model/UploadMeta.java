package com.zhoubyte.filetransfer.model;

/**
 * 上传任务的元数据（持久化为任务目录下的 meta.json）。
 *
 * <p>断点续传时，服务端必须知道：文件叫什么、一共多少片、目标 MD5 是多少。
 * 这些信息在 init 阶段写入 meta.json，后续 merge 阶段据此合并和校验。
 *
 * @param fileName    文件名
 * @param fileSize    文件总字节数
 * @param totalChunks 总分片数
 * @param chunkSize   每个分片大小
 * @param fileMd5     整个文件的 MD5 指纹
 */
public record UploadMeta(
        String fileName,
        long fileSize,
        int totalChunks,
        long chunkSize,
        String fileMd5
) {
}
