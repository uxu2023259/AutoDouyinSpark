package awa.uxu.douyin.autospark;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * 离线浏览器回归测试使用的 Chromium 入口。
 *
 * <p>默认使用构建目录中的内置 Chromium；可用 {@code -Dautospark.test.chrome=<chrome.exe 路径>}
 * 指定本机已安装的 Chromium/Chrome，用于内置浏览器无法在当前环境启动的情况（例如受沙箱限制）。</p>
 */
final class OfflineBrowserChrome {
  static final String OVERRIDE_PROPERTY = "autospark.test.chrome";

  private OfflineBrowserChrome() {
  }

  static Path resolve() throws IOException {
    String override = System.getProperty(OVERRIDE_PROPERTY, "").strip();
    if (!override.isBlank() && Files.isRegularFile(Path.of(override))) {
      return Path.of(override);
    }
    Path browsers = Path.of("build", "bundled-browsers");
    if (!Files.isDirectory(browsers)) {
      return null;
    }
    try (Stream<Path> paths = Files.walk(browsers)) {
      return paths
          .filter(Files::isRegularFile)
          .filter(path -> "chrome.exe".equalsIgnoreCase(path.getFileName().toString()))
          .findFirst()
          .orElse(null);
    }
  }
}
