package awa.uxu.douyin.autospark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TargetNamesTest {
  @Test
  void stripsInvisibleCharactersSoRealPageAndConfigNamesMatch() {
    // 真实新版页面里昵称/编辑器文本可能带零宽空格（U+200B）；比较前两侧都要剔除。
    assertEquals("qwq", TargetNames.displayName("qwq\u200B"));
    assertEquals("张三", TargetNames.displayName(" 张\u200B三 "));
    assertEquals("a b", TargetNames.displayName("a\u2060 b\uFEFF"));
    assertEquals(TargetNames.key("张三"), TargetNames.key("张\u200B三"));
    assertEquals("", TargetNames.displayName("\u200B\uFEFF"));
  }
}
