package awa.uxu.douyin.autospark;

import java.util.Locale;

public final class TargetNames {
  private TargetNames() {}

  /** 与页面脚本一致：剔除零宽字符后再压缩空白，避免不可见字符导致昵称比对失败。 */
  private static final String INVISIBLE_CHARS = "[\\u200B\\u2060\\uFEFF]";

  public static String displayName(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll(INVISIBLE_CHARS, "").replaceAll("(?U)\\s+", " ").strip();
  }

  public static String key(String value) {
    return displayName(value).toLowerCase(Locale.ROOT);
  }
}
