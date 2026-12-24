package awa.uxu.douyin.autospark;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.KeyStroke;
import javax.swing.AbstractAction;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.InputEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.function.Consumer;

public class MainWindow extends JFrame {
  private static final Color ACCENT = new Color(22, 119, 255);
  private static final Color SUBTLE_TEXT = new Color(95, 99, 104);

  private final MultiAccountManager accountManager;
  private final ChineseLogger logger;
  private final StartupManager startupManager;
  private final DefaultListModel<AccountProfile> accountModel = new DefaultListModel<>();
  private final JList<AccountProfile> accountList = new JList<>(accountModel);
  private final JLabel accountTitle = new JLabel("账号配置");
  private final JLabel accountHint = new JLabel("每个账号拥有独立登录态、配置与发送记录");
  private final JLabel status = new JLabel("状态：正在初始化");
  private final JLabel runtimeStatus = new JLabel("运行状态：读取中");
  private final JLabel saveStatus = new JLabel("配置修改后请保存");
  private final JCheckBox enabled = new JCheckBox("启用每日自动发送");
  private final JCheckBox headlessMode = new JCheckBox("自动发送使用无界面浏览器（推荐）");
  private final JCheckBox startWithWindows = new JCheckBox("Windows 登录后自动启动整个程序");
  private final JTextField dailyTime = new JTextField("16:00", 8);
  private final JTextArea targets = new JTextArea(8, 28);
  private final JTextArea messageText = new JTextArea(5, 28);
  private final JButton resumeAutomatic = new JButton("解除人工暂停");
  private final JTextArea logs = new JTextArea(20, 80);
  private final JScrollPane logScrollPane = new JScrollPane(logs);
  private final Consumer<String> logListener = this::appendLog;
  private boolean selectingAccount;

  public MainWindow(MultiAccountManager accountManager, ChineseLogger logger, StartupManager startupManager) {
    super("抖音自动续火花助手 · 多账号工作台");
    this.accountManager = accountManager;
    this.logger = logger;
    this.startupManager = startupManager;
    configureWindow();
    buildUi();
    bindEvents();
    bindKeyboardShortcuts();
    reloadAccounts(accountManager.selectedAccountId());
    synchronizeStartupSetting();
    logger.addListener(logListener);
    new Timer(2000, _event -> refreshRuntimeStatus()).start();
  }

  private void configureWindow() {
    setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
    setMinimumSize(new Dimension(1180, 800));
    setPreferredSize(new Dimension(1280, 860));
    setLayout(new BorderLayout());
  }

