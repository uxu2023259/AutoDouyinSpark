package awa.uxu.douyin.autospark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoRunnerTest {
  @TempDir
  Path tempDir;

  @Test
  void processesAllExactNameMatchesAndReportsRemainingTargetsAccurately() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("逐项处理", List.of("张三", "查无此人", "重名", "李四"));
    ChineseLogger logger = logger("逐项处理日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("逐项处理浏览器")));

    try (AutoRunner runner = new AutoRunner(store, automator, logger, afterConfiguredTime())) {
      runner.runDailyCycle();
      runner.runDailyCycle();
    }

    assertEquals(List.of("张三", "重名", "重名", "李四"), automator.sentTargets);
    SendState state = store.loadState();
    assertEquals("SENT", state.getDailyTargets().get("张三").getStatus());
    assertEquals("NOT_FOUND", state.getDailyTargets().get("查无此人").getStatus());
    assertEquals("SENT", state.getDailyTargets().get("重名").getStatus());
    assertEquals("SENT", state.getDailyTargets().get("李四").getStatus());
    // 仍有待确认目标且下次重试在 5 分钟内：保留浏览器，避免每次重试都冷启动 Chromium。
    assertEquals(0, automator.automaticCycleCloseCount);
    assertTrue(logs.stream().anyMatch(line -> line.contains("保留当前自动化浏览器")));
    assertTrue(logs.stream().anyMatch(line -> line.contains("名单仍有待确认用户")));
    assertTrue(logs.stream().anyMatch(line -> line.contains("将逐个尝试发送以覆盖名单目标")));
    assertFalse(logs.stream().anyMatch(line -> line.contains("今日名单全部发送成功")));
  }

  @Test
  void keepsBrowserWarmOnlyWhenTheNextAttemptIsCloseAndClosesAfterTheListCompletes() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("暖浏览器", List.of("张三", "查无此人"));
    ChineseLogger logger = logger("暖浏览器日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("暖浏览器浏览器")));
    MutableClock clock = new MutableClock(LocalDate.now().atTime(16, 30).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());

    try (AutoRunner runner = new AutoRunner(store, automator, logger, clock)) {
      runner.runDailyCycle();
      assertEquals("NOT_FOUND", store.loadState().getDailyTargets().get("查无此人").getStatus());
      assertEquals(0, automator.automaticCycleCloseCount, "1 分钟后就要重试时不应关闭浏览器");

      clock.advance(Duration.ofMinutes(2));
      automator.missingTargetAvailable = true;
      runner.runDailyCycle();
    }

    assertTrue(store.loadState().hasConfirmedAll(List.of("张三", "查无此人")));
    assertEquals(1, automator.automaticCycleCloseCount, "名单全部确认后必须释放浏览器");
  }

  @Test
  void keepsBrowserWarmDecisionFollowsRetryBackoff() throws Exception {
    ConfigStore store = store("暖浏览器边界", List.of("张三", "查无此人"));
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("暖浏览器边界浏览器")));
    ZoneId zone = ZoneId.systemDefault();
    java.time.LocalDateTime now = java.time.LocalDateTime.now(zone).withNano(0);
    MutableClock clock = new MutableClock(now.atZone(zone).toInstant(), zone);

    try (AutoRunner runner = new AutoRunner(store, automator, logger("暖浏览器边界日志", new ArrayList<>()), clock)) {
      AppConfig config = store.loadConfig();
      SendState state = SendState.defaults();
      state.setDailyDate(now.toLocalDate());
      state.beginAttempt("张三", now);
      state.recordResult("张三", "SENT", "", now);

      state.beginAttempt("查无此人", now);
      state.recordResult("查无此人", "NOT_FOUND", "", now);
      assertTrue(runner.shouldKeepBrowserWarm(config, state), "1 分钟后重试应保留浏览器");

      for (int attempt = 0; attempt < 5; attempt++) {
        state.beginAttempt("查无此人", now);
        state.recordResult("查无此人", "NOT_FOUND", "", now);
      }
      assertFalse(runner.shouldKeepBrowserWarm(config, state), "退避到 32 分钟后应关闭浏览器");

      state.setBlockedReason("需要人工处理");
      assertFalse(runner.shouldKeepBrowserWarm(config, state), "人工暂停时必须关闭浏览器");
    }
  }

  @Test
  void retriesUnconfirmedUsersUntilConfirmedAndNeverRepeatsConfirmedUsers() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("持续重试", List.of("张三", "查无此人"));
    ChineseLogger logger = logger("持续重试日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("持续重试浏览器")));
    MutableClock clock = new MutableClock(LocalDate.now().atTime(16, 30).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());

    try (AutoRunner runner = new AutoRunner(store, automator, logger, clock)) {
      runner.runDailyCycle();
      assertEquals(List.of("张三"), automator.sentTargets);
      assertEquals("NOT_FOUND", store.loadState().getDailyTargets().get("查无此人").getStatus());

      clock.advance(Duration.ofMinutes(2));
      automator.missingTargetAvailable = true;
      runner.runDailyCycle();
    }

    assertEquals(List.of("张三", "查无此人"), automator.sentTargets);
    SendState state = store.loadState();
    assertTrue(state.hasConfirmedAll(List.of("张三", "查无此人")));
    assertTrue(logs.stream().anyMatch(line -> line.contains("今日名单全部发送成功：2/2")));
  }

  @Test
  void accountLevelBlockStopsTheListAndLeavesRemainingUsersPending() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("安全暂停", List.of("张三", "李四"));
    ChineseLogger logger = logger("安全暂停日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("安全暂停浏览器")));
    automator.blockTarget = "张三";

    try (AutoRunner runner = new AutoRunner(store, automator, logger, afterConfiguredTime())) {
      runner.runDailyCycle();
    }

    SendState state = store.loadState();
    assertEquals("PAUSED", state.getDailyTargets().get("张三").getStatus());
    assertFalse(state.isConfirmed("李四"));
    assertTrue(state.getBlockedReason().contains("安全验证"));
    assertTrue(logs.stream().anyMatch(line -> line.contains("待确认 2 位")));
    assertFalse(logs.stream().anyMatch(line -> line.contains("今日名单全部发送成功")));
    assertEquals(1, automator.automaticCycleCloseCount);
  }

  @Test
  void manualRunSendsEveryTargetOnceEvenWhenConfirmedTodayAndBeforeScheduledTime() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("手动发送", List.of("张三", "查无此人"));
    ChineseLogger logger = logger("手动发送日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("手动发送浏览器")));
    ZoneId zone = ZoneId.systemDefault();
    MutableClock clock = new MutableClock(LocalDate.now().atTime(9, 0).atZone(zone).toInstant(), zone);

    SendState state = store.loadState();
    state.beginAttempt("张三", LocalDateTime.now().withNano(0));
    state.recordResult("张三", "SENT", "今天早些时候已确认", LocalDateTime.now().withNano(0));
    store.saveState(state);

    try (AutoRunner runner = new AutoRunner(store, automator, logger, clock)) {
      runner.runManualCycle();
    }

    // 张三今日已确认、且当前时间早于 16:00，手动发送仍然各尝试一次。
    assertEquals(List.of("张三", "查无此人"), automator.attemptedTargets);
    assertEquals(List.of("张三"), automator.sentTargets);
    assertTrue(automator.manualHeadlessEntered, "手动发送必须切到无界面模式");
    assertFalse(automator.isManualHeadlessRun(), "手动发送结束后必须退出无界面强制模式");
    SendState after = store.loadState();
    assertEquals("SENT", after.getDailyTargets().get("张三").getStatus());
    assertEquals("NOT_FOUND", after.getDailyTargets().get("查无此人").getStatus());
    assertTrue(logs.stream().anyMatch(line -> line.contains("开始手动发送") && line.contains("忽略每日发送时间")));
  }

  @Test
  void manualRunRefusesWhenTheAccountNeedsHumanAction() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("手动发送暂停", List.of("张三"));
    ChineseLogger logger = logger("手动发送暂停日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("手动发送暂停浏览器")));

    SendState state = store.loadState();
    state.setBlockedReason("页面要求人工完成安全验证");
    store.saveState(state);

    try (AutoRunner runner = new AutoRunner(store, automator, logger, afterConfiguredTime())) {
      runner.runManualCycle();
    }

    assertTrue(automator.sentTargets.isEmpty(), "人工暂停时不得发送");
    assertFalse(automator.manualHeadlessEntered, "被拒绝时不应切换模式");
    assertTrue(logs.stream().anyMatch(line -> line.contains("手动发送未执行") && line.contains("人工暂停")));
  }

  @Test
  void manualRunRefusesWhenTheTargetListIsEmpty() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("手动发送空名单", List.of());
    ChineseLogger logger = logger("手动发送空名单日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("手动发送空名单浏览器")));

    try (AutoRunner runner = new AutoRunner(store, automator, logger, afterConfiguredTime())) {
      runner.runManualCycle();
    }

    assertTrue(automator.sentTargets.isEmpty());
    assertTrue(logs.stream().anyMatch(line -> line.contains("名单为空")));
  }

  @Test
  void loginWindowRequestPreemptsTheRunningCycleAfterTheCurrentTarget() throws Exception {
    List<String> logs = new ArrayList<>();
    ConfigStore store = store("登录窗口抢占", List.of("张三", "李四", "王五"));
    ChineseLogger logger = logger("登录窗口抢占日志", logs);
    FakeAutomator automator = new FakeAutomator(new AccountPaths(tempDir.resolve("登录窗口抢占浏览器")));

    try (AutoRunner runner = new AutoRunner(store, automator, logger, afterConfiguredTime())) {
      runner.runManualCycleOnce();
      assertTrue(automator.enteredSecondTarget.await(5, TimeUnit.SECONDS), "应进入第二位用户");

      runner.openBrowserForLogin();
      assertTrue(runner.isLoginWindowRequested(), "点击后应立即登记登录窗口请求");

      automator.releaseSecondTarget.countDown();
      assertTrue(automator.loginOpened.await(10, TimeUnit.SECONDS),
          "当前用户处理结束后应立即打开登录窗口，不再等待剩余名单");
      assertFalse(runner.isLoginWindowRequested(), "登录任务执行后应清除请求标记");
    }

    assertEquals(List.of("张三", "李四"), automator.attemptedTargets,
        "登录请求后不应再开始下一位用户");
    assertEquals(1, automator.loginOpenCount);
    assertTrue(automator.loginOpenedAfterManualModeExited, "打开登录窗口前必须先退出无界面强制模式");
    assertTrue(logs.stream().anyMatch(line -> line.contains("已中止用户") && line.contains("李四")),
        "应记录因登录窗口请求而中止当前目标");
  }

  private ConfigStore store(String name, List<String> targets) throws Exception {
    ConfigStore store = new ConfigStore(new AccountPaths(tempDir.resolve(name)));
    AppConfig config = AppConfig.defaults();
    config.setDailyTime("16:00");
    config.setTargets(targets);
    store.saveConfig(config);
    return store;
  }

  private ChineseLogger logger(String name, List<String> lines) {
    ChineseLogger logger = new ChineseLogger(new AppPaths(tempDir.resolve(name)));
    logger.addListener(lines::add);
    return logger;
  }

  private Clock afterConfiguredTime() {
    ZoneId zone = ZoneId.systemDefault();
    return Clock.fixed(LocalDate.now().atTime(16, 30).atZone(zone).toInstant(), zone);
  }

  private static final class FakeAutomator extends ChatAutomator {
    private final List<String> sentTargets = new ArrayList<>();
    private final List<String> attemptedTargets = new ArrayList<>();
    private final java.util.concurrent.CountDownLatch enteredSecondTarget = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.CountDownLatch releaseSecondTarget = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.CountDownLatch loginOpened = new java.util.concurrent.CountDownLatch(1);
    private String blockTarget = "";
    private int automaticCycleCloseCount;
    private boolean missingTargetAvailable;
    private boolean manualHeadlessEntered;
    private volatile int loginOpenCount;
    private volatile boolean loginOpenedAfterManualModeExited;

    private FakeAutomator(AccountPaths paths) {
      super(paths, new ChineseLogger(new AppPaths(paths.accountDir().resolve("logs"))));
    }

    @Override
    public synchronized void openBrowserForLogin() {
      loginOpenedAfterManualModeExited = !isManualHeadlessRun();
      loginOpenCount++;
      loginOpened.countDown();
    }

    @Override
    public synchronized void enterManualHeadlessRun() {
      manualHeadlessEntered = true;
      super.enterManualHeadlessRun();
    }

    @Override
    public synchronized ConversationDiscoveryResult discoverConversations(AppConfig config, String target, String taskId) {
      attemptedTargets.add(target);
      if ("李四".equals(target)) {
        enteredSecondTarget.countDown();
        try {
          releaseSecondTarget.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
          Thread.currentThread().interrupt();
        }
      }
      if ("查无此人".equals(target) && !missingTargetAvailable) {
        return ConversationDiscoveryResult.failed("TARGET_NOT_FOUND", "未找到完全同名会话");
      }
      ConversationDiscoveryResult result = new ConversationDiscoveryResult();
      result.setOk(true);
      int matches = "重名".equals(target) ? 2 : 1;
      List<ConversationTarget> conversations = new ArrayList<>();
      for (int index = 0; index < matches; index++) {
        ConversationTarget conversation = new ConversationTarget();
        conversation.setQuery(target);
        conversation.setName(target);
        conversation.setIdentity("id-" + target + "-" + index);
        conversations.add(conversation);
      }
      result.setConversations(conversations);
      return result;
    }

    @Override
    public synchronized TaskResult sendMessage(AppConfig config, ConversationTarget conversation, String taskId) {
      sentTargets.add(conversation.displayName());
      if (conversation.displayName().equals(blockTarget)) {
        TaskResult blocked = TaskResult.failed(conversation.displayName(), "SECURITY_CHECK_REQUIRED", "页面要求人工完成安全验证");
        blocked.setOutcome("BLOCKED");
        blocked.setSecurityPrompt("需要完成安全验证");
        return blocked;
      }
      TaskResult sent = new TaskResult();
      sent.setOk(true);
      sent.setSuccess(true);
      sent.setOutcome("CONFIRMED");
      sent.setDeliveryStatus("confirmed");
      sent.setTarget(conversation.displayName());
      sent.setReason("已确认");
      return sent;
    }

    @Override
    public synchronized void keepLoginSessionDurable() {}

    @Override
    public synchronized void closeAfterAutomaticCycle() {
      automaticCycleCloseCount++;
    }

    @Override
    public synchronized void close() {}
  }

  private static final class MutableClock extends Clock {
    private Instant instant;
    private final ZoneId zone;

    private MutableClock(Instant instant, ZoneId zone) {
      this.instant = instant;
      this.zone = zone;
    }

    private void advance(Duration duration) {
      instant = instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return new MutableClock(instant, zone);
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
