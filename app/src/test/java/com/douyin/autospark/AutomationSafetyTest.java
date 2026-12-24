package awa.uxu.douyin.autospark;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutomationSafetyTest {
  @Test
  void selectsAllExactNameConversationsByStableIdentityWithoutFuzzyMatching() throws Exception {
    try (var input = AutomationSafetyTest.class.getResourceAsStream("/content-automation.js")) {
      assertTrue(input != null, "自动化脚本资源必须存在");
      String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      assertTrue(script.contains("discoverTargetConversations"));
      assertTrue(script.contains("TARGET_NOT_FOUND"));
      assertTrue(script.contains("TARGET_AMBIGUOUS"));
      assertTrue(script.contains("normalizeForMatch(item.name) === normalizedTarget"));
      assertTrue(script.contains("identity: match.identity || match.locatorKey"));
      assertTrue(script.contains("match.locatorKey === expectedIdentity"));
      assertTrue(script.contains("Math.min(selectedBounds.height, session.actionBounds.height) * 0.3"));
      assertFalse(script.contains("containsMatches"));
      assertFalse(script.contains("normalizedName.includes(normalizedTarget)"));
      assertFalse(script.contains("duplicateName"));
      assertTrue(script.contains("CONVERSATION_SWITCH_UNCONFIRMED"));
      assertFalse(script.contains("pickSelected"));
      assertFalse(script.contains("sendButton.click();"));
      assertFalse(script.contains("dispatchMouseSequence(sendButton)"));
      assertFalse(script.contains("send-button:fallback-footer"));
      assertTrue(script.contains("PAGE_READY_TIMEOUT = 45000"));
      assertTrue(script.contains("PAGE_NOT_READY"));
      assertFalse(script.contains("page.reload"));
      assertTrue(script.contains("prepare-target"));
      assertTrue(script.contains("verify-message-send"));
      assertTrue(script.contains("exactOutgoingMessageElements"));
      assertTrue(script.contains("conversation-items:actual-gridcell"));
      assertTrue(script.contains("[class*='box-item-'][class*='is-me-']"));
      assertTrue(script.contains("[class*='text-item-message-']"));
      assertTrue(script.contains("messageIsPending"));
      assertTrue(script.contains("messageHasExplicitFailure"));
      assertTrue(script.contains("status.querySelector(\"[class*='sending-']\")"));
      assertTrue(script.contains("SECURITY_CHECK_REQUIRED"));
      assertFalse(script.contains("reconcile-human-message"));
    }
  }

  @Test
  void scansTheWholeConversationListAndOnlyClicksRowsInsideTheViewport() throws Exception {
    try (var input = AutomationSafetyTest.class.getResourceAsStream("/content-automation.js")) {
      assertTrue(input != null, "自动化脚本资源必须存在");
      String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);

      // 会话列表的滚动容器必须来自真实可滚动的祖先或新版包装层内部，不能只依赖类名节点。
      assertTrue(script.contains("conversation-list:item-scroll-parent"));
      assertTrue(script.contains("conversation-list:im-saas-inner-scroll"));
      assertTrue(script.contains("scrollableAncestorOf"));
      assertTrue(script.contains("findScrollableDescendant"));

      // 已渲染但在可视区域之外的会话项必须先滚动进可视范围，并通过 elementFromPoint 命中确认。
      assertTrue(script.contains("revealConversationRow"));
      assertTrue(script.contains("scrollIntoView({ block: \"center\", inline: \"nearest\" })"));
      assertTrue(script.contains("document.elementFromPoint"));
      assertTrue(script.contains("TARGET_NOT_IN_VIEW"));
      assertFalse(script.contains("elementBounds(targetInfo.node)"));
    }
  }

  @Test
  void doesNotTreatUserVisibleChatTextAsLoginOrNameSignals() throws Exception {
    try (var input = AutomationSafetyTest.class.getResourceAsStream("/content-automation.js")) {
      assertTrue(input != null, "自动化脚本资源必须存在");
      String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);

      // 登录态判断必须排在整个会话列表就绪之后：预览和私信正文都属于用户内容。
      int listLookup = script.indexOf("const list = findConversationList(currentTrace)");
      int guardedLoginCheck = script.lastIndexOf("if (detectLoginRequired()) {");
      assertTrue(listLookup > 0, "页面就绪判定必须检查会话列表");
      assertTrue(guardedLoginCheck > listLookup, "登录态文本判断必须仅在会话列表缺失时执行");

      // 位置标识漂移时，名称唯一仍可定位；名称提取不得回退到时间/预览节点。
      assertTrue(script.contains("unique-name-fallback"));
      assertTrue(script.contains("insidePreviewArea"));
      assertTrue(script.contains("nonNameClassHint"));
    }
  }

  @Test
  void stripsZeroWidthCharactersBeforeComparingPageText() throws Exception {
    try (var input = AutomationSafetyTest.class.getResourceAsStream("/content-automation.js")) {
      assertTrue(input != null, "自动化脚本资源必须存在");
      String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);

      // 真实新版 Slate 编辑器会在文本末尾保留 U+200B；不剔除就会误报 EDITOR_WRITE_FAILED。
      assertTrue(script.contains("INVISIBLE_CHARS"));
      assertTrue(script.contains("\\u200B"));
      assertTrue(script.contains("\\u2060"));
      assertTrue(script.contains("\\uFEFF"));
    }
  }
}