  private void buildUi() {
    add(buildHeader(), BorderLayout.NORTH);
    JSplitPane workspace = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, buildAccountSidebar(), buildWorkspace());
    workspace.setDividerLocation(270);
    workspace.setResizeWeight(0);
    workspace.setContinuousLayout(true);
    workspace.setBorder(BorderFactory.createEmptyBorder());
    add(workspace, BorderLayout.CENTER);
    status.setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(225, 228, 232)),
        BorderFactory.createEmptyBorder(8, 16, 8, 16)));
    status.setForeground(SUBTLE_TEXT);
    add(status, BorderLayout.SOUTH);
  }

  private JPanel buildHeader() {
    JPanel header = new JPanel(new BorderLayout(16, 0));
    header.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
    JLabel brand = new JLabel("抖音自动续火花助手");
    brand.setFont(brand.getFont().deriveFont(Font.BOLD, 20f));
    JLabel edition = new JLabel("多账号工作台");
    edition.setForeground(ACCENT);
    JPanel title = new JPanel();
    title.setLayout(new BoxLayout(title, BoxLayout.Y_AXIS));
    title.add(brand);
    title.add(Box.createVerticalStrut(3));
    title.add(edition);
    header.add(title, BorderLayout.WEST);

    JPanel actions = new JPanel();
    JButton save = primaryButton("保存当前账号");
    JButton login = new JButton("打开登录/聊天页");
    JButton manualSend = new JButton("立即发送一次");
    save.addActionListener(_event -> saveSelectedAccount());
    login.addActionListener(_event -> selectedRuntime().runner().openBrowserForLogin());
    manualSend.setToolTipText("以无界面模式立即对名单中每位用户各尝试发送一次，忽略每日发送时间、今日确认状态与重试退避；账号处于人工暂停时不会执行。");
    manualSend.addActionListener(_event -> runManualSend());
    resumeAutomatic.setEnabled(false);
    resumeAutomatic.setToolTipText("解除安全暂停后，未确认用户会按重试计划继续处理；结果不确定时可能重复发送。");
    resumeAutomatic.addActionListener(_event -> resumeSelectedAccount());
    actions.add(login);
    actions.add(manualSend);
    actions.add(resumeAutomatic);
    actions.add(save);
    header.add(actions, BorderLayout.EAST);
    return header;
  }

  private JPanel buildAccountSidebar() {
    JPanel sidebar = new JPanel(new BorderLayout(0, 12));
    sidebar.setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(0, 0, 0, 1, new Color(225, 228, 232)),
        BorderFactory.createEmptyBorder(16, 14, 16, 14)));
    JLabel title = new JLabel("账号工作区");
    title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
    JLabel description = new JLabel("切换账号不会共享登录态");
    description.setForeground(SUBTLE_TEXT);
    JPanel heading = new JPanel();
    heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
    heading.add(title);
    heading.add(Box.createVerticalStrut(4));
    heading.add(description);
    sidebar.add(heading, BorderLayout.NORTH);

    accountList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    accountList.setFixedCellHeight(48);
    accountList.setCellRenderer(new AccountCellRenderer());
    sidebar.add(new JScrollPane(accountList), BorderLayout.CENTER);

    JPanel accountActions = new JPanel(new GridLayout(0, 1, 0, 7));
    JButton add = primaryButton("新增账号");
    JButton rename = new JButton("重命名账号");
    JButton archive = new JButton("归档账号");
    add.addActionListener(_event -> createAccount());
    rename.addActionListener(_event -> renameAccount());
    archive.addActionListener(_event -> archiveAccount());
    accountActions.add(add);
    accountActions.add(rename);
    accountActions.add(archive);
    sidebar.add(accountActions, BorderLayout.SOUTH);
    return sidebar;
  }

  private JPanel buildWorkspace() {
    JPanel workspace = new JPanel(new BorderLayout(0, 12));
    workspace.setBorder(BorderFactory.createEmptyBorder(16, 18, 12, 18));
    accountTitle.setFont(accountTitle.getFont().deriveFont(Font.BOLD, 18f));
    accountHint.setForeground(SUBTLE_TEXT);
    runtimeStatus.setForeground(ACCENT);
    JPanel context = new JPanel(new BorderLayout());
    JPanel labels = new JPanel();
    labels.setLayout(new BoxLayout(labels, BoxLayout.Y_AXIS));
    labels.add(accountTitle);
    labels.add(Box.createVerticalStrut(4));
    labels.add(accountHint);
    context.add(labels, BorderLayout.WEST);
    context.add(runtimeStatus, BorderLayout.EAST);
    workspace.add(context, BorderLayout.NORTH);

    JTabbedPane tabs = new JTabbedPane();
    tabs.addTab("发送策略", buildSendingPanel());
    tabs.addTab("运行维护", buildRuntimePanel());
    tabs.addTab("实时日志", buildLogPanel());
    workspace.add(tabs, BorderLayout.CENTER);
    return workspace;
  }

  private JComponent buildSendingPanel() {
    JPanel form = new JPanel(new GridBagLayout());
    form.setBorder(BorderFactory.createEmptyBorder(18, 18, 24, 18));
    int row = 0;
    addWideRow(form, row++, "账号开关", enabled, "关闭后只暂停当前账号，不影响其他账号。");
    addWideRow(form, row++, "指定用户", scrollArea(targets), "每行填写完整用户名；多个完全同名会话会逐个尝试，可能重复发送。");
    addWideRow(form, row++, "每日发送时间", fieldGroup("本机时间（HH:mm）", dailyTime), "到时后按名单处理；未确认用户会持续重试，直到确认或需要人工处理。");
    addWideRow(form, row++, "发送内容", scrollArea(messageText), "只有核验成功才算完成；发送结果不确定时重试可能造成重复消息。");

    JPanel panel = new JPanel(new BorderLayout(0, 10));
    panel.add(new JScrollPane(form), BorderLayout.CENTER);
    panel.add(buildSendingActions(), BorderLayout.SOUTH);
    return panel;
  }

  private JPanel buildSendingActions() {
    JPanel actions = new JPanel(new BorderLayout(12, 0));
    actions.setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(225, 228, 232)),
        BorderFactory.createEmptyBorder(12, 14, 8, 14)));
    JLabel hint = new JLabel("仅保存当前选中账号的发送策略与运行配置 · 快捷键 Ctrl+S");
    hint.setForeground(SUBTLE_TEXT);
    saveStatus.setForeground(SUBTLE_TEXT);
    JPanel feedback = new JPanel();
    feedback.setLayout(new BoxLayout(feedback, BoxLayout.Y_AXIS));
    feedback.add(hint);
    feedback.add(Box.createVerticalStrut(4));
    feedback.add(saveStatus);
    JButton save = primaryButton("保存当前账号配置");
    save.setPreferredSize(new Dimension(180, 38));
    save.addActionListener(_event -> saveSelectedAccount());
    actions.add(feedback, BorderLayout.CENTER);
    actions.add(save, BorderLayout.EAST);
    return actions;
  }

  private JComponent buildRuntimePanel() {
    JPanel panel = new JPanel();
    panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
    panel.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
    panel.add(sectionCard("浏览器资源", "每日自动发送结束后会关闭浏览器以释放资源；显式打开的登录窗口会保持可用。", headlessMode));
    panel.add(Box.createVerticalStrut(12));
    panel.add(sectionCard("全局启动", "此设置作用于整个程序；程序启动后会同时守护所有已启用账号。", startWithWindows));
    panel.add(Box.createVerticalStrut(12));
    JPanel dataCard = new JPanel(new BorderLayout(12, 0));
    dataCard.setBorder(cardBorder("账号数据"));
    JLabel dataHint = new JLabel("配置、状态、截图和浏览器登录态均按账号隔离保存。");
    dataHint.setForeground(SUBTLE_TEXT);
    JButton openData = new JButton("打开当前账号目录");
    openData.addActionListener(_event -> openSelectedAccountDir());
    dataCard.add(dataHint, BorderLayout.CENTER);
    dataCard.add(openData, BorderLayout.EAST);
    panel.add(dataCard);
    panel.add(Box.createVerticalGlue());
    return panel;
  }

  private JComponent buildLogPanel() {
    logs.setEditable(false);
    logs.setLineWrap(true);
    logs.setWrapStyleWord(true);
    logs.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
    JPanel panel = new JPanel(new BorderLayout(0, 8));
    JPanel toolbar = new JPanel(new BorderLayout());
    JLabel hint = new JLabel("窗口保留最近约 1000 行；完整日志按日期保存在本机。");
    hint.setForeground(SUBTLE_TEXT);
    JButton clear = new JButton("清空窗口日志");
    clear.addActionListener(_event -> logs.setText(""));
    toolbar.add(hint, BorderLayout.WEST);
    toolbar.add(clear, BorderLayout.EAST);
    panel.add(toolbar, BorderLayout.NORTH);
    panel.add(logScrollPane, BorderLayout.CENTER);
    return panel;
  }

  private void addWideRow(JPanel panel, int row, String label, Component component, String help) {
    GridBagConstraints constraints = new GridBagConstraints();
    constraints.gridx = 0;
    constraints.gridy = row * 2;
    constraints.anchor = GridBagConstraints.NORTHWEST;
    constraints.insets = new Insets(8, 6, 4, 18);
    JLabel labelComponent = new JLabel(label);
    labelComponent.setFont(labelComponent.getFont().deriveFont(Font.BOLD));
    panel.add(labelComponent, constraints);
    constraints.gridx = 1;
    constraints.weightx = 1;
    constraints.fill = GridBagConstraints.HORIZONTAL;
    constraints.insets = new Insets(6, 0, 2, 6);
    panel.add(component, constraints);
    constraints.gridy += 1;
    constraints.insets = new Insets(0, 0, 12, 6);
    JLabel helper = new JLabel(help);
    helper.setForeground(SUBTLE_TEXT);
    panel.add(helper, constraints);
    if (row == 4) {
      constraints.gridy += 1;
      constraints.weighty = 1;
      panel.add(Box.createVerticalGlue(), constraints);
    }
  }

  private JPanel fieldGroup(String label, JComponent field) {
    JPanel group = new JPanel(new BorderLayout(0, 5));
    JLabel title = new JLabel(label);
    title.setForeground(SUBTLE_TEXT);
    group.add(title, BorderLayout.NORTH);
    group.add(field, BorderLayout.CENTER);
    return group;
  }

  private JScrollPane scrollArea(JTextArea area) {
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    return new JScrollPane(area);
  }

  private JPanel sectionCard(String title, String description, JComponent control) {
    JPanel card = new JPanel(new BorderLayout(16, 10));
    card.setBorder(cardBorder(title));
    JLabel hint = new JLabel(description);
    hint.setForeground(SUBTLE_TEXT);
    card.add(hint, BorderLayout.CENTER);
    card.add(control, BorderLayout.SOUTH);
    return card;
  }

  private javax.swing.border.Border cardBorder(String title) {
    return BorderFactory.createCompoundBorder(
        BorderFactory.createTitledBorder(BorderFactory.createLineBorder(new Color(220, 224, 230)), title),
        BorderFactory.createEmptyBorder(10, 12, 12, 12));
  }

  private JButton primaryButton(String text) {
    JButton button = new JButton(text);
    // Windows 主题会忽略 JButton 的自定义背景色，导致白字落白底看不见；
    // 这里改用基础按钮实现并自行绘制配色，保证任何主题与缩放下文字都清晰可见。
    button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
    button.setOpaque(true);
    button.setContentAreaFilled(true);
    button.setBorderPainted(false);
    button.setBackground(ACCENT);
    button.setForeground(Color.WHITE);
    button.setFont(button.getFont().deriveFont(Font.BOLD));
    button.setFocusPainted(false);
    button.setBorder(BorderFactory.createEmptyBorder(7, 14, 7, 14));
    return button;
  }

  private void bindEvents() {
    accountList.addListSelectionListener(event -> {
      if (event.getValueIsAdjusting() || selectingAccount || accountList.getSelectedValue() == null) {
        return;
      }
      try {
        accountManager.selectAccount(accountList.getSelectedValue().getId());
        loadSelectedAccount();
      } catch (IOException error) {
        showError("切换账号失败：" + error.getMessage());
      }
    });
  }

  private void bindKeyboardShortcuts() {
    getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(
        KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK),
        "保存当前账号配置");
    getRootPane().getActionMap().put("保存当前账号配置", new AbstractAction() {
      @Override
      public void actionPerformed(ActionEvent event) {
        saveSelectedAccount();
      }
    });
  }

  private void reloadAccounts(String selectedId) {
    selectingAccount = true;
    try {
      accountModel.clear();
      int selectedIndex = 0;
      for (AccountRuntime runtime : accountManager.runtimes()) {
        accountModel.addElement(runtime.profile());
        if (runtime.profile().getId().equals(selectedId)) {
          selectedIndex = accountModel.size() - 1;
        }
      }
      if (!accountModel.isEmpty()) {
        accountList.setSelectedIndex(selectedIndex);
      }
    } finally {
      selectingAccount = false;
    }
    loadSelectedAccount();
  }

  private void loadSelectedAccount() {
    AccountProfile profile = accountList.getSelectedValue();
    if (profile == null) {
      return;
    }
    try {
      AppConfig config = selectedRuntime().store().loadConfig();
      enabled.setSelected(config.isEnabled());
      headlessMode.setSelected(config.isHeadlessMode());
      startWithWindows.setSelected(accountManager.isStartWithWindows());
      dailyTime.setText(config.getDailyTime());
      targets.setText(String.join(System.lineSeparator(), config.getTargets()));
      messageText.setText(config.getMessageText());
      accountTitle.setText("当前账号：" + profile.getName());
      accountHint.setText("账号标识：" + profile.getId() + " · 登录态与发送状态完全独立");
      refreshRuntimeStatus();
      status.setText("状态：已加载账号“" + profile.getName() + "”的独立配置");
    } catch (IOException error) {
      showError("读取账号配置失败：" + error.getMessage());
    }
  }

  private void saveSelectedAccount() {
    try {
      AppConfig config = new AppConfig();
      config.setEnabled(enabled.isSelected());
      config.setHeadlessMode(headlessMode.isSelected());
      config.setStartWithWindows(startWithWindows.isSelected());
      config.setDailyTime(dailyTime.getText());
      config.setTargets(Arrays.stream(targets.getText().split("\\R")).map(String::trim).filter(item -> !item.isBlank()).toList());
      config.setMessageText(messageText.getText().trim());
      selectedRuntime().store().saveConfig(config);
      accountManager.setStartWithWindows(startWithWindows.isSelected());
      synchronizeStartupSetting();
      String accountName = selectedRuntime().profile().getName();
      logger.info("账号“" + accountName + "”的配置已保存。");
      String savedAt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(LocalDateTime.now());
      saveStatus.setText("最近保存：" + savedAt + " · 账号：" + accountName);
      saveStatus.setForeground(new Color(28, 133, 74));
      status.setText("状态：配置已保存 · " + savedAt);
      accountList.repaint();
    } catch (Exception error) {
      showError("保存配置失败：" + error.getMessage());
    }
  }

  private void createAccount() {
    String name = JOptionPane.showInputDialog(this, "请输入用于区分登录态的账号名称：", "新增账号", JOptionPane.PLAIN_MESSAGE);
    if (name == null) {
      return;
    }
    try {
      AccountRuntime runtime = accountManager.createAccount(name);
      reloadAccounts(runtime.profile().getId());
      status.setText("状态：新账号已创建，请先打开登录页完成登录");
    } catch (Exception error) {
      showError("新增账号失败：" + error.getMessage());
    }
  }

  private void renameAccount() {
    AccountProfile selected = accountList.getSelectedValue();
    if (selected == null) {
      return;
    }
    String name = JOptionPane.showInputDialog(this, "请输入新的账号名称：", selected.getName());
    if (name == null) {
      return;
    }
    try {
      accountManager.renameAccount(selected.getId(), name);
      reloadAccounts(selected.getId());
    } catch (Exception error) {
      showError("重命名账号失败：" + error.getMessage());
    }
  }

  private void archiveAccount() {
    AccountProfile selected = accountList.getSelectedValue();
    if (selected == null) {
      return;
    }
    int answer = JOptionPane.showConfirmDialog(this,
        "确认归档账号“" + selected.getName() + "”吗？\n账号将停止运行，配置和登录态会移动到归档目录，不会直接删除。",
        "归档账号", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
    if (answer != JOptionPane.OK_OPTION) {
      return;
    }
    try {
      accountManager.archiveAccount(selected.getId());
      reloadAccounts(accountManager.selectedAccountId());
    } catch (Exception error) {
      showError("归档账号失败：" + error.getMessage());
    }
  }

  private void synchronizeStartupSetting() {
    try {
      if (accountManager.isStartWithWindows() && !startupManager.isInstalled()) {
        startupManager.installForCurrentUser();
        logger.info("已安装当前用户开机自启入口。");
      } else if (!accountManager.isStartWithWindows() && startupManager.isInstalled()) {
        startupManager.uninstallForCurrentUser();
        logger.info("已移除当前用户开机自启入口。");
      }
    } catch (IOException error) {
      logger.warn("同步开机自启设置失败：" + error.getMessage());
    }
  }

  private void refreshRuntimeStatus() {
    AccountProfile selected = accountList.getSelectedValue();
    if (selected == null) {
      return;
    }
    AccountRuntime runtime = selectedRuntime();
    try {
      AppConfig config = runtime.store().loadConfig();
      SendState state = runtime.store().loadState();
      String runningText = runtime.runner().isRunning() ? "正在执行" : config.isEnabled() ? "守护中" : "已停用";
      String blocked = state.getBlockedReason().isBlank() ? "" : " · 需人工处理";
      int total = config.getTargets().size();
      int confirmed = state.confirmedCount(config.getTargets());
      int pending = Math.max(0, total - confirmed);
      String nextRun = runtime.runner().planner().nextRunDescription(config, state);
      runtimeStatus.setText("运行状态：" + runningText + blocked + " · 今日确认 " + state.confirmedCount(config.getTargets()) + "/" + total
          + " · 待确认 " + pending + "/" + total + " · 计划 " + nextRun);
      resumeAutomatic.setEnabled(!state.getBlockedReason().isBlank());
    } catch (IOException error) {
      runtimeStatus.setText("运行状态：读取失败");
    }
  }

  private void runManualSend() {
    AccountProfile profile = accountList.getSelectedValue();
    if (profile == null) {
      return;
    }
    try {
      AccountRuntime runtime = selectedRuntime();
      AppConfig config = runtime.store().loadConfig();
      SendState state = runtime.store().loadState();
      if (config.getTargets().isEmpty()) {
        showError("当前账号名单为空。请先在“指定用户”里每行填写一个完整用户名并保存。");
        return;
      }
      if (!state.getBlockedReason().isBlank()) {
        showError("当前账号处于人工暂停：" + state.getBlockedReason()
            + "\n请先完成登录或安全验证，再点击“解除人工暂停”，然后重新点击手动发送。");
        return;
      }
      String preview = config.getMessageText().replaceAll("\\s+", " ").trim();
      if (preview.length() > 40) {
        preview = preview.substring(0, 40) + "…";
      }
      String message = "确认立即执行一次手动发送吗？\n\n"
          + "· 账号：" + profile.getName() + "\n"
          + "· 名单：" + config.getTargets().size() + " 位用户，每位各尝试发送一次\n"
          + "· 使用无界面浏览器；已打开的手动窗口会被关闭\n"
          + "· 忽略每日发送时间、今日确认状态与重试退避\n"
          + "· 发送内容：" + preview + "\n\n"
          + "结果会写入今日记录，可能与今天的自动发送重复。";
      int answer = JOptionPane.showConfirmDialog(this, message, "立即发送一次",
          JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
      if (answer != JOptionPane.OK_OPTION) {
        return;
      }
      logger.info("已收到账号“" + profile.getName() + "”的手动发送请求，将以无界面模式对名单各尝试一次。");
      runtime.runner().runManualCycleOnce();
      status.setText("状态：已提交手动发送，请在“实时日志”查看每位用户的结果");
    } catch (IOException error) {
      showError("手动发送前读取配置失败：" + error.getMessage());
    }
  }

  private void resumeSelectedAccount() {
    AccountProfile profile = accountList.getSelectedValue();
    if (profile == null) return;
    int answer = JOptionPane.showConfirmDialog(this,
        "确认已在浏览器完成登录或安全验证？\n解除暂停后，未确认用户会按重试计划继续处理；结果不确定时可能重复发送。",
        "恢复每日发送", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
    if (answer == JOptionPane.OK_OPTION) {
      selectedRuntime().runner().resumeAutomaticWork();
    }
  }

  private AccountRuntime selectedRuntime() {
    AccountProfile selected = accountList.getSelectedValue();
    if (selected == null) {
      throw new IllegalStateException("请先选择账号");
    }
    return accountManager.runtime(selected.getId());
  }

  private void openSelectedAccountDir() {
    try {
      AccountPaths paths = selectedRuntime().paths();
      Files.createDirectories(paths.accountDir());
      Desktop.getDesktop().open(paths.accountDir().toFile());
    } catch (Exception error) {
      showError("打开账号目录失败：" + error.getMessage());
    }
  }

  private void appendLog(String line) {
    SwingUtilities.invokeLater(() -> {
      JScrollBar vertical = logScrollPane.getVerticalScrollBar();
      boolean followLatest = vertical.getValue() + vertical.getVisibleAmount() >= vertical.getMaximum() - 2;
      RecentLogBuffer.appendLine(logs, line);
      if (followLatest) {
        logs.setCaretPosition(logs.getDocument().getLength());
      }
      status.setText("状态：" + line);
    });
  }

  private void showError(String message) {
    logger.error(message);
    JOptionPane.showMessageDialog(this, message, "抖音自动续火花助手", JOptionPane.ERROR_MESSAGE);
  }

  @Override
  public void dispose() {
    logger.removeListener(logListener);
    super.dispose();
  }

  private static final class AccountCellRenderer extends DefaultListCellRenderer {
    @Override
    public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
      JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
      if (value instanceof AccountProfile account) {
        label.setText("  " + account.getName());
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setToolTipText("账号标识：" + account.getId());
      }
      label.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
      return label;
    }
  }
}
