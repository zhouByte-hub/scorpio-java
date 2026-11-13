package com.zhoubyte.rag.eval.dataset;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhoubyte.rag.eval.config.EvalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 评测集加载器：读取 datasetLocation 目录下全部 JSON 文件（数组格式）。
 */
@Component
public class DatasetLoader {

    private static final Logger log = LoggerFactory.getLogger(DatasetLoader.class);

    private final EvalProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DatasetLoader(EvalProperties properties) {
        this.properties = properties;
    }

    /**
     * 加载全部评测用例。
     */
    public List<EvalCase> load() {
        List<EvalCase> cases = new ArrayList<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources(properties.datasetLocation() + "*.json");
            for (Resource resource : resources) {
                List<EvalCase> parsed = objectMapper.readValue(
                        resource.getInputStream(), new TypeReference<List<EvalCase>>() {
                        });
                cases.addAll(parsed);
                log.info("加载评测集 {}：{} 条", resource.getFilename(), parsed.size());
            }
        } catch (IOException e) {
            throw new IllegalStateException("评测集加载失败：" + properties.datasetLocation(), e);
        }
        return cases;
    }
}
