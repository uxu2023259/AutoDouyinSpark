package awa.uxu.douyin.autospark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatAutomatorResourceTest {
  @Test
  void blocksOnlyMediaAndFontsAndOnlyForHeadlessAutomation() {
    // 真实页面实测：跳过媒体与字体后页面结构不变，冷启动工作集约降 11%，加载期 CPU 约降 31%。
    assertTrue(ChatAutomator.shouldBlockResource("media", true));
    assertTrue(ChatAutomator.shouldBlockResource("font", true));

    // 图片与脚本不能阻断：实测阻断图片会让列表行塌陷，阻断统计类脚本会让会话列表加载失败。
    assertFalse(ChatAutomator.shouldBlockResource("image", true));
    assertFalse(ChatAutomator.shouldBlockResource("script", true));
    assertFalse(ChatAutomator.shouldBlockResource("xhr", true));
    assertFalse(ChatAutomator.shouldBlockResource("document", true));
    assertFalse(ChatAutomator.shouldBlockResource("stylesheet", true));

    // 手动打开的登录窗口保持完整渲染。
    assertFalse(ChatAutomator.shouldBlockResource("media", false));
    assertFalse(ChatAutomator.shouldBlockResource("font", false));
  }
}
