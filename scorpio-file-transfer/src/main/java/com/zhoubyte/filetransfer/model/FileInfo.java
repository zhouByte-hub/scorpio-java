package com.zhoubyte.filetransfer.model;

/**
 * 文件列表条目。
 *
 * @param name 文件名
 * @param size 文件大小（字节）
 * @param md5  文件 MD5 指纹（上传合并时校验通过后记录）
 */
public record FileInfo(String name, long size, String md5) {
}
