package awa.uxu.douyin.autospark;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class AutoRunner implements AutoCloseable {
  private static final Duration BROWSER_WARM_WINDOW = Duration.ofMinutes(5);
  private static final java.time.format.DateTimeFormatter RETRY_TIME_FORMAT =
      java.time.format.DateTimeFormatter.ofPattern("HH:mm");
  private final ConfigStore store;
  private final ChatAutomator automator;
  private final ChineseLogger logger;
  private final DailySendPlanner planner;
  private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "抖音自动续火花-调度器"));
  private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> daemon(r, "抖音自动续火花-执行器"));
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicBoolean cycleQueued = new AtomicBoolean(false);
  private final AtomicBoolean loginMaintenanceQueued = new AtomicBoolean(false);
  private final AtomicBoolean loginWindowRequested = new AtomicBoolean(false);
  private final Deque<TaskResult> recentResults = new ArrayDeque<>();

  public AutoRunner(ConfigStore store, ChatAutomator automator, ChineseLogger logger) {
    this(store, automator, logger, Clock.systemDefaultZone());
  }

  AutoRunner(ConfigStore store, ChatAutomator automator, ChineseLogger logger, Clock clock) {
    this.store = store;
    this.automator = automator;
    this.logger = logger;
    planner = new DailySendPlanner(clock);
  }

  public void start() {
    start(2);
  }

  public void start(long initialDelaySeconds) {
    scheduler.scheduleWithFixedDelay(this::scheduledTick, Math.max(1, initialDelaySeconds), 5, TimeUnit.SECONDS);
    scheduler.scheduleWithFixedDelay(this::scheduleLoginMaintenance, 15, 15, TimeUnit.SECONDS);
    logger.info("每日自动发送已启动；按名单逐项处理，直到每位用户都获得确认结果。未确认目标会持久化并继续重试。");
  }

  public void resumeAutomaticWork() {
    worker.submit(() -> {
      try {
        SendState state = store.loadState();
        if (state.getBlockedReason().isBlank()) {
          logger.info("当前账号没有需要解除的人工暂停。");
          return;
        }
        String reason = state.getBlockedReason();
        state.setBlockedReason("");
        store.saveState(state);
        logger.info("已解除账号暂停（此前原因：“ + reason + ”）；未确认用户会按重试计划继续处理，结果不确定时可能重复发送。");
      } catch (IOException error) {
        logger.exception("解除账号暂停失败", error);
      }
    });
  }

  public void openBrowserForLogin() {
    boolean busy = running.get();
    // 先登记请求：正在处理名单的循环会在当前用户处理完后立即让出，不再继续后面的用户。
    loginWindowRequested.set(true);
    logger.info("已收到打开登录/聊天页请求，正在启动内置浏览器，请稍候。"
        + (busy ? "当前名单处理会在手上这位用户结束后立即让出（通常十几秒内），随后打开登录窗口。" : ""));
    worker.submit(() -> {
      try {
        loginWindowRequested.set(false);
        if (!DesktopSession.isInteractiveDesktopAvailable()) {
          logger.warn("当前没有可交互桌面会话，无法打开登录窗口；后台自动任务仍会使用无界面浏览器运行。");
          return;
        }
        automator.openBrowserForLogin();
      } catch (BrowserProfileInUseException error) {
        logger.warn(error.getMessage());
      } catch (RuntimeException error) {
        logger.exception("打开浏览器失败", error);
      } finally {
        loginWindowRequested.set(false);
      }
    });
  }

  boolean isLoginWindowRequested() {
    return loginWindowRequested.get();
  }

  public List<TaskResult> recentResults() {
    synchronized (recentResults) {
      return new ArrayList<>(recentResults);
    }
  }

  /**
   * 手动发送一次：强制无界面模式，对名单中每位用户各尝试一次。
   *
   * <p>豁免的限制：每日发送时间、今日已确认状态、重试退避。<br>
   * 不豁免的限制：账号处于人工暂停（登录失效/安全验证/资料被占用）时拒绝执行，
   * 因为此时发送大概率失败并可能加重风控。</p>
   */
  public void runManualCycleOnce() {
    worker.submit(() -> {
      try {
        runManualCycle();
      } catch (Exception error) {
        logger.exception("手动发送任务中断", error);
      }
    });
  }

  void runManualCycle() {
    if (!running.compareAndSet(false, true)) {
      logger.warn("当前正在处理名单，本次手动发送未执行；请等当前任务结束再点一次。");
      return;
    }
    AppConfig config = null;
    try {
      config = store.loadConfig();
      SendState state = store.loadState();
      if (state.rollOverIfNeeded(planner.now().toLocalDate())) {
        store.saveState(state);
      }
      if (config.getTargets().isEmpty()) {
        logger.warn("手动发送未执行：名单为空，请先填写指定用户并保存。");
        return;
      }
      if (!state.getBlockedReason().isBlank()) {
        logger.warn("手动发送未执行：账号处于人工暂停（" + state.getBlockedReason()
            + "）。请先登录或完成验证，再点击“解除人工暂停”。");
        return;
      }
      if (!config.isEnabled()) {
        logger.info("当前账号的每日自动发送已停用；本次手动发送仍按点击执行一次。");
      }
      logger.info("开始手动发送：以无界面模式对名单 " + config.getTargets().size()
          + " 位用户各尝试一次，忽略每日发送时间、今日确认状态与重试退避。");
      automator.enterManualHeadlessRun();
      for (String target : config.getTargets()) {
        if (loginWindowRequested.get()) {
          logger.info("收到打开登录/聊天页请求，本次手动发送提前结束；剩余用户保持待确认，即将打开登录窗口。");
          break;
        }
        state = store.loadState();
        if (state.rollOverIfNeeded(planner.now().toLocalDate())) {
          store.saveState(state);
        }
        if (!state.getBlockedReason().isBlank()) {
          break;
        }
        state.beginAttempt(target, planner.now());
        store.saveState(state);
        TaskResult result = processTarget(config, target);
        addRecent(result);
        state = store.loadState();
        if (result.isSkipped()) {
          logger.info("收到打开登录/聊天页请求，已中止用户“" + target + "”的发送准备；该用户保持待确认，即将打开登录窗口。");
          break;
        }
        String resultStatus = resultStatus(result);
        if (result.isBlocked() || isAccountLevelBlock(result.getErrorCode())) {
          resultStatus = "PAUSED";
          String reason = nonEmpty(result.getSecurityPrompt(), result.getReason(), result.getErrorDetail(), "页面需要人工处理");
          state.setBlockedReason(reason);
        }
        state.recordResult(target, resultStatus, resultDetail(result), planner.now());
        store.saveState(state);
        logTargetResult(target, result, resultStatus, state);
        if ("PAUSED".equals(resultStatus)) {
          break;
        }
      }
      state = store.loadState();
      logDailySummary(config, state, !state.getBlockedReason().isBlank());
    } catch (Exception error) {
      logger.exception("手动发送任务中断", error);
    } finally {
      automator.exitManualHeadlessRun();
      try {
        releaseBrowserAfterCycle();
      } catch (RuntimeException error) {
        logger.warn("关闭手动发送浏览器时遇到问题：" + error.getMessage());
      }
      running.set(false);
    }
  }

  public boolean isRunning() {
    return running.get();
  }

  DailySendPlanner planner() {
    return planner;
  }

  private void scheduledTick() {
    try {
      AppConfig config = store.loadConfig();
      SendState state = store.loadState();
      if (state.rollOverIfNeeded(planner.now().toLocalDate())) {
        store.saveState(state);
      }
      if (!config.isEnabled() || !state.getBlockedReason().isBlank()) return;
      if (loginWindowRequested.get()) return;
      if (!planner.pendingTargets(config, state).isEmpty()) queueDailyCycle();
    } catch (Exception error) {
      logger.exception("每日发送计划检查失败", error);
    }
  }

  private void queueDailyCycle() {
    if (!cycleQueued.compareAndSet(false, true)) return;
    try {
      worker.submit(() -> {
        try {
          runDailyCycle();
        } finally {
          cycleQueued.set(false);
        }
      });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
      cycleQueued.set(false);
    }
  }

  void runDailyCycle() {
    if (!running.compareAndSet(false, true)) return;
    try {
      AppConfig config = store.loadConfig();
      SendState state = store.loadState();
      if (state.rollOverIfNeeded(planner.now().toLocalDate())) {
        store.saveState(state);
      }
      if (!config.isEnabled()) {
        logger.info("当前账号已停用，本次每日发送不执行。");
        return;
      }
      if (!state.getBlockedReason().isBlank()) {
        logger.warn("当前账号处于人工暂停状态，未处理的目标保持待发送：" + state.getBlockedReason());
        logDailySummary(config, state, true);
        return;
      }
      List<String> pending = planner.pendingTargets(config, state);
      if (pending.isEmpty()) return;

      logger.info("开始名单处理：每日计划时间 " + config.getDailyTime() + "，名单 " + config.getTargets().size()
          + " 位，本轮待确认 " + pending.size() + " 位。");
      LocalDate runDate = planner.now().toLocalDate();
      for (String target : pending) {
        if (loginWindowRequested.get()) {
          logger.info("收到打开登录/聊天页请求，本轮名单处理提前结束；剩余用户保持待确认，即将打开登录窗口。");
          break;
        }
        if (!planner.now().toLocalDate().equals(runDate)) {
          logger.info("当前发送跨过本地午夜，今日任务停止；新的一天会在设定时间重新处理名单。");
          break;
        }
        if (!store.loadConfig().isEnabled()) {
          logger.info("当前账号在名单处理中被停用，剩余用户保持待处理。");
          break;
        }
        state = store.loadState();
        if (state.rollOverIfNeeded(planner.now().toLocalDate())) {
          store.saveState(state);
        }
        if (!state.getBlockedReason().isBlank()) break;
        if (state.isConfirmed(target)) continue;

        state.beginAttempt(target, planner.now());
        store.saveState(state);
        TaskResult result = processTarget(config, target);
        addRecent(result);
        state = store.loadState();
        if (result.isSkipped()) {
          logger.info("收到打开登录/聊天页请求，已中止用户“" + target + "”的发送准备；该用户保持待确认，即将打开登录窗口。");
          break;
        }
        String resultStatus = resultStatus(result);
        if (result.isBlocked() || isAccountLevelBlock(result.getErrorCode())) {
          resultStatus = "PAUSED";
          String reason = nonEmpty(result.getSecurityPrompt(), result.getReason(), result.getErrorDetail(), "页面需要人工处理");
          state.setBlockedReason(reason);
        }
        state.recordResult(target, resultStatus, resultDetail(result), planner.now());
        store.saveState(state);
        logTargetResult(target, result, resultStatus, state);
        if ("PAUSED".equals(resultStatus)) break;
      }
      state = store.loadState();
      logDailySummary(config, state, !state.getBlockedReason().isBlank());
    } catch (Exception error) {
      logger.exception("每日发送任务中断", error);
      try {
        SendState state = store.loadState();
        logDailySummary(store.loadConfig(), state, !state.getBlockedReason().isBlank());
      } catch (Exception statusError) {
        logger.exception("读取中断后的每日发送状态失败", statusError);
      }
    } finally {
      try {
        releaseBrowserAfterCycle();
      } catch (RuntimeException error) {
        logger.warn("关闭每日自动化浏览器时遇到问题：" + error.getMessage());
      }
      running.set(false);
    }
  }

  /**
   * 名单处理结束后决定关闭还是保留自动化浏览器。
   *
   * <p>关闭后下一次重试需要重新启动 Chromium 并重新加载页面，单次冷启动约 3 秒挂钟时间和数秒 CPU；
   * 若下一次重试就在最近几分钟内，保留浏览器更省资源。没确认完的目标最终仍会关闭浏览器。</p>
   */
  private void releaseBrowserAfterCycle() {
    AppConfig config;
    SendState state;
    try {
      config = store.loadConfig();
      state = store.loadState();
    } catch (Exception error) {
      automator.closeAfterAutomaticCycle();
      return;
    }
    if (shouldKeepBrowserWarm(config, state)) {
      String next = planner.nextAttemptAt(nextPendingTarget(config, state), state)
          .format(RETRY_TIME_FORMAT);
      logger.info("下一次尝试预计在 " + next + " 前，保留当前自动化浏览器以避免重复冷启动；"
          + "待确认目标全部处理完或间隔变长后会自动关闭。");
      return;
    }
    automator.closeAfterAutomaticCycle();
  }

  boolean shouldKeepBrowserWarm(AppConfig config, SendState state) {
    if (!config.isEnabled() || !state.getBlockedReason().isBlank() || config.getTargets().isEmpty()) {
      return false;
    }
    if (state.hasConfirmedAll(config.getTargets())) {
      return false;
    }
    String nextPending = nextPendingTarget(config, state);
    if (nextPending == null) {
      return false;
    }
    LocalDateTime nextAttempt = planner.nextAttemptAt(nextPending, state);
    return !Duration.between(planner.now(), nextAttempt).minus(BROWSER_WARM_WINDOW).isPositive();
  }

  private String nextPendingTarget(AppConfig config, SendState state) {
    String next = null;
    LocalDateTime earliest = null;
    for (String target : config.getTargets()) {
      if (state.isConfirmed(target)) {
        continue;
      }
      LocalDateTime attempt = planner.nextAttemptAt(target, state);
      if (earliest == null || attempt.isBefore(earliest)) {
        earliest = attempt;
        next = target;
      }
    }
    return next;
  }

  private TaskResult processTarget(AppConfig config, String target) {
    ConversationDiscoveryResult discovery;
    try {
      logger.info("正在查找指定用户“" + target + "”的完全同名会话。");
      discovery = automator.discoverConversations(config, target, taskId("查找用户"));
    } catch (BrowserProfileInUseException error) {
      return TaskResult.failed(target, "BROWSER_PROFILE_IN_USE", error.getMessage());
    }
    if (!discovery.isOk()) {
      return TaskResult.failed(target, discovery.getErrorCode(), discovery.getReason());
    }
    List<ConversationTarget> matches = exactMatches(target, discovery.getConversations());
    if (matches.isEmpty()) {
      return TaskResult.failed(target, "TARGET_NOT_FOUND", "会话列表中没有完全同名的用户");
    }
    if (matches.size() > 1) {
      logger.warn("指定用户“" + target + "”有 " + matches.size()
          + " 个完全同名且身份不同的会话，将逐个尝试发送以覆盖名单目标；结果不确定时可能重复发送。");
    }

    TaskResult firstUnconfirmed = null;
    TaskResult lastConfirmed = null;
    for (ConversationTarget conversation : matches) {
      if (loginWindowRequested.get()) {
        // 用户要打开登录窗口：不要再开始一次可能耗时数十秒的发送流程，先把窗口让出来。
        return TaskResult.skipped(target, "已收到打开登录/聊天页请求，暂停发送以便尽快打开登录窗口");
      }
      try {
        TaskResult result = automator.sendMessage(config, conversation, taskId("发送消息"));
        if (result.isBlocked() || isAccountLevelBlock(result.getErrorCode())) {
          return result;
        }
        if (result.isConfirmed()) {
          lastConfirmed = result;
        } else if (firstUnconfirmed == null || (!firstUnconfirmed.isUncertain() && result.isUncertain())) {
          firstUnconfirmed = result;
        }
      } catch (BrowserProfileInUseException error) {
        return TaskResult.failed(target, "BROWSER_PROFILE_IN_USE", error.getMessage());
      }
    }
    return firstUnconfirmed == null ? lastConfirmed : firstUnconfirmed;
  }

  private List<ConversationTarget> exactMatches(String target, List<ConversationTarget> conversations) {
    List<ConversationTarget> matches = new ArrayList<>();
    Set<String> seenIdentities = new HashSet<>();
    String targetKey = TargetNames.key(target);
    for (ConversationTarget conversation : conversations) {
      if (!targetKey.equals(TargetNames.key(conversation.displayName()))) continue;
      String identity = conversation.getIdentity().strip();
      if (!identity.isBlank() && !seenIdentities.add(identity)) continue;
      conversation.setQuery(target);
      matches.add(conversation);
    }
    return matches;
  }

  private String resultStatus(TaskResult result) {
    if (result.isConfirmed()) return "SENT";
    if (result.isUncertain()) return "UNCERTAIN";
    if ("TARGET_NOT_FOUND".equals(result.getErrorCode())) return "NOT_FOUND";
    if ("TARGET_AMBIGUOUS".equals(result.getErrorCode())) return "AMBIGUOUS";
    if (result.isBlocked() || isAccountLevelBlock(result.getErrorCode())) return "PAUSED";
    return "NOT_SENT";
  }

  private boolean isAccountLevelBlock(String errorCode) {
    return List.of("LOGIN_REQUIRED", "SECURITY_CHECK_REQUIRED", "BROWSER_PROFILE_IN_USE").contains(errorCode);
  }

  private String resultDetail(TaskResult result) {
    return nonEmpty(result.getReason(), result.getErrorDetail(), result.getSecurityPrompt(), result.getOutcome());
  }

  private void logTargetResult(String target, TaskResult result, String status, SendState state) {
    if ("SENT".equals(status)) {
      logger.info("用户“" + target + "”已发送并确认。");
    } else if ("PAUSED".equals(status)) {
      logger.warn("用户“" + target + "”处理后账号进入人工暂停，已停止后续目标。");
    } else {
      DailyTargetResult recorded = state.getDailyTargets().get(TargetNames.key(target));
      String retryAt = planner.nextAttemptAt(target, state).toLocalTime().toString();
      String duplicateNote = "UNCERTAIN".equals(status) ? "上次可能已经送达，重试可能造成重复消息。" : "";
      logger.warn("用户“" + target + "”本次未确认（" + status + "，第 "
          + (recorded == null ? 1 : recorded.getAttemptCount()) + " 次）；本轮继续处理其他用户，预计 "
          + retryAt + " 再试。" + duplicateNote + "详情：" + resultDetail(result));
    }
  }

  private void logDailySummary(AppConfig config, SendState state, boolean paused) {
    List<String> targets = config.getTargets();
    int total = targets.size();
    int sent = state.confirmedCount(targets);
    int uncertain = 0;
    int ambiguous = 0;
    int notFound = 0;
    int failed = 0;
    int pausedTargets = 0;
    for (String target : targets) {
      DailyTargetResult result = state.getDailyTargets().get(TargetNames.key(target));
      if (result == null) continue;
      switch (result.getStatus()) {
        case "UNCERTAIN", "PROCESSING", "MIGRATED_SENT" -> uncertain++;
        case "AMBIGUOUS" -> ambiguous++;
        case "NOT_FOUND" -> notFound++;
        case "PAUSED" -> pausedTargets++;
        default -> failed++;
      }
    }
    int awaitingConfirmation = Math.max(0, total - sent);
    if (total == 0) {
      logger.warn("名单为空，没有发送消息。");
      return;
    }
    if (paused || !state.getBlockedReason().isBlank()) {
      logger.warn("账号级问题暂停名单：确认发送 " + sent + "/" + total + "，待确认 " + awaitingConfirmation
          + " 位；解除暂停后会继续处理。原因：" + state.getBlockedReason());
    } else if (awaitingConfirmation > 0) {
      logger.warn("名单仍有待确认用户：确认发送 " + sent + "/" + total + "，待确认 " + awaitingConfirmation
          + "（结果不确定 " + uncertain + "，未找到 " + notFound + "，重名 " + ambiguous + "，失败 " + failed
          + "，暂停目标 " + pausedTargets + "）；程序会继续重试，发送结果不确定时可能重复发送。");
    } else {
      logger.info("今日名单全部发送成功：" + sent + "/" + total + " 位用户。");
    }
  }

  private String taskId(String action) {
    return action + "-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private String nonEmpty(String first, String second, String third, String fallback) {
    if (first != null && !first.isBlank()) return first;
    if (second != null && !second.isBlank()) return second;
    if (third != null && !third.isBlank()) return third;
    return fallback;
  }

  private void addRecent(TaskResult result) {
    synchronized (recentResults) {
      recentResults.addLast(result);
      while (recentResults.size() > 30) recentResults.removeFirst();
    }
  }

  private void scheduleLoginMaintenance() {
    if (!loginMaintenanceQueued.compareAndSet(false, true)) return;
    try {
      worker.submit(() -> {
        try {
          automator.keepLoginSessionDurable();
        } finally {
          loginMaintenanceQueued.set(false);
        }
      });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
      loginMaintenanceQueued.set(false);
    }
  }

  @Override
  public void close() {
    scheduler.shutdownNow();
    worker.shutdown();
    try {
      if (!worker.awaitTermination(10, TimeUnit.SECONDS)) worker.shutdownNow();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      worker.shutdownNow();
    }
    automator.close();
  }

  private static Thread daemon(Runnable runnable, String name) {
    Thread thread = new Thread(runnable, name);
    thread.setDaemon(true);
    return thread;
  }
}
