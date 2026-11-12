package com.zhoubyte.doclearning.common;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 演示输出目录工具：所有生成的文件统一放到 {@code target/output} 下。
 *
 * <h2>为什么放在 target/output</h2>
 * <ul>
 *   <li>{@code target} 目录是 Maven 的构建产物目录，{@code mvn clean} 会整体删除，
 *       演示产生的脏文件不会污染项目源码目录，也不需要写 .gitignore；</li>
 *   <li>所有模块共用一个目录，方便"生成 → 再上传解析"的连贯演示，
 *       文件名带 {@code demo-} 前缀，一眼能认出是演示产物。</li>
 * </ul>
 *
 * <h2>怎么用</h2>
 * <pre>{@code
 *   Path target = OutputFiles.resolve("demo-created.xlsx");
 *   try (var output = Files.newOutputStream(target)) {
 *       service.createDemoWorkbook(output); // 库把内容写进这个流
 *   }                                       // try 块结束自动关闭流
 * }</pre>
 *
 * <p>设计为 final 类 + 私有构造器，纯静态工具类，不需要实例化。</p>
 */
public final class OutputFiles {

    private OutputFiles() {
    }

    /**
     * 解析输出文件的完整路径，并自动创建父目录。
     * <p>
     * 为什么要自动建目录：{@code target/output} 在 clean 后不存在，
     * 如果不先 {@link Files#createDirectories} 创建，后续 {@code newOutputStream} 会抛
     * NoSuchFileException。createDirectories 对已存在的目录是幂等的，重复调用无副作用。
     * </p>
     *
     * @param fileName 输出文件名（如 "demo-created.xlsx"），不允许带目录分隔符
     * @return 形如 {项目目录}/target/output/{fileName} 的绝对化路径
     * @throws IllegalStateException 目录创建失败时抛出（如磁盘只读）
     */
    public static Path resolve(String fileName) {
        try {
            // Paths.get("target", "output") 基于当前工作目录解析：
            // 用 mvn spring-boot:run 启动时工作目录就是模块根目录，
            // 所以文件实际落在 scorpio-doc-learning/target/output 下
            Path path = Paths.get("target", "output").resolve(fileName);
            Files.createDirectories(path.getParent());
            return path;
        } catch (Exception e) {
            throw new IllegalStateException("创建输出目录失败", e);
        }
    }
}
