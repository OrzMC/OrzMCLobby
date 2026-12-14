package cn.jokerhub.orzmclobby;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;

/**
 * 极小的 YAML 读写封装（SnakeYAML 已 shade 进插件 jar）。
 *
 * <p>只做两件事：把文件读成 {@code Map<String,Object>}、把 Map 写成块状 YAML。
 * 配置对象本身仍然由 Gson 反序列化（YAML → Map → JSON 文本 → Gson），
 * 这样默认值/校验逻辑只有一份，不会因为换格式出现两套规则。
 *
 * <p>安全：用 {@link SafeConstructor}，YAML 里的 `!!java.*` 标签无法实例化对象
 * （配置文件与插件同权限，但没有理由留这个洞）。
 */
public final class YamlFile {

    private YamlFile() {
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> readMap(Path file) throws IOException {
        LoaderOptions options = new LoaderOptions();
        // 重复键是配置错误，直接报出来比"后者静默覆盖"好
        options.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object loaded = yaml.load(reader);
            if (loaded == null) {
                return new LinkedHashMap<>();
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new IOException("顶层必须是键值映射（收到 " + loaded.getClass().getSimpleName() + "）");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
    }

    public static void writeMap(Path file, Map<String, Object> map) throws IOException {
        DumperOptions dumper = new DumperOptions();
        dumper.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumper.setIndent(2);
        dumper.setPrettyFlow(true);
        dumper.setSplitLines(false);
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()), new Representer(dumper), dumper);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, yaml.dump(map), StandardCharsets.UTF_8);
    }

    /** 把打包在 jar 里的模板文件写到磁盘（首次运行用，带注释）。 */
    public static boolean copyResource(String resource, Path target) throws IOException {
        try (var in = YamlFile.class.getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.copy(in, target);
            return true;
        }
    }
}
