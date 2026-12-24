package awa.uxu.douyin.autospark;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.WaitUntilState;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 长会话列表离线回归：目标会话不在首屏时，必须能扫描到并滚动到可点击位置后再发送。
 *
 * <p>离线页面模拟新版 PC IM SaaS 的两种真实情况：
 * 类名为 wrapper 的节点只负责布局、真正的滚动容器在它内部（会话列表按窗口虚拟渲染）；
 * 已渲染的会话项可能位于可视区域之外。</p>
 */
class LongConversationListFlowTest {
  private static final String CHAT_URL = "https://creator.douyin.com/creator-micro/data/following/chat";
  private static final int VIEWPORT_WIDTH = 1280;
  private static final int VIEWPORT_HEIGHT = 900;

  @Test
  void sendsToTargetBelowTheFirstScreenOfAVirtualizedList() throws Exception {
    withChatPage((page, evaluator) -> {
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话27"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));
      assertEquals(1, conversations(discovered).size(), String.valueOf(discovered));
      assertTrue(listScrollTop(page) > 0, "长列表必须滚动后才能覆盖首屏之外的会话");

      String attemptId = "deep-target";
      Map<String, Object> prepared = prepare(page, evaluator, conversations(discovered).getFirst(), attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"), String.valueOf(prepared));
      assertEquals(26, rowIndexAtClickPoint(page, prepared), "点击坐标必须落在目标会话行上");

      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));

      clickCenter(page, ready.get("editorBounds"));
      page.keyboard().insertText("测试消息");
      Map<String, Object> validated = evaluate(page, evaluator, verifyInput("validate-message-input", attemptId));
      assertEquals(Boolean.TRUE, validated.get("ok"), String.valueOf(validated));

      clickCenter(page, validated.get("sendButtonBounds"));
      Map<String, Object> result = evaluate(page, evaluator, sendInput(attemptId));
      assertEquals("CONFIRMED", result.get("outcome"), String.valueOf(result));
      assertEquals("confirmed", result.get("deliveryStatus"), String.valueOf(result));
    });
  }

  @Test
  void scrollsRenderedRowIntoViewBeforeClickingIt() throws Exception {
    withChatPage((page, evaluator) -> {
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话13"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));

      String attemptId = "offscreen-row";
      Map<String, Object> prepared = prepare(page, evaluator, conversations(discovered).getFirst(), attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"), String.valueOf(prepared));
      double centerY = centerY(prepared);
      assertTrue(centerY > 0 && centerY < VIEWPORT_HEIGHT,
          "已渲染但在可视区域之外的会话必须先滚动到可视范围，实际点击纵坐标：" + centerY);
      assertEquals(12, rowIndexAtClickPoint(page, prepared), "点击坐标必须落在目标会话行上");

      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));
      assertEquals("会话13", page.evaluate("() => document.getElementById('chatTitle').textContent"));
    });
  }

  @Test
  void keepsWorkingWhenConversationPreviewContainsLoginKeywords() throws Exception {
    withChatPage((page, evaluator) -> {
      Object pageText = page.evaluate("() => document.body.innerText");
      assertTrue(String.valueOf(pageText).contains("验证码"),
          "离线页面需要包含被误判的登录关键词，才能覆盖这条回归");

      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话27"));
      assertEquals(Boolean.TRUE, discovered.get("ok"),
          "会话列表已就绪时，预览里的“验证码”不能被当成登录失效：" + discovered);
      assertNotEquals("LOGIN_REQUIRED", discovered.get("errorCode"), String.valueOf(discovered));

      String attemptId = "preview-keyword";
      Map<String, Object> prepared = prepare(page, evaluator, conversations(discovered).getFirst(), attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"), String.valueOf(prepared));
      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));
    });
  }

  @Test
  void relocatesTargetAfterListReorderWhenIdentityIsPositional() throws Exception {
    withChatPage((page, evaluator) -> {
      // 没有头像/数据属性时身份退化为"名称+滚动位置"，与新消息重排后的位置不再一致。
      page.evaluate("() => window.__autosparkTest.hideAvatars()");
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话13"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));
      Map<String, Object> conversation = conversations(discovered).getFirst();
      assertTrue(String.valueOf(conversation.get("identity")).startsWith("name:"),
          "头像缺失时身份应为位置标识：" + conversation);

      page.evaluate("() => window.__autosparkTest.moveConversationToTop(12)");

      String attemptId = "reordered-row";
      Map<String, Object> prepared = prepare(page, evaluator, conversation, attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"),
          "名称在列表中唯一时，位置标识漂移不应放弃该目标：" + prepared);

      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));
      assertEquals("会话13", page.evaluate("() => document.getElementById('chatTitle').textContent"));
    });
  }

  @Test
  void stillClicksWhenAnOverlayCoversTheConversationList() throws Exception {
    withChatPage((page, evaluator) -> {
      // 真实页面出现引导弹窗、Toast 或浮层时，命中测试会把整片列表判成"被遮挡"。
      // 只要点击坐标在视口内就必须继续点击，否则整份名单会被直接判为不可点击。
      page.evaluate("() => window.__autosparkTest.addCoveringOverlay()");
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话13"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));

      Map<String, Object> prepared = prepare(page, evaluator, conversations(discovered).getFirst(), "overlay");
      assertEquals(Boolean.TRUE, prepared.get("ok"),
          "浮层遮挡不能让目标被判为不可点击：" + prepared);
      double centerY = centerY(prepared);
      assertTrue(centerY > 0 && centerY < VIEWPORT_HEIGHT, "点击坐标仍需落在视口内：" + centerY);
      assertTrue(String.valueOf(prepared.get("selectorTrace")).contains("target-row:hit-test-inconclusive"),
          "命中测试不确定时应记录为可点击兜底：" + prepared);
    });
  }

  private void withChatPage(PageScenario scenario) throws Exception {
    Path chrome = OfflineBrowserChrome.resolve();
    Assumptions.assumeTrue(chrome != null, "未找到用于离线流程验证的 Chromium");
    String html = readResource("/offline-chat-long-list.html");
    String automation = readResource("/content-automation.js");
    String evaluator = "async (input) => {" + automation + "\nreturn await runDouyinAutoSpark(input);\n}";

    try (Playwright playwright = Playwright.create(new Playwright.CreateOptions()
             .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
         Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
             .setHeadless(true)
             .setExecutablePath(chrome))) {
      Page page = browser.newPage();
      page.setViewportSize(VIEWPORT_WIDTH, VIEWPORT_HEIGHT);
      page.route("**/*", route -> {
        if (CHAT_URL.equals(route.request().url())) {
          route.fulfill(new Route.FulfillOptions()
              .setStatus(200)
              .setContentType("text/html; charset=utf-8")
              .setBody(html));
        } else {
          route.abort();
        }
      });
      page.navigate(CHAT_URL, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
      scenario.run(page, evaluator);
    }
  }

  private Map<String, Object> prepare(
      Page page, String evaluator, Map<String, Object> conversation, String attemptId) {
    Map<String, Object> input = new HashMap<>();
    input.put("action", "prepare-target");
    input.put("target", conversation);
    input.put("settings", Map.of("messageText", "测试消息"));
    input.put("attemptId", attemptId);
    return evaluate(page, evaluator, input);
  }

  private Map<String, Object> discoverInput(String target) {
    Map<String, Object> input = new HashMap<>();
    input.put("action", "discover");
    input.put("target", target);
    return input;
  }

  private Map<String, Object> switchInput(String attemptId) {
    Map<String, Object> input = new HashMap<>();
    input.put("action", "verify-target-switch");
    input.put("attemptId", attemptId);
    return input;
  }

  private Map<String, Object> verifyInput(String action, String attemptId) {
    Map<String, Object> input = new HashMap<>();
    input.put("action", action);
    input.put("attemptId", attemptId);
    return input;
  }

  private Map<String, Object> sendInput(String attemptId) {
    Map<String, Object> input = verifyInput("verify-message-send", attemptId);
    input.put("clickedAtEpochMillis", (double) System.currentTimeMillis());
    return input;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> evaluate(Page page, String evaluator, Map<String, Object> input) {
    Object value = page.evaluate(evaluator, input);
    assertNotNull(value, "页面自动化脚本未返回结果");
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> conversations(Map<String, Object> discovered) {
    Object value = discovered.get("conversations");
    assertNotNull(value, "发现结果缺少会话列表");
    return (List<Map<String, Object>>) value;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> bounds(Map<String, Object> result) {
    Object value = result.get("actionBounds");
    assertNotNull(value, "目标会话缺少点击坐标");
    return (Map<String, Object>) value;
  }

  private double centerX(Map<String, Object> result) {
    Map<String, Object> bounds = bounds(result);
    return number(bounds.get("x")) + number(bounds.get("width")) / 2;
  }

  private double centerY(Map<String, Object> result) {
    Map<String, Object> bounds = bounds(result);
    return number(bounds.get("y")) + number(bounds.get("height")) / 2;
  }

  private void clickCenter(Page page, Object boundsValue) {
    assertNotNull(boundsValue, "元素边界不存在");
    Map<String, Object> bounds = (Map<String, Object>) boundsValue;
    page.mouse().click(
        number(bounds.get("x")) + number(bounds.get("width")) / 2,
        number(bounds.get("y")) + number(bounds.get("height")) / 2);
  }

  private double listScrollTop(Page page) {
    Object value = page.evaluate(
        "() => { const node = document.getElementById('conversationList'); return node ? node.scrollTop : 0; }");
    return value instanceof Number number ? number.doubleValue() : 0;
  }

  private int rowIndexAtClickPoint(Page page, Map<String, Object> result) {
    Object value = page.evaluate(
        "([x, y]) => {" +
            "const hit = document.elementFromPoint(x, y);" +
            "const row = hit && hit.closest ? hit.closest(\"[data-e2e='conversation-item']\") : null;" +
            "return row ? Number(row.dataset.index) : -1;" +
            "}",
        List.of(centerX(result), centerY(result)));
    assertTrue(value instanceof Number, "无法读取点击坐标命中的会话行");
    return ((Number) value).intValue();
  }

  private double number(Object value) {
    return ((Number) value).doubleValue();
  }

  private String readResource(String path) throws Exception {
    try (InputStream input = LongConversationListFlowTest.class.getResourceAsStream(path)) {
      assertNotNull(input, "未找到测试资源：" + path);
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @FunctionalInterface
  private interface PageScenario {
    void run(Page page, String evaluator) throws Exception;
  }
}
