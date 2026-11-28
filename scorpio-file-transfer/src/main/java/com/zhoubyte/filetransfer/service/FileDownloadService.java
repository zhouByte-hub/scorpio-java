package com.zhoubyte.filetransfer.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 文件下载核心服务：分片下载与断点下载共用同一个底层机制 —— HTTP Range 请求。
 *
 * <p>HTTP 协议规定：客户端带上 {@code Range: bytes=start-end} 请求头，
 * 服务端返回 {@code 206 Partial Content}，并用 {@code Content-Range: bytes start-end/total}
 * 告知客户端本次返回的是哪个区间、文件总共多大。
 *
 * <ul>
 *     <li><b>分片下载</b>：前端主动把文件按固定块切成多个 Range 区间，逐块请求后拼装，
 *         可以多块并行、边下边播等</li>
 *     <li><b>断点下载</b>：前端记录"已下载到哪个字节"，中断后从
 *         {@code Range: bytes=已下载字节数-} 继续请求即可</li>
 * </ul>
 */
@Slf4j
@Service
public class FileDownloadService {

    /** Range 头格式：bytes=start-end / bytes=start- / bytes=-suffix */
    private static final Pattern RANGE_PATTERN = Pattern.compile("^bytes=(\\d*)-(\\d*)$");

    @Value("${file-transfer.base-dir}")
    private String baseDir;

    private Path filesDir() {
        return Path.of(baseDir, "files");
    }

    private Path resolveFile(String fileName) {
        if (fileName == null || fileName.isBlank()
                || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw new IllegalArgumentException("文件名不合法: " + fileName);
        }
        Path file = filesDir().resolve(fileName);
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("文件不存在: " + fileName);
        }
        return file;
    }

    /** 列出 files 目录下的完整文件（跳过 .md5 指纹旁路文件） */
    public List<Path> listFiles() throws IOException {
        Path dir = filesDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> !p.getFileName().toString().endsWith(".md5"))
                    .forEach(result::add);
        }
        result.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
        return result;
    }

    /**
     * 按需返回整个文件或某个字节区间。
     *
     * @param fileName    文件名
     * @param rangeHeader 客户端携带的 Range 请求头（可能为 null，表示下载完整文件）
     * @return 200（完整文件）或 206（区间内容）响应
     */
    public ResponseEntity<byte[]> download(String fileName, String rangeHeader) throws IOException {
        Path file = resolveFile(fileName);
        long total = Files.size(file);
        MediaType type = resolveMediaType(fileName);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(type);
        // 告诉客户端本服务支持 Range 请求（断点下载/分片下载的前提）
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        // 让浏览器点击下载而不是直接打开（编码处理中文文件名）
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded);

        // 没有 Range 头 → 普通 200 全量下载
        if (rangeHeader == null || rangeHeader.isBlank()) {
            log.debug("全量下载 fileName={}, total={}", fileName, total);
            return new ResponseEntity<>(Files.readAllBytes(file), headers, HttpStatus.OK);
        }

        // 解析 Range 头
        long[] range = parseRange(rangeHeader, total);
        if (range == null) {
            // Range 语法不合法或区间越界 → 416，并告知文件实际大小
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + total);
            return new ResponseEntity<>(null, headers, HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
        }
        long start = range[0];
        long end = range[1];

        // 读取 [start, end] 区间的字节
        byte[] body = new byte[(int) (end - start + 1)];
        try (InputStream in = Files.newInputStream(file)) {
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) {
                    break;
                }
                skipped += n;
            }
            int offset = 0;
            while (offset < body.length) {
                int read = in.read(body, offset, body.length - offset);
                if (read <= 0) {
                    break;
                }
                offset += read;
            }
        }

        headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total);
        log.debug("区间下载 fileName={}, range={}-{}, total={}", fileName, start, end, total);
        return new ResponseEntity<>(body, headers, HttpStatus.PARTIAL_CONTENT);
    }

    /**
     * 解析 Range 请求头。
     *
     * @return long[]{start, end}；语法非法或区间越界返回 null
     */
    private long[] parseRange(String rangeHeader, long total) {
        Matcher matcher = RANGE_PATTERN.matcher(rangeHeader.trim());
        if (!matcher.matches()) {
            return null;
        }
        String startText = matcher.group(1);
        String endText = matcher.group(2);

        long start;
        long end;
        try {
            if (startText.isEmpty() && endText.isEmpty()) {
                // "bytes=-" 两端都为空，非法
                return null;
            } else if (startText.isEmpty()) {
                // "bytes=-500"：取文件末尾 500 字节（suffix range）
                long suffix = Long.parseLong(endText);
                if (suffix <= 0) {
                    return null;
                }
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else {
                // "bytes=100-" 或 "bytes=100-199"
                start = Long.parseLong(startText);
                end = endText.isEmpty() ? total - 1 : Math.min(Long.parseLong(endText), total - 1);
            }
        } catch (NumberFormatException e) {
            return null;
        }

        if (start > end || start >= total) {
            return null;
        }
        return new long[]{start, end};
    }

    /** 根据扩展名给出一个合理的 Content-Type（演示用，只覆盖常见类型） */
    private MediaType resolveMediaType(String fileName) {
        String name = fileName.toLowerCase();
        if (name.endsWith(".pdf")) {
            return MediaType.APPLICATION_PDF;
        }
        if (name.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return MediaType.IMAGE_JPEG;
        }
        if (name.endsWith(".gif")) {
            return MediaType.IMAGE_GIF;
        }
        if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".log")) {
            return MediaType.parseMediaType("text/plain;charset=UTF-8");
        }
        if (name.endsWith(".json")) {
            return MediaType.APPLICATION_JSON;
        }
        // 兜底：强制浏览器下载而不是尝试打开
        return MediaType.APPLICATION_OCTET_STREAM;
    }
}
