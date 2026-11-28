package com.zhoubyte.filetransfer.service;

import tools.jackson.databind.ObjectMapper;
import com.zhoubyte.filetransfer.model.InitUploadRequest;
import com.zhoubyte.filetransfer.model.InitUploadResponse;
import com.zhoubyte.filetransfer.model.UploadMeta;
import com.zhoubyte.filetransfer.model.UploadProgress;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 分片上传 + 断点续传核心服务。
 *
 * <p>整体思路：
 * <ol>
 *     <li><b>init</b>：前端算出整个文件的 MD5 指纹，服务端用
 *         md5(fileMd5 + fileName + fileSize) 生成 uploadId。
 *         uploadId 是确定性的 —— 同一个文件无论传多少次、隔多少天，
 *         得到的都是同一个 ID，这是断点续传的基石。</li>
 *     <li><b>saveChunk</b>：每个分片保存为 chunks/{uploadId}/{index}.part</li>
 *     <li><b>progress</b>：扫描任务目录下已有的 .part 文件，得到"已传分片列表"，
 *         前端据此跳过已传分片（断点续传）</li>
 *     <li><b>merge</b>：所有分片到齐后按序拼接成完整文件，并对合并结果做
 *         整体 MD5 校验，保证传输过程中没有任何分片损坏或丢失</li>
 * </ol>
 *
 * <p>目录结构：
 * <pre>
 * {base-dir}/
 * ├── chunks/{uploadId}/
 * │   ├── meta.json          任务元数据
 * │   ├── 0.part  1.part ... 分片文件
 * └── files/
 *     ├── xxx.pdf            合并后的完整文件
 *     └── xxx.pdf.md5        合并成功后记录的指纹（用于"秒传"判断）
 * </pre>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChunkUploadService {

    /** uploadId 只允许 32 位小写十六进制（MD5），从根源上杜绝路径穿越攻击 */
    private static final Pattern UPLOAD_ID_PATTERN = Pattern.compile("^[a-f0-9]{32}$");

    /** 合并结果的 MD5 校验失败时使用的错误提示 */
    private static final String MD5_MISMATCH_MSG = "合并后的文件 MD5 与原始指纹不一致，文件可能已损坏";

    private final ObjectMapper objectMapper;

    @Value("${file-transfer.base-dir}")
    private String baseDir;

    /** 每个任务的合并锁：防止两个请求同时对同一个任务执行合并 */
    private final Map<String, Object> mergeLocks = new ConcurrentHashMap<>();

    /* ---------- 目录访问 ---------- */

    private Path chunksRoot() {
        return Path.of(baseDir, "chunks");
    }

    private Path taskDir(String uploadId) {
        return chunksRoot().resolve(uploadId);
    }

    private Path filesDir() {
        return Path.of(baseDir, "files");
    }

    private Path mergedFile(String fileName) {
        return filesDir().resolve(fileName);
    }

    /** 合并成功后写入的指纹旁路文件（内容即文件 MD5），用于秒传判断 */
    private Path mergedMd5Marker(String fileName) {
        return filesDir().resolve(fileName + ".md5");
    }

    /* ---------- 1. 初始化上传任务 ---------- */

    /**
     * 初始化（或恢复）一个上传任务。
     *
     * <p>如果该文件之前已经合并完成，直接返回 merged=true（即"秒传"：
     * 前端无需再传任何分片）；否则返回当前已上传的分片列表，
     * 前端只补传缺失的部分。
     */
    public InitUploadResponse init(InitUploadRequest request) throws IOException {
        validateInitRequest(request);

        // 上传任务 ID 由"文件指纹 + 文件名 + 大小"决定，天然支持续传
        String uploadId = DigestUtils
                .md5DigestAsHex((request.fileMd5() + "|" + request.fileName() + "|" + request.fileSize()).getBytes(StandardCharsets.UTF_8));

        // 已经合并成功过 → 秒传
        if (isAlreadyMerged(request.fileName(), request.fileMd5())) {
            return new InitUploadResponse(uploadId, List.of(), true);
        }

        Path dir = taskDir(uploadId);
        Files.createDirectories(dir);

        // 写入（或覆盖）meta.json，merge 阶段要靠它来合并和校验
        UploadMeta meta = new UploadMeta(request.fileName(), request.fileSize(),
                request.totalChunks(), request.chunkSize(), request.fileMd5());
        Path metaFile = dir.resolve("meta.json");
        Files.writeString(metaFile, objectMapper.writeValueAsString(meta), StandardCharsets.UTF_8);

        // 扫描已存在的分片 —— 断点续传的关键一步
        List<Integer> uploaded = listUploadedChunks(dir);
        log.debug("init 上传任务 uploadId={}, 已上传分片数={}/{}", uploadId, uploaded.size(), request.totalChunks());
        return new InitUploadResponse(uploadId, uploaded, false);
    }

    /* ---------- 2. 保存单个分片 ---------- */

    /**
     * 保存一个分片到任务目录，并（可选）校验分片 MD5。
     *
     * @param uploadId   上传任务 ID
     * @param chunkIndex 分片编号（0 起始）
     * @param chunkMd5   前端计算的分片 MD5（为空则跳过校验）
     * @param chunk      分片二进制内容
     */
    public void saveChunk(String uploadId, int chunkIndex, String chunkMd5, MultipartFile chunk)
            throws IOException {
        requireValidUploadId(uploadId);
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("分片编号不合法: " + chunkIndex);
        }
        Path dir = taskDir(uploadId);
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("上传任务不存在或已被清理，请重新 init: " + uploadId);
        }

        Path target = dir.resolve(chunkIndex + ".part");
        // MultipartFile#transferTo 直接把临时文件移动/写入目标位置，避免中间拷贝
        chunk.transferTo(target.toAbsolutePath());

        // 分片级 MD5 校验：发现网络传输出错立刻报错，而不是等到最后合并才发现
        if (chunkMd5 != null && !chunkMd5.isBlank()) {
            String actual = DigestUtils.md5DigestAsHex(Files.newInputStream(target));
            if (!actual.equalsIgnoreCase(chunkMd5)) {
                Files.deleteIfExists(target);
                throw new IllegalStateException("分片 " + chunkIndex + " MD5 校验失败，请重传该分片");
            }
        }
        log.debug("分片保存成功 uploadId={}, index={}, size={}", uploadId, chunkIndex, chunk.getSize());
    }

    /* ---------- 3. 查询上传进度 ---------- */

    /** 查询某个上传任务的进度（已上传分片列表），供断点续传恢复用 */
    public UploadProgress progress(String uploadId) throws IOException {
        requireValidUploadId(uploadId);
        Path dir = taskDir(uploadId);
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("上传任务不存在: " + uploadId);
        }
        Path metaFile = dir.resolve("meta.json");
        if (!Files.exists(metaFile)) {
            throw new IllegalStateException("任务元数据缺失: " + uploadId);
        }
        UploadMeta meta = objectMapper.readValue(Files.readString(metaFile, StandardCharsets.UTF_8), UploadMeta.class);
        return new UploadProgress(uploadId, meta.fileName(), meta.totalChunks(), listUploadedChunks(dir));
    }

    /* ---------- 4. 合并分片 ---------- */

    /**
     * 合并所有分片为完整文件。
     *
     * <p>使用 FileChannel 按分片编号顺序追加写入；
     * 合并完成后整体做 MD5 校验，通过后清理分片目录。
     */
    public String merge(String uploadId) throws IOException {
        requireValidUploadId(uploadId);
        Object lock = mergeLocks.computeIfAbsent(uploadId, k -> new Object());
        try {
            synchronized (lock) {
                return doMerge(uploadId);
            }
        } finally {
            mergeLocks.remove(uploadId);
        }
    }

    private String doMerge(String uploadId) throws IOException {
        Path dir = taskDir(uploadId);
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("上传任务不存在: " + uploadId);
        }
        Path metaFile = dir.resolve("meta.json");
        if (!Files.exists(metaFile)) {
            throw new IllegalStateException("任务元数据缺失: " + uploadId);
        }
        UploadMeta meta = objectMapper.readValue(Files.readString(metaFile, StandardCharsets.UTF_8), UploadMeta.class);

        Path target = mergedFile(meta.fileName());
        Files.createDirectories(filesDir());

        // 合并前先确认分片齐全：0 .. totalChunks-1 一片都不能少
        List<Integer> uploaded = listUploadedChunks(dir);
        if (uploaded.size() != meta.totalChunks()) {
            throw new IllegalStateException("分片不完整，已上传 " + uploaded.size() + "/" + meta.totalChunks()
                    + "，无法合并");
        }

        // 按序拼接：FileChannel 通道间直接搬运字节（零拷贝），把每个分片追加写入目标文件
        try (FileChannel out = FileChannel.open(target, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            for (int i = 0; i < meta.totalChunks(); i++) {
                Path part = dir.resolve(i + ".part");
                try (FileChannel in = FileChannel.open(part, StandardOpenOption.READ)) {
                    long size = in.size();
                    long position = 0;
                    // transferTo 可能一次搬不完，循环直到该分片全部写入
                    while (position < size) {
                        position += in.transferTo(position, size - position, out);
                    }
                }
            }
        }

        // 整体 MD5 校验：逐分片校验 + 最终校验，双重保险
        String actualMd5 = DigestUtils.md5DigestAsHex(Files.newInputStream(target));
        if (!actualMd5.equalsIgnoreCase(meta.fileMd5())) {
            Files.deleteIfExists(target);
            throw new IllegalStateException(MD5_MISMATCH_MSG);
        }

        // 记录指纹旁路文件（用于秒传），然后清理分片目录
        Files.writeString(mergedMd5Marker(meta.fileName()), meta.fileMd5(), StandardCharsets.UTF_8);
        deleteRecursively(dir);
        log.info("合并完成 fileName={}, size={}, md5={}", meta.fileName(), meta.fileSize(), actualMd5);
        return meta.fileName();
    }

    /* ---------- 内部工具 ---------- */

    /** 秒传判断：files 目录里同时存在完整文件和内容一致的 .md5 指纹文件 */
    private boolean isAlreadyMerged(String fileName, String fileMd5) throws IOException {
        Path marker = mergedMd5Marker(fileName);
        return Files.exists(mergedFile(fileName))
                && Files.exists(marker)
                && Files.readString(marker, StandardCharsets.UTF_8).trim().equalsIgnoreCase(fileMd5);
    }

    /** 扫描任务目录，返回已上传的分片编号（升序） */
    private List<Integer> listUploadedChunks(Path dir) throws IOException {
        List<Integer> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.map(Path::getFileName)
                    .map(Path::toString)
                    .filter(name -> name.endsWith(".part"))
                    .map(name -> name.substring(0, name.length() - ".part".length()))
                    .forEach(name -> {
                        try {
                            result.add(Integer.parseInt(name));
                        } catch (NumberFormatException ignored) {
                            // 非分片文件（正常不会出现），忽略
                        }
                    });
        }
        result.sort(Integer::compareTo);
        return result;
    }

    private void requireValidUploadId(String uploadId) {
        if (uploadId == null || !UPLOAD_ID_PATTERN.matcher(uploadId).matches()) {
            throw new IllegalArgumentException("uploadId 格式不合法");
        }
    }

    private void validateInitRequest(InitUploadRequest request) {
        if (request == null || request.fileName() == null || request.fileName().isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        // 防止文件名里带路径（路径穿越攻击）
        if (request.fileName().contains("/") || request.fileName().contains("\\")
                || request.fileName().contains("..")) {
            throw new IllegalArgumentException("文件名不合法: " + request.fileName());
        }
        if (request.fileSize() <= 0) {
            throw new IllegalArgumentException("文件大小必须大于 0");
        }
        if (request.totalChunks() <= 0) {
            throw new IllegalArgumentException("总分片数必须大于 0");
        }
        if (request.fileMd5() == null || !request.fileMd5().matches("^[a-fA-F0-9]{32}$")) {
            throw new IllegalArgumentException("fileMd5 必须是 32 位 MD5 十六进制串");
        }
    }

    private void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path child : stream.toList()) {
                if (Files.isDirectory(child)) {
                    deleteRecursively(child);
                } else {
                    Files.deleteIfExists(child);
                }
            }
        }
        Files.deleteIfExists(dir);
    }
}
