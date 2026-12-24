package awa.uxu.douyin.autospark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitUntilState;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class ChatAutomator implements AutoCloseable {
  private static final String CHAT_PAGE_URL = "https://creator.douyin.com/creator-micro/data/following/chat";
  private static final int AUTOMATION_VIEWPORT_WIDTH = 1280;
  private static final int AUTOMATION_VIEWPORT_HEIGHT = 900;
  private static final int MIN_VISIBLE_VIEWPORT_WIDTH = 800;
  private static final int MIN_VISIBLE_VIEWPORT_HEIGHT = 600;
  private static final DateTimeFormatter SCREENSHOT_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private final AccountPaths paths;
  private final ChineseLogger logger;
  private final ObjectMapper mapper = new ObjectMapper();
  private Playwright playwright;
  private BrowserContext context;
  private Page page;
  private String automationScript;
  private Boolean browserHeadless;
  private boolean interactiveBrowserRequested;
  private boolean resourceBlockingInstalled;
  private boolean resourceBlockingHeadless;
  private boolean smallViewportNoted;
  private boolean manualHeadlessRun;

  public ChatAutomator(AccountPaths paths, ChineseLogger logger) {
    this.paths = paths;
    this.logger = logger;
  }

  public synchronized void openBrowserForLogin() {
    if (context != null && Boolean.TRUE.equals(browserHeadless)) {
      logger.info("正在把无界面自动化浏览器切换为可交互登录窗口，请稍候。");
    }
    Page current = ensureChatPage(false);
    interactiveBrowserRequested = true;
    current.bringToFront();
    logger.info("已打开创作者聊天页。如页面要求登录，请在浏览器中扫码或完成验证；程序会复用本次登录状态。");
  }

  public synchronized void closeAfterAutomaticCycle() {
    if (hasOpenInteractiveBrowser()) {
      return;
    }
    boolean browserWasOpen = context != null;
    closeBrowserResources();
    if (browserWasOpen) {
      logger.info("每日自动化任务结束，已关闭本次浏览器以释放资源；账号登录资料已保留。");
    }
  }

  public synchronized void keepLoginSessionDurable() {
    persistLoginSessionCookies(true);
  }

  public synchronized TaskResult sendMessage(AppConfig config, String target, String taskId) {
    ConversationTarget conversation = new ConversationTarget();
    conversation.setQuery(target);
    conversation.setName(target);
    return sendMessage(config, conversation, taskId);
  }

  public synchronized ConversationDiscoveryResult discoverConversations(AppConfig config, String target, String taskId) {
    try {
      Page current = ensureChatPage(shouldRunHeadless(config));
      Map<String, Object> input = new HashMap<>();
      input.put("action", "discover");
      input.put("target", target);
      input.put("taskId", taskId);
      Object raw = current.evaluate(automationExpression(), input);
      return mapper.convertValue(raw, ConversationDiscoveryResult.class);
    } catch (BrowserProfileInUseException error) {
      throw error;
    } catch (RuntimeException error) {
      String summary = summarizeAutomationFailure(error);
      logger.error("发现目标会话时发生异常：" + diagnosticDetail("发现会话", error));
      captureFailureScreenshot(target, "DISCOVERY_EXCEPTION");
      if (isControlConnectionFailure(error)) {
        invalidateBrowser("浏览器控制连接已经关闭，下次尝试将自动重建浏览器。", error);
      } else {
        logger.warn("本次发现异常未证明浏览器连接已断开，已保留当前浏览器和标签页。原因：" + summary);
      }
      return ConversationDiscoveryResult.failed("DISCOVERY_EXCEPTION", summary);
    }
  }

  public synchronized TaskResult sendMessage(AppConfig config, ConversationTarget conversation, String taskId) {
    String target = conversation.displayName();
    String stage = "准备浏览器";
    String attemptId = "尝试-" + UUID.randomUUID();
    boolean sendAttempted = false;
    long clickedAtEpochMillis = 0;
    TaskResult baseline = null;
    AtomicBoolean apiAcknowledged = new AtomicBoolean(false);
    try {
      Page current = ensureChatPage(shouldRunHeadless(config));
      stage = "定位目标";
      Map<String, Object> input = automationInput("prepare-target", config, conversation, taskId, attemptId);
      TaskResult prepared = evaluateTask(current, input);
      if (!prepared.isOk()) return finishResult(target, prepared);
      if (!usable(prepared.getActionBounds())) {
        return finishResult(target, TaskResult.failed(target, "TARGET_BOUNDS_MISSING", "目标会话当前不可见，未执行点击"));
      }
      stage = "点击会话";
      clickAtBounds(current, prepared.getActionBounds());

      stage = "确认会话";
      input.put("action", "verify-target-switch");
      TaskResult ready = evaluateTask(current, input);
      if (!ready.isOk() && "CONVERSATION_SWITCH_UNCONFIRMED".equals(ready.getErrorCode())) {
        logger.warn("目标 " + target + " 首次点击后未确认切换，正在重新扫描网页会话列表并再点击一次；尚未执行发送。");
        stage = "重新定位目标";
        input.put("action", "prepare-target");
        TaskResult preparedAgain = evaluateTask(current, input);
        if (!preparedAgain.isOk()) return finishResult(target, preparedAgain);
        if (!usable(preparedAgain.getActionBounds())) {
          return finishResult(target, TaskResult.failed(target, "TARGET_BOUNDS_MISSING", "重新定位后目标会话仍不可见，未执行发送"));
        }
        stage = "再次点击会话";
        clickAtBounds(current, preparedAgain.getActionBounds());
        stage = "再次确认会话";
        input.put("action", "verify-target-switch");
        ready = evaluateTask(current, input);
      }
      if (!ready.isOk()) return finishResult(target, ready);
      baseline = ready;
      if (!usable(ready.getEditorBounds())) {
        return finishResult(target, TaskResult.failed(target, "EDITOR_BOUNDS_MISSING", "输入框当前不可见，未执行输入"));
      }
      stage = "输入消息";
      clickAtBounds(current, ready.getEditorBounds());
      current.keyboard().press("Control+A");
      current.keyboard().press("Backspace");
      insertMessageText(current, config.getMessageText());

      stage = "核验输入";
      input.put("action", "validate-message-input");
      TaskResult validated = evaluateTask(current, input);
      if (!validated.isOk()) return finishResult(target, validated);
      if (validated.isSendButtonDisabled()) {
        return finishResult(target, TaskResult.failed(target, "SEND_BUTTON_DISABLED", "发送按钮当前不可用，未执行发送"));
      }
      if (!usable(validated.getSendButtonBounds())) {
        return finishResult(target, TaskResult.failed(target, "SEND_BUTTON_BOUNDS_MISSING", "发送按钮当前不可见，未执行发送"));
      }
      Consumer<Response> responseObserver = response -> {
        String url = response.url().toLowerCase();
        String method = response.request().method();
        if ("POST".equalsIgnoreCase(method)
            && response.status() >= 200
            && response.status() < 300
            && (url.contains("message") || url.contains("chat") || url.contains("conversation") || url.contains("/im/"))) {
          apiAcknowledged.set(true);
        }
      };
      current.onResponse(responseObserver);
      TaskResult result;
      try {
        stage = "点击发送";
        clickedAtEpochMillis = System.currentTimeMillis();
        sendAttempted = true;
        clickAtBounds(current, validated.getSendButtonBounds());
        stage = "确认发送结果";
        input.put("action", "verify-message-send");
        input.put("clickedAtEpochMillis", (double) clickedAtEpochMillis);
        result = evaluateTask(current, input);
      } finally {
        current.offResponse(responseObserver);
      }
      result.setApiAcknowledged(apiAcknowledged.get());
      result.setTarget(target);
      return finishResult(target, result);
    } catch (BrowserProfileInUseException error) {
      throw error;
    } catch (RuntimeException error) {
      String summary = summarizeAutomationFailure(error);
      logger.error("发送流程在“" + stage + "”阶段发生异常：" + diagnosticDetail(stage, error));
      captureFailureScreenshot(target, sendAttempted ? "SEND_UNCERTAIN" : "AUTOMATION_EXCEPTION");
      if (isControlConnectionFailure(error)) {
        invalidateBrowser("浏览器控制连接已经关闭，下次任务将自动重建浏览器。", error);
      } else {
        logger.warn("异常未证明浏览器控制连接已断开，已保留当前浏览器和标签页。原因：" + summary);
      }
      if (sendAttempted) {
        return uncertainAfterSend(target, attemptId, clickedAtEpochMillis, baseline, apiAcknowledged.get(),
            "发送动作已触发，但“" + stage + "”阶段异常；结果不确定，今天不自动重试以避免重复发送");
      }
      return TaskResult.failed(target,
          isControlConnectionFailure(error) ? "CONTROL_CONNECTION_LOST" : "AUTOMATION_STAGE_EXCEPTION",
          "发送流程在“" + stage + "”阶段未完成：" + summary);
    }
  }

  private Map<String, Object> automationInput(
      String action, AppConfig config, ConversationTarget conversation, String taskId, String attemptId) {
    Map<String, Object> input = new HashMap<>();
    input.put("action", action);
    input.put("settings", Map.of("messageText", config.getMessageText()));
    input.put("target", Map.of(
        "query", conversation.getQuery(),
        "name", conversation.getName(),
        "identity", conversation.getIdentity()));
    input.put("taskId", taskId);
    input.put("attemptId", attemptId);
    return input;
  }

  private TaskResult evaluateTask(Page current, Map<String, Object> input) {
    return mapper.convertValue(current.evaluate(automationExpression(), input), TaskResult.class);
  }

  private TaskResult finishResult(String target, TaskResult result) {
    result.setTarget(target);
    if (!result.isOk() || (!result.isSuccess() && !"NOT_CONFIRMED".equals(result.getOutcome()))) {
      if (!"PAGE_NOT_READY".equals(result.getErrorCode())) {
        captureFailureScreenshot(target, result.getErrorCode().isBlank() ? "TARGET_FAILED" : result.getErrorCode());
      }
    }
    return result;
  }

  private void clickAtBounds(Page current, ElementBounds bounds) {
    if (!usable(bounds)) {
      throw new IllegalArgumentException("页面返回的操作坐标不可用");
    }
    current.mouse().click(bounds.getX() + bounds.getWidth() / 2, bounds.getY() + bounds.getHeight() / 2);
  }

  private boolean usable(ElementBounds bounds) {
    return bounds != null && bounds.isUsable();
  }

  private TaskResult uncertainAfterSend(
      String target, String attemptId, long clickedAtEpochMillis, TaskResult baseline,
      boolean apiAcknowledged, String reason) {
    TaskResult result = new TaskResult();
    result.setOk(true);
    result.setSuccess(true);
    result.setOutcome("UNCERTAIN");
    result.setDeliveryStatus("uncertain");
    result.setTarget(target);
    result.setAttemptId(attemptId);
    result.setClickedAtEpochMillis(clickedAtEpochMillis);
    result.setApiAcknowledged(apiAcknowledged);
    result.setReason(reason);
    result.setPhase("sending_message");
    if (baseline != null) {
      result.setBaselineMessageCount(baseline.getBaselineMessageCount());
      result.setBaselineFingerprints(baseline.getBaselineFingerprints());
      result.setBaselineMessageTimestamps(baseline.getBaselineMessageTimestamps());
      result.setCurrentChatTarget(baseline.getCurrentChatTarget());
      result.setMatchedConversationName(baseline.getMatchedConversationName());
    }
    return result;
  }

  private void insertMessageText(Page current, String text) {
    current.keyboard().insertText(text);
  }

  /** 手动发送期间强制无界面模式，并关闭用户手动打开的浏览器窗口（同一登录资料不能同时被两个浏览器占用）。 */
  public synchronized void enterManualHeadlessRun() {
    manualHeadlessRun = true;
    if (hasOpenInteractiveBrowser()) {
      logger.info("已关闭手动打开的浏览器窗口，改用无界面模式执行本次手动发送。");
      closeBrowserResources();
    }
  }

  public synchronized void exitManualHeadlessRun() {
    manualHeadlessRun = false;
  }

  boolean isManualHeadlessRun() {
    return manualHeadlessRun;
  }

  private boolean shouldRunHeadless(AppConfig config) {
    if (manualHeadlessRun) {
      return true;
    }
    if (!DesktopSession.isInteractiveDesktopAvailable()) {
      return true;
    }
    if (hasOpenInteractiveBrowser()) {
      return false;
    }
    return config.isHeadlessMode();
  }

  private boolean hasOpenInteractiveBrowser() {
    if (!interactiveBrowserRequested || context == null || !Boolean.FALSE.equals(browserHeadless)) {
      return false;
    }
    try {
      return !context.isClosed();
    } catch (RuntimeException ignored) {
      return false;
    }
  }

  private String automationExpression() {
    return "async (input) => {" + loadAutomationScript() + "\nreturn await runDouyinAutoSpark(input);\n}";
  }

  private Page ensureChatPage(boolean headless) {
    ensureBrowserContext(headless);
    List<Page> pages = context.pages();
    Page selected = page != null && !page.isClosed() && isChatPage(page) ? page : null;
    if (selected == null) {
      selected = pages.stream().filter(candidate -> !candidate.isClosed() && isChatPage(candidate)).findFirst().orElse(null);
    }
    if (selected == null) {
      selected = pages.stream().filter(candidate -> !candidate.isClosed() && isBlankPage(candidate)).findFirst().orElse(null);
    }
    if (selected == null) {
      selected = context.newPage();
    }
    page = selected;
    closeDuplicateChatPages(page, pages);
    applyViewportPolicy(page, headless);
    if (page.url() == null || !page.url().contains("/creator-micro/data/following/chat")) {
      logger.info("正在打开抖音创作者中心聊天页");
      page.navigate(CHAT_PAGE_URL, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(45000));
    }
    page.waitForLoadState(LoadState.DOMCONTENTLOADED, new Page.WaitForLoadStateOptions().setTimeout(30000));
    persistLoginSessionCookies(true);
    return page;
  }

  private boolean isChatPage(Page candidate) {
    String url = candidate.url();
    return url != null && url.contains("/creator-micro/data/following/chat");
  }

  private boolean isBlankPage(Page candidate) {
    String url = candidate.url();
    return url == null || url.isBlank() || "about:blank".equals(url) || url.startsWith("chrome://newtab");
  }

  private void closeDuplicateChatPages(Page selected, List<Page> pages) {
    int closed = 0;
    for (Page candidate : pages) {
      if (candidate == selected || candidate.isClosed() || !isChatPage(candidate)) {
        continue;
      }
      try {
        candidate.close();
        closed++;
      } catch (RuntimeException error) {
        logger.warn("清理重复聊天标签页未完成，已保留当前主聊天页。原因：" + summarizeAutomationFailure(error));
      }
    }
    if (closed > 0) {
      logger.info("已清理 " + closed + " 个程序恢复出的重复聊天标签页，仅保留当前聊天页。非聊天标签页未受影响。");
    }
  }

  private void ensureBrowserContext(boolean headless) {
    if (context != null && browserHeadless != null && browserHeadless == headless) {
      try {
        context.pages();
        installResourceBlocking(headless);
        return;
      } catch (RuntimeException error) {
        if (isControlConnectionFailure(error)) {
          invalidateBrowser("检测到浏览器控制连接已关闭，正在自动恢复。", error);
        } else {
          throw error;
        }
      }
    }
    closeBrowserResources();
    launchPersistentBrowser(headless);
  }

  /**
   * 阻断与页面结构无关的重资源，降低渲染与解码开销。
   *
   * <p>只在无界面自动发送时启用：真实页面实测跳过媒体和字体请求后页面结构不变，
   * 冷启动工作集约降 11%，加载期 CPU 约降 31%。图片和统计脚本不能盲目阻断——
   * 实测阻断统计类请求会让会话列表加载失败，阻断图片会让列表行塌陷、找不到目标。</p>
   */
  private void installResourceBlocking(boolean headless) {
    if (context == null || resourceBlockingInstalled && resourceBlockingHeadless == headless) {
      return;
    }
    try {
      context.route("**/*", route -> {
        try {
          if (shouldBlockResource(route.request().resourceType(), headless)) {
            route.abort();
          } else {
            route.resume();
          }
        } catch (RuntimeException error) {
          // 路由已被取消或页面已跳转时忽略，避免影响主流程。
          try {
            route.resume();
          } catch (RuntimeException ignored) {
            // 连接已关闭时无需处理。
          }
        }
      });
      resourceBlockingInstalled = true;
      resourceBlockingHeadless = headless;
      if (headless) {
        logger.info("已启用页面资源裁剪：跳过媒体和字体请求；页面结构与文字保持不变。");
      }
    } catch (RuntimeException error) {
      logger.warn("启用页面资源裁剪失败，将按完整页面运行：" + summarizeAutomationFailure(error));
    }
  }

  static boolean shouldBlockResource(String resourceType, boolean headless) {
    if (!headless) {
      // 手动打开的登录/聊天窗口保持完整渲染，避免用户看到异常界面。
      return false;
    }
    String type = resourceType == null ? "" : resourceType;
    return "media".equals(type) || "font".equals(type);
  }

  /**
   * 视口策略：只有无界面自动化才固定为 {@value #AUTOMATION_VIEWPORT_WIDTH}x{@value #AUTOMATION_VIEWPORT_HEIGHT}；
   * 用户手动打开的窗口保持其自身大小，页面跟随窗口重排。
   *
   * <p>选人只看完整昵称文本，页面识别用的是相对位置阈值，真实私信页在 700x500 到 1920x1080
   * 都能正确定位并切换会话，因此不存在"必须固定视口才能选对人"的问题。</p>
   */
  private void applyViewportPolicy(Page current, boolean headless) {
    if (headless) {
      current.setViewportSize(AUTOMATION_VIEWPORT_WIDTH, AUTOMATION_VIEWPORT_HEIGHT);
      return;
    }
    if (smallViewportNoted) {
      return;
    }
    try {
      Object size = current.evaluate("() => ({ w: window.innerWidth, h: window.innerHeight })");
      if (size instanceof Map<?, ?> map && map.get("w") instanceof Number width && map.get("h") instanceof Number height) {
        if (width.intValue() < MIN_VISIBLE_VIEWPORT_WIDTH || height.intValue() < MIN_VISIBLE_VIEWPORT_HEIGHT) {
          smallViewportNoted = true;
          logger.warn("当前登录窗口较小（" + width.intValue() + "x" + height.intValue()
              + "），自动发送会按窗口大小识别页面；如页面布局异常，请放大窗口或改用无界面模式。");
        }
      }
    } catch (RuntimeException ignored) {
      // 读取窗口尺寸失败不影响主流程。
    }
  }

  private void launchPersistentBrowser(boolean headless) {
    try {
      paths.ensureDirectories();
    } catch (IOException error) {
      throw new IllegalStateException("无法创建程序数据目录：" + error.getMessage(), error);
    }
    logger.info("正在准备浏览器运行环境。资料目录：" + paths.browserProfileDir());
    List<Long> owners = waitForProfileRelease();
    if (!owners.isEmpty()) {
      throw new BrowserProfileInUseException(paths.browserProfileDir(), owners, null);
    }
    if (playwright == null) {
      logger.info("正在初始化 Playwright 控制器，已跳过浏览器下载/安装检查。");
      playwright = Playwright.create(new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
      logger.info("Playwright 控制器初始化完成。");
    }
    BrowserType.LaunchPersistentContextOptions options = new BrowserType.LaunchPersistentContextOptions()
        .setHeadless(headless)
        .setTimeout(45000);
    Path bundledChrome = findBundledChrome();
    if (bundledChrome == null) {
      throw new IllegalStateException("未找到程序内置 Chromium 浏览器文件 chrome.exe，请完整解压程序包后再运行。");
    }
    options.setExecutablePath(bundledChrome);
    logger.info("正在使用程序内置 Chromium 浏览器：" + bundledChrome);
    logger.info(headless ? "正在启动服务器无界面浏览器，请稍候。" : "正在启动持久化浏览器窗口，请稍候。");
    try {
      context = playwright.chromium().launchPersistentContext(paths.browserProfileDir(), options);
    } catch (RuntimeException error) {
      List<Long> detectedOwners = BrowserProfileGuard.findOwners(paths.browserProfileDir());
      boolean profileConflict = !detectedOwners.isEmpty() || isProfileConflict(error);
      closeBrowserResources();
      if (profileConflict) {
        throw new BrowserProfileInUseException(paths.browserProfileDir(), detectedOwners, error);
      }
      throw new IllegalStateException(summarizeBrowserLaunchFailure(error), error);
    }
    browserHeadless = headless;
    context.setDefaultTimeout(15000);
    page = null;
    logger.info("浏览器已启动，登录状态目录：" + paths.browserProfileDir());
    installResourceBlocking(headless);
  }

  private List<Long> waitForProfileRelease() {
    List<Long> owners = BrowserProfileGuard.findOwners(paths.browserProfileDir());
    if (owners.isEmpty()) {
      return owners;
    }
    // 刚关闭自己的浏览器后，子进程可能还会短暂持有登录资料目录；给一段宽限时间反复确认，
    // 避免一次短暂占用就让“打开登录窗口”直接失败。
    logger.warn("检测到账号浏览器目录可能仍被进程 " + owners + " 占用，正在等待它们释放。");
    for (int attempt = 0; attempt < 8; attempt++) {
      try {
        Thread.sleep(700);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return BrowserProfileGuard.findOwners(paths.browserProfileDir());
      }
      owners = BrowserProfileGuard.findOwners(paths.browserProfileDir());
      if (owners.isEmpty()) {
        return owners;
      }
    }
    return owners;
  }

  static boolean isProfileConflict(Throwable error) {
    String message = collectMessages(error).toLowerCase();
    return message.contains("exitcode=21")
        || message.contains("exit code 21")
        || message.contains("process did exit: exitcode=21")
        || message.contains("profile in use")
        || message.contains("user data directory is already in use");
  }

  static String summarizeBrowserLaunchFailure(Throwable error) {
    String message = collectMessages(error);
    if (message.contains("Executable doesn't exist") || message.contains("Failed to launch")) {
      return "内置 Chromium 启动失败，请确认程序已完整解压，且安全软件未拦截浏览器文件。";
    }
    return "内置 Chromium 启动失败。请查看中文日志确认浏览器文件、目录权限和服务器桌面环境是否正常。";
  }

  static String summarizeAutomationFailure(Throwable error) {
    String message = collectMessages(error);
    if (isProfileConflict(error)) {
      return "账号浏览器登录目录被其他进程占用，请关闭旧实例后重试。";
    }
    if (isControlConnectionFailure(error)) {
      return "浏览器页面或控制连接已关闭，程序将在下次任务中自动重建。";
    }
    if (message.contains("Timeout")) {
      return "页面操作等待超时，已保留当前浏览器；未确认用户会按重试计划再次处理。";
    }
    return "页面自动化操作未完成，已保留当前浏览器并等待后续处理。";
  }

  static boolean isControlConnectionFailure(Throwable error) {
    String message = collectMessages(error).toLowerCase();
    return message.contains("target page, context or browser has been closed")
        || message.contains("browser has been closed")
        || message.contains("context has been closed")
        || message.contains("page has been closed")
        || message.contains("target closed")
        || message.contains("connection closed")
        || message.contains("playwright connection closed")
        || message.contains("websocket is not open")
        || message.contains("pipe closed");
  }

  private static String diagnosticDetail(String stage, Throwable error) {
    String type = error == null ? "未知异常" : error.getClass().getSimpleName();
    String detail = collectMessages(error)
        .replaceAll("https?://\\S+", "[网页地址已隐藏]")
        .replaceAll("(?i)[A-Z]:\\\\[^\\r\\n]+", "[本地路径已隐藏]")
        .replaceAll("[\\r\\n]+", " ")
        .trim();
    if (detail.length() > 500) {
      detail = detail.substring(0, 500) + "…";
    }
    return "阶段：" + stage + "；异常类型：" + type + (detail.isBlank() ? "" : "；脱敏详情：" + detail);
  }

  private static String collectMessages(Throwable error) {
    StringBuilder messages = new StringBuilder();
    Throwable current = error;
    while (current != null) {
      if (current.getMessage() != null) {
        messages.append(current.getMessage()).append('\n');
      }
      current = current.getCause();
    }
    return messages.toString();
  }

  private Path findBundledChrome() {
    String appDir = System.getProperty("jpackage.app-path");
    List<Path> roots = new java.util.ArrayList<>();
    if (appDir != null && !appDir.isBlank()) {
      Path appPath = Path.of(appDir).toAbsolutePath();
      roots.add(Files.isDirectory(appPath) ? appPath : appPath.getParent());
    }
    ProcessHandle.current().info().command().ifPresent(command -> {
      Path commandPath = Path.of(command).toAbsolutePath();
      roots.add(Files.isDirectory(commandPath) ? commandPath : commandPath.getParent());
    });
    roots.add(Path.of("").toAbsolutePath());

    for (Path root : roots) {
      Path chrome = findBundledChrome(root, logger);
      if (chrome != null) {
        return chrome;
      }
    }
    return null;
  }

  static Path findBundledChrome(Path searchRoot, ChineseLogger logger) {
    if (searchRoot == null) {
      return null;
    }
    List<Path> candidates = List.of(searchRoot.resolve("browsers"), searchRoot.resolve("app").resolve("browsers"));
    for (Path bundledBrowsers : candidates) {
      if (!Files.isDirectory(bundledBrowsers)) {
        continue;
      }
      try (var stream = Files.walk(bundledBrowsers, 6)) {
        Path chrome = stream
            .filter(path -> path.getFileName() != null && "chrome.exe".equalsIgnoreCase(path.getFileName().toString()))
            .findFirst()
            .orElse(null);
        if (chrome != null) {
          return chrome;
        }
      } catch (IOException error) {
        if (logger != null) {
          logger.warn("查找内置 Chromium 浏览器失败：" + error.getMessage());
        }
      }
    }
    return null;
  }

  private String loadAutomationScript() {
    if (automationScript != null) {
      return automationScript;
    }
    try (InputStream input = ChatAutomator.class.getResourceAsStream("/content-automation.js")) {
      if (input == null) {
        throw new IllegalStateException("自动化脚本资源不存在");
      }
      automationScript = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      return automationScript;
    } catch (IOException error) {
      throw new IllegalStateException("读取自动化脚本失败：" + error.getMessage(), error);
    }
  }

  private void captureFailureScreenshot(String target, String code) {
    try {
      if (page == null || page.isClosed()) {
        return;
      }
      paths.ensureDirectories();
      String safeTarget = target == null || target.isBlank() ? "未知目标" : target.replaceAll("[\\\\/:*?\"<>|]", "_");
      Path screenshot = paths.screenshotDir().resolve(SCREENSHOT_TIME.format(LocalDateTime.now()) + "-" + safeTarget + "-" + code + ".png");
      page.screenshot(new Page.ScreenshotOptions().setPath(screenshot).setFullPage(true));
      logger.warn("已保存失败截图：" + screenshot);
    } catch (RuntimeException | IOException error) {
      logger.warn("保存失败截图时发生问题：" + error.getMessage());
    }
  }

  private void invalidateBrowser(String message, RuntimeException error) {
    logger.warn(message + " 原因：" + summarizeAutomationFailure(error));
    closeBrowserResources();
  }

  @Override
  public synchronized void close() {
    closeBrowserResources();
  }

  private void closeBrowserResources() {
    if (context != null) {
      persistLoginSessionCookies(false);
      try {
        context.close();
      } catch (RuntimeException ignored) {
        // 关闭浏览器失败不阻断程序退出。
      }
      context = null;
    }
    page = null;
    if (playwright != null) {
      try {
        playwright.close();
      } catch (RuntimeException ignored) {
        // 关闭 Playwright 失败不阻断程序退出。
      }
      playwright = null;
    }
    browserHeadless = null;
    interactiveBrowserRequested = false;
    resourceBlockingInstalled = false;
    resourceBlockingHeadless = false;
    smallViewportNoted = false;
  }

  private void persistLoginSessionCookies(boolean writeLog) {
    if (context == null || context.isClosed()) {
      return;
    }
    try {
      var durableCookies = BrowserLoginPersistence.createDurableDouyinCookies(
          context.cookies(List.of(CHAT_PAGE_URL)), Instant.now());
      if (durableCookies.isEmpty()) {
        return;
      }
      context.addCookies(durableCookies);
      if (writeLog) {
        logger.info("已将当前抖音登录会话写入持久化浏览器资料，可在程序重启后继续使用。");
      }
    } catch (RuntimeException error) {
      if (writeLog) {
        logger.warn("本次登录状态持久化未完成，将在下一轮自动重试。");
      }
    }
  }
}
