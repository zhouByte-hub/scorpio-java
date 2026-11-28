package com.zhoubyte.filetransfer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 文件传输学习模块启动类。
 *
 * <p>演示 SpringBoot 下的四大文件传输能力：
 * <ol>
 *     <li>分片上传：大文件按块逐片上传，服务端合并</li>
 *     <li>断点续传：上传中断后，跳过已上传分片，从断点继续</li>
 *     <li>分片下载：客户端按 Range 区间逐块下载，最后拼装完整文件</li>
 *     <li>断点下载：下载中断后，从上次已下载的字节偏移处继续</li>
 * </ol>
 *
 * @author zhoubyte
 */
@SpringBootApplication
public class FileTransferApplication {

    public static void main(String[] args) {
        SpringApplication.run(FileTransferApplication.class, args);
    }
}
