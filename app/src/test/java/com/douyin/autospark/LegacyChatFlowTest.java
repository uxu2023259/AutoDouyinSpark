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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧版私信页（ReactVirtualized 网格 + semi-list-item + chat-input + semi-button）离线回归。
 *
 * <p>结构与真实旧版 DOM 一致：列表行是无 class 的 {@code [role='gridcell']}，名称节点为
 * {@code .item-header-name-*}，选中态标在 {@code li.semi-list-item}，发送按钮是带
 * {@code disabled} 的 {@code button.semi-button}；行没有 data-* / 头像身份，会话身份退化为
 * "名称+滚动位置"。</p>
 */
class LegacyChatFlowTest {
  private static final String CHAT_URL = "https://creator.douyin.com/creator-micro/data/following/chat";
  private static final int VIEWPORT_WIDTH = 1280;
  private static final int VIEWPORT_HEIGHT = 900;

  @Test
  void sendsToTargetOnTheLegacyConversationUi() throws Exception {
    withChatPage((page, evaluator) -> {
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话13"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));
      Map<String, Object> conversation = conversations(discovered).getFirst();
      assertTrue(String.valueOf(conversation.get("identity")).startsWith("name:"),
          "旧版没有稳定会话标识，身份应退化为位置标识：" + conversation);

      String attemptId = "legacy-send";
      Map<String, Object> prepared = prepare(page, evaluator, conversation, attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"), String.valueOf(prepared));
      Object hitInfo = page.evaluate(
          "([x, y]) => { const hit = document.elementFromPoint(x, y); const r = hit ? hit.getBoundingClientRect() : null;"
              + " return { hitTag: hit ? hit.tagName : null, hitClass: hit ? String(hit.className).slice(0, 80) : null,"
              + " hitRect: r ? [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)] : null,"
              + " scrollTop: document.getElementById('legacyGrid').scrollTop }; }",
          List.of(centerX(prepared), centerY(prepared)));
      assertEquals(12, rowIndexAtClickPoint(page, prepared),
          "点击坐标必须落在目标会话行上：" + prepared + " hit=" + hitInfo);

      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));
      assertEquals("会话13", ready.get("currentChatTarget"), String.valueOf(ready));
      assertEquals("会话13", ready.get("selectedConversation"), String.valueOf(ready));

      clickCenter(page, ready.get("editorBounds"));
      page.keyboard().insertText("qwq");
      Map<String, Object> validated = evaluate(page, evaluator, verifyInput("validate-message-input", attemptId));
      assertEquals(Boolean.TRUE, validated.get("ok"), String.valueOf(validated));
      assertEquals(Boolean.FALSE, validated.get("sendButtonDisabled"), String.valueOf(validated));

      clickCenter(page, validated.get("sendButtonBounds"));
      Map<String, Object> result = evaluate(page, evaluator, sendInput(attemptId));
      assertEquals("CONFIRMED", result.get("outcome"), String.valueOf(result));
      assertEquals(Boolean.TRUE, result.get("inputCleared"), String.valueOf(result));
    });
  }

  @Test
  void scrollsToDeepTargetOnTheLegacyConversationUi() throws Exception {
    withChatPage((page, evaluator) -> {
      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话27"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), String.valueOf(discovered));
      assertEquals(1, conversations(discovered).size(), String.valueOf(discovered));

      String attemptId = "legacy-deep";
      Map<String, Object> prepared = prepare(page, evaluator, conversations(discovered).getFirst(), attemptId);
      assertEquals(Boolean.TRUE, prepared.get("ok"), String.valueOf(prepared));
      assertEquals(26, rowIndexAtClickPoint(page, prepared), "深列表目标必须滚动后才可点击");

      clickCenter(page, prepared.get("actionBounds"));
      Map<String, Object> ready = evaluate(page, evaluator, switchInput(attemptId));
      assertEquals("READY", ready.get("outcome"), String.valueOf(ready));
      assertEquals("会话27", page.evaluate("() => document.getElementById('legacyHeader').textContent"));
    });
  }

  @Test
  void ignoresLoginKeywordsInsideLegacyConversationPreview() throws Exception {
    withChatPage((page, evaluator) -> {
      Object pageText = page.evaluate("() => document.body.innerText");
      assertTrue(String.valueOf(pageText).contains("验证码"),
          "旧版页面需要包含被误判的登录关键词，才能覆盖这条回归");

      Map<String, Object> discovered = evaluate(page, evaluator, discoverInput("会话13"));
      assertEquals(Boolean.TRUE, discovered.get("ok"), "预览里的“验证码”不能被当成登录失效：" + discovered);
    });
  }

  private void withChatPage(PageScenario scenario) throws Exception {
    Path chrome = OfflineBrowserChrome.resolve();
    Assumptions.assumeTrue(chrome != null, "未找到用于离线流程验证的 Chromium");
    String html = readResource("/offline-chat-legacy.html");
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
    input.put("settings", Map.of("messageText", "qwq"));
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
    @SuppressWarnings("unchecked")
    Map<String, Object> bounds = (Map<String, Object>) boundsValue;
    page.mouse().click(
        number(bounds.get("x")) + number(bounds.get("width")) / 2,
        number(bounds.get("y")) + number(bounds.get("height")) / 2);
  }

  private int rowIndexAtClickPoint(Page page, Map<String, Object> result) {
    Object value = page.evaluate(
        "([x, y]) => {" +
            "const hit = document.elementFromPoint(x, y);" +
            "const cell = hit && hit.closest ? hit.closest(\"[role='gridcell']\") : null;" +
            "return cell && cell.dataset.index ? Number(cell.dataset.index) : -1;" +
            "}",
        List.of(centerX(result), centerY(result)));
    assertTrue(value instanceof Number, "无法读取点击坐标命中的会话行");
    return ((Number) value).intValue();
  }

  private double number(Object value) {
    return ((Number) value).doubleValue();
  }

  private String readResource(String path) throws Exception {
    try (InputStream input = LegacyChatFlowTest.class.getResourceAsStream(path)) {
      assertNotNull(input, "未找到测试资源：" + path);
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @FunctionalInterface
  private interface PageScenario {
    void run(Page page, String evaluator) throws Exception;
  }
}
