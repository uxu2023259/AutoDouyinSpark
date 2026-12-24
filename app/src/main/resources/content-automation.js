const WAIT_TIMEOUT = 15000;
const PAGE_READY_TIMEOUT = 45000;
const CHAT_PATH = "/creator-micro/data/following/chat";
const PHASES = {
  PAGE_PROBE: "page_probe",
  LOCATING_TARGET: "locating_target",
  SWITCHING_TARGET: "switching_target",
  TYPING_MESSAGE: "typing_message",
  SENDING_MESSAGE: "sending_message",
  COMPLETED: "completed",
  FAILED: "failed"
};

function sleep(ms) {
  return new Promise((resolve) => window.setTimeout(resolve, ms));
}

// 新版 Slate 编辑器会在文本末尾保留零宽空格（U+200B），部分昵称也可能带零宽字符；
// 这些字符不可见，比较文本前统一剔除，否则真实新版页面会出现"输入内容与预期不一致"。
const INVISIBLE_CHARS = /[\u200B\u2060\uFEFF]/g;

function normalize(text) {
  return String(text || "").replace(INVISIBLE_CHARS, "").replace(/\s+/g, " ").trim();
}

function normalizeForMatch(text) {
  return normalize(text).toLowerCase();
}

function matchesTarget(candidate, target) {
  const normalizedCandidate = normalizeForMatch(candidate);
  const normalizedTarget = normalizeForMatch(target);
  if (!normalizedCandidate || !normalizedTarget) {
    return false;
  }
  return normalizedCandidate === normalizedTarget;
}

function visible(element) {
  if (!element) {
    return false;
  }
  const style = window.getComputedStyle(element);
  const rect = element.getBoundingClientRect();
  return style.display !== "none" && style.visibility !== "hidden" && rect.width > 0 && rect.height > 0;
}

async function waitFor(checker, timeout = WAIT_TIMEOUT, interval = 250) {
  const started = Date.now();
  while (Date.now() - started < timeout) {
    const value = checker();
    if (value) {
      return value;
    }
    await sleep(interval);
  }
  return null;
}

function createFailure(errorCode, reason, extra = {}) {
  return {
    ok: false,
    success: false,
    skipped: false,
    errorCode,
    errorDetail: reason,
    reason,
    phase: extra.phase || PHASES.FAILED,
    currentChatTarget: extra.currentChatTarget || "",
    selectedConversation: extra.selectedConversation || "",
    matchedConversationName: extra.matchedConversationName || "",
    selectorTrace: extra.selectorTrace || [],
    deliveryStatus: "",
    outcome: extra.outcome || "FAILED",
    attemptId: extra.attemptId || "",
    securityPrompt: extra.securityPrompt || ""
  };
}

function dedupeElements(elements) {
  return Array.from(new Set(elements.filter(Boolean)));
}

function classNameOf(element) {
  const className = element?.className;
  return typeof className === "string" ? className : className?.baseVal || "";
}

function normalizedResourceIdentity(value) {
  if (!value || value.startsWith("data:")) {
    return "";
  }
  try {
    const url = new URL(value, location.href);
    return `${url.host}${url.pathname}`;
  } catch (error) {
    return "";
  }
}

function textIncludesSend(button) {
  return normalize(button?.textContent).includes("发送");
}

function overflowAllowsVerticalScroll(element) {
  const style = window.getComputedStyle(element);
  const overflowY = (style.overflowY || "").toLowerCase();
  return overflowY === "auto" || overflowY === "scroll" || overflowY === "overlay" || overflowY === "hidden";
}

function canScrollVertically(element) {
  return Boolean(element) && element.scrollHeight > element.clientHeight + 1;
}

function isPageRoot(element) {
  return element === document.body || element === document.documentElement;
}

function isVerticalScrollContainer(element) {
  return Boolean(element)
    && !isPageRoot(element)
    && visible(element)
    && canScrollVertically(element)
    && overflowAllowsVerticalScroll(element);
}

function scrollableAncestorOf(element) {
  let current = element?.parentElement || null;
  for (let depth = 0; current && depth < 8; depth += 1, current = current.parentElement) {
    if (isPageRoot(current)) {
      return null;
    }
    if (isVerticalScrollContainer(current)
        && current.getBoundingClientRect().left < window.innerWidth * 0.5) {
      return current;
    }
  }
  return null;
}

function findScrollableDescendant(element) {
  const queue = Array.from(element?.children || []);
  for (let depth = 0; queue.length && depth < 6; depth += 1) {
    const levelSize = queue.length;
    for (let index = 0; index < levelSize; index += 1) {
      const candidate = queue.shift();
      if (!candidate || isPageRoot(candidate)) {
        continue;
      }
      if (isVerticalScrollContainer(candidate)
          && candidate.getBoundingClientRect().left < window.innerWidth * 0.5) {
        return candidate;
      }
      queue.push(...Array.from(candidate.children || []));
    }
  }
  return null;
}

function getClickableConversationItems(selectorTrace) {
  const saasItems = Array.from(document.querySelectorAll("[data-e2e='conversation-item']"))
    .filter((element) => {
      if (!visible(element)) {
        return false;
      }
      const rect = element.getBoundingClientRect();
      return rect.left < window.innerWidth * 0.5
        && rect.width > 80
        && rect.height >= 24;
    });
  if (saasItems.length) {
    selectorTrace.push("conversation-items:im-saas");
    return saasItems;
  }

  const grids = Array.from(document.querySelectorAll("[role='grid'].ReactVirtualized__Grid, [role='grid'][aria-label='grid']"))
    .filter((element) => visible(element) && element.getBoundingClientRect().left < window.innerWidth * 0.5);
  const gridCells = grids.flatMap((grid) => Array.from(grid.querySelectorAll("[role='gridcell']")));
  const listItems = grids.flatMap((grid) => Array.from(grid.querySelectorAll("li[role='list-item'], .semi-list-item")));
  const source = gridCells.length ? gridCells : listItems;
  const candidates = dedupeElements(source).filter((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    return rect.left < window.innerWidth * 0.5
      && rect.width > 80
      && rect.height >= 24
      && Boolean(element.querySelector("[class*='item-header-name']"));
  });

  if (candidates.length) {
    selectorTrace.push(gridCells.length ? "conversation-items:actual-gridcell" : "conversation-items:actual-list-item");
  }
  return candidates;
}

function findConversationNameNode(item) {
  // 前三个选择器是明确的名称节点；后面的是通用回退，必须排除时间、状态、预览等非名称节点。
  const strictSelectors = [
    ".conversationConversationItemtitle",
    "[class*='item-header-name']",
    "[class*='author-name']"
  ];
  const fallbackSelectors = ["strong", "span", "div"];
  const nonNameClassHint = /(time|status|badge|avatar|desc|content|hint|unread|mute|emoji|tip|dot|count)/i;
  const insidePreviewArea = (node) => Boolean(node.closest(
    "[class*='item-content'], [class*='itemContent'], [class*='item-desc'], [class*='Deschint'], " +
    "[class*='preview'], [class*='-desc'], [class*='hint']"));

  for (const selector of [...strictSelectors, ...fallbackSelectors]) {
    const strict = strictSelectors.includes(selector);
    const nodes = Array.from(item.querySelectorAll(selector)).filter(visible);
    const node = nodes.find((entry) => {
      const text = normalize(entry.textContent);
      if (!text || text.length > 40) {
        return false;
      }
      if (strict) {
        return true;
      }
      return !nonNameClassHint.test(classNameOf(entry)) && !insidePreviewArea(entry);
    });
    if (node) {
      return node;
    }
  }
  return null;
}

function getConversationName(item) {
  return normalize(findConversationNameNode(item)?.textContent);
}

function getConversationIdentity(item) {
  if (!item) {
    return "";
  }
  const identityNodes = [
    item,
    ...Array.from(item.querySelectorAll(
      "[data-conversation-id], [data-conversation-short-id], [data-user-id], [data-sec-uid], [data-uid], " +
      "[data-id], [data-node-key], [data-row-key], a[href]"
    ))
  ];
  const identityAttributes = [
    "data-conversation-id",
    "data-conversation-short-id",
    "data-user-id",
    "data-sec-uid",
    "data-uid",
    "data-id",
    "data-node-key",
    "data-row-key",
    "href"
  ];
  for (const node of identityNodes) {
    for (const attribute of identityAttributes) {
      const value = node.getAttribute(attribute);
      if (value) {
        return `${attribute}:${value}`;
      }
    }
  }
  const avatar = item.querySelector(
    ".conversationConversationItemrowArea1 img[src], " +
    ".commonIMAvataravatarContainer img[src]"
  );
  const avatarIdentity = normalizedResourceIdentity(avatar?.currentSrc || avatar?.getAttribute("src") || "");
  if (avatarIdentity) {
    return `im-saas-avatar:${avatarIdentity}`;
  }
  return item.id ? `id:${item.id}` : "";
}

function isSelectedConversation(item) {
  if (!item) {
    return false;
  }
  if (item.getAttribute("aria-selected") === "true" || item.getAttribute("aria-current") === "true") {
    return true;
  }
  const className = classNameOf(item).toLowerCase();
  if (item.getAttribute("data-selected") === "true" || item.getAttribute("data-active") === "true") {
    return true;
  }
  if (className.includes("conversationconversationitemcurconversation")) {
    return true;
  }
  if (className.includes("active-") || className.includes("selected-")) {
    return true;
  }
  return Boolean(item.querySelector(":scope > [role='list-item'][class*='active-'], :scope > [role='list-item'][class*='selected-'], :scope > [class*='selected-']"));
}

function getSelectedConversationName(selectorTrace) {
  const item = getClickableConversationItems(selectorTrace).find(isSelectedConversation);
  if (item) {
    selectorTrace.push("selected-conversation:actual-grid-item");
  }
  return item ? getConversationName(item) : "";
}

function findConversationList(selectorTrace) {
  // 会话列表的可滚动的祖先容器才是扫描依据；页面上的 "wrapper" 类名节点往往只负责布局。
  for (const item of getClickableConversationItems([])) {
    const scroller = scrollableAncestorOf(item);
    if (scroller) {
      selectorTrace.push("conversation-list:item-scroll-parent");
      return scroller;
    }
  }

  const saasList = Array.from(document.querySelectorAll(".conversationConversationListwrapper"))
    .find((element) => {
      if (!visible(element)) {
        return false;
      }
      const rect = element.getBoundingClientRect();
      return rect.left < window.innerWidth * 0.5 && rect.height > 100;
    });
  if (saasList) {
    if (isVerticalScrollContainer(saasList)) {
      selectorTrace.push("conversation-list:im-saas");
      return saasList;
    }
    const innerScroller = findScrollableDescendant(saasList);
    if (innerScroller) {
      selectorTrace.push("conversation-list:im-saas-inner-scroll");
      return innerScroller;
    }
    selectorTrace.push("conversation-list:im-saas");
    return saasList;
  }

  const candidates = dedupeElements([
    ...Array.from(document.querySelectorAll("[role='grid'].ReactVirtualized__Grid")),
    ...Array.from(document.querySelectorAll("[role='grid']")),
    ...Array.from(document.querySelectorAll("[role='list']")),
    ...Array.from(document.querySelectorAll(".ReactVirtualized__Grid")),
    ...Array.from(document.querySelectorAll("[style*='overflow: auto']"))
  ]).filter((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    const style = window.getComputedStyle(element);
    return rect.left < window.innerWidth * 0.5 && rect.height > 100 && (style.overflowY === "auto" || style.overflowY === "scroll" || element.scrollHeight > element.clientHeight);
  });

  if (!candidates.length) {
    return null;
  }

  selectorTrace.push("conversation-list:role-grid/scrollable");
  return candidates.sort((a, b) => b.clientHeight - a.clientHeight)[0];
}

function getCurrentChatTarget(selectorTrace) {
  const preferredSelectors = [
    ".RightPanelHeadertitle",
    ".StackLayoutStackChatHeadertitle",
    "[class*='box-header-name']"
  ];
  for (const selector of preferredSelectors) {
    const header = Array.from(document.querySelectorAll(selector)).find((element) => {
      if (!visible(element)) {
        return false;
      }
      const text = normalize(element.textContent).replace(/查看Ta的主页/g, "").trim();
      return text.length > 0 && text.length <= 40;
    });
    if (header) {
      selectorTrace.push(selector === ".RightPanelHeadertitle"
        ? "chat-header:im-saas"
        : "chat-header:preferred");
      return normalize(header.textContent).replace(/查看Ta的主页/g, "").trim();
    }
  }

  const headerCandidates = dedupeElements([
    ...Array.from(document.querySelectorAll("[class*='header-name']")),
    ...Array.from(document.querySelectorAll("[class*='box-header'] strong")),
    ...Array.from(document.querySelectorAll("[class*='box-header'] *")),
    ...Array.from(document.querySelectorAll("strong"))
  ]).filter((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    const text = normalize(element.textContent).replace(/查看Ta的主页/g, "").trim();
    return rect.left > window.innerWidth * 0.3 && rect.top < 220 && rect.width > 20 && text.length > 0 && text.length <= 40;
  }).map((element) => {
    const rect = element.getBoundingClientRect();
    return {
      element,
      rect,
      text: normalize(element.textContent).replace(/查看Ta的主页/g, "").trim()
    };
  }).sort((a, b) => {
    if (a.rect.top !== b.rect.top) {
      return a.rect.top - b.rect.top;
    }
    return a.rect.left - b.rect.left;
  });

  if (headerCandidates.length) {
    selectorTrace.push("chat-header:top-right-text");
    return headerCandidates[0].text;
  }

  return "";
}

function findEditor(selectorTrace) {
  const saasEditor = Array.from(document.querySelectorAll(
    "[data-e2e='msg-input'] [contenteditable='true'][data-slate-editor='true'], " +
    "[data-e2e='msg-input'] .ace-editor[contenteditable='true'], " +
    ".messageEditorinputArea [contenteditable='true']"
  )).find((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    return rect.left > window.innerWidth * 0.25 && rect.bottom > window.innerHeight * 0.6;
  });
  if (saasEditor) {
    selectorTrace.push("editor:im-saas");
    return saasEditor;
  }

  const editorCandidates = dedupeElements([
    ...Array.from(document.querySelectorAll("[class*='chat-editor-'] [class*='chat-input-'][contenteditable='true']")),
    ...Array.from(document.querySelectorAll("[contenteditable='true']")),
    ...Array.from(document.querySelectorAll("[role='textbox']"))
  ]).filter((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    return rect.left > window.innerWidth * 0.25 && rect.bottom > window.innerHeight * 0.6;
  });

  if (editorCandidates.length) {
    selectorTrace.push("editor:actual-chat-input");
    return editorCandidates[0];
  }

  return null;
}

function findSendButton(selectorTrace) {
  const saasSendButton = Array.from(document.querySelectorAll(
    "[data-e2e='msg-input'] [class*='messageMsgInputpublishBtn'], " +
    "[data-e2e='msg-input'] .e2e-send-msg-btn"
  )).find(visible);
  if (saasSendButton) {
    selectorTrace.push("send-button:im-saas");
    return saasSendButton;
  }

  const buttonCandidates = dedupeElements([
    ...Array.from(document.querySelectorAll("[class*='chat-editor-'] button")),
    ...Array.from(document.querySelectorAll("button")),
    ...Array.from(document.querySelectorAll("[role='button']"))
  ]).filter((element) => {
    if (!visible(element)) {
      return false;
    }
    const rect = element.getBoundingClientRect();
    return rect.left > window.innerWidth * 0.4 && rect.bottom > window.innerHeight * 0.6;
  });

  const sendButton = buttonCandidates.find((button) => normalize(button.textContent) === "发送")
    || buttonCandidates.find(textIncludesSend);
  if (sendButton) {
    selectorTrace.push("send-button:actual-chat-editor-text");
    return sendButton;
  }

  return null;
}

function isSendButtonDisabled(button) {
  if (!button) {
    return true;
  }
  if (button.disabled || button.getAttribute("aria-disabled") === "true") {
    return true;
  }
  const className = classNameOf(button);
  if (className.includes("messageMsgInputpublishBtn")) {
    return !className.includes("messageMsgInputpublishRedBtn");
  }
  return /(^|\s)(disabled|inactive)(\s|$)/i.test(className);
}

function isOnChatPage() {
  return location.pathname.includes(CHAT_PATH);
}

function detectLoginRequired() {
  const pageText = normalize(document.body?.innerText || "");
  return /(请登录|扫码登录|登录后|验证码|手机号登录|抖音扫码)/.test(pageText);
}

function detectSecurityPrompt() {
  const dialogs = dedupeElements([
    ...Array.from(document.querySelectorAll("[role='dialog']")),
    ...Array.from(document.querySelectorAll(".semi-modal")),
    ...Array.from(document.querySelectorAll(".semi-toast, .semi-notification, [role='alert']")),
    ...Array.from(document.querySelectorAll("[class*='captcha']")),
    ...Array.from(document.querySelectorAll("[class*='verify']"))
  ]).filter(visible);
  const prompt = dialogs.map((element) => normalize(element.textContent)).find((text) =>
    /(安全验证|验证码|操作频繁|行为异常|风险提示|完成验证|滑块)/.test(text));
  return prompt || "";
}

async function waitForPageReady(selectorTrace) {
  if (!isOnChatPage()) {
    // 登录失效时页面会被重定向到登录页；此时给出明确的人工处理提示，避免一直空转重试。
    if (detectLoginRequired()) {
      return createFailure("LOGIN_REQUIRED", "登录状态已失效，请在浏览器中重新登录抖音创作者中心", {
        phase: PHASES.PAGE_PROBE,
        selectorTrace,
        outcome: "BLOCKED"
      });
    }
    return createFailure("NOT_CHAT_PAGE", "当前页面不是聊天页，未执行", {
      phase: PHASES.PAGE_PROBE,
      selectorTrace
    });
  }

  const startedAt = Date.now();
  while (Date.now() - startedAt < PAGE_READY_TIMEOUT) {
    const securityPrompt = detectSecurityPrompt();
    if (securityPrompt) {
      return createFailure("SECURITY_CHECK_REQUIRED", "页面要求人工完成安全验证", {
        phase: PHASES.PAGE_PROBE,
        selectorTrace,
        outcome: "BLOCKED",
        securityPrompt
      });
    }
    const currentTrace = [];
    const list = findConversationList(currentTrace);
    if (list) {
      selectorTrace.push(...currentTrace);
      const currentChatTarget = getCurrentChatTarget(selectorTrace);
      return {
        ok: true,
        success: true,
        skipped: false,
        phase: PHASES.PAGE_PROBE,
        currentChatTarget,
        matchedConversationName: "",
        selectorTrace
      };
    }
    // 只有会话列表尚未出现时才用整页文本判断登录态：会话名、私信预览和正文都属于用户内容，
    // 里面出现"验证码/登录后"之类的字眼不能当成登录失效。
    if (detectLoginRequired()) {
      return createFailure("LOGIN_REQUIRED", "登录状态已失效，请在浏览器中重新登录抖音创作者中心", {
        phase: PHASES.PAGE_PROBE,
        selectorTrace,
        outcome: "BLOCKED"
      });
    }
    await sleep(500);
  }

  return createFailure("PAGE_NOT_READY", "聊天页面等待 45 秒后仍未加载完成，本次保留页面并等待下次巡检，不执行刷新", {
    phase: PHASES.PAGE_PROBE,
    selectorTrace
  });
}

function classifyMatches(items, target) {
  const normalizedTarget = normalizeForMatch(target);
  const mapped = items
    .map((item) => ({
      node: item,
      name: getConversationName(item),
      selected: isSelectedConversation(item),
      identity: getConversationIdentity(item)
    }))
    .filter((item) => item.name);

  return mapped.filter((item) => normalizeForMatch(item.name) === normalizedTarget);
}

function conversationKey(item, list) {
  const listRect = list?.getBoundingClientRect();
  const itemRect = item.node?.getBoundingClientRect();
  const approximateTop = listRect && itemRect
    ? Math.round((list?.scrollTop || 0) + itemRect.top - listRect.top)
    : 0;
  return item.identity
    ? `identity:${item.identity}`
    : `name:${normalizeForMatch(item.name)}|top:${approximateTop}`;
}

async function scanMatchingConversations(target, selectorTrace) {
  const list = await waitFor(() => findConversationList(selectorTrace), WAIT_TIMEOUT, 300);
  if (!list) {
    return createFailure("CONVERSATION_LIST_MISSING", "没有找到会话列表，页面可能尚未准备好", {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }

  list.scrollTop = 0;
  await sleep(300);

  const exactMatches = new Map();
  let lastScrollTop = -1;
  while (true) {
    const items = getClickableConversationItems(selectorTrace);
    const matches = classifyMatches(items, target);
    for (const match of matches) {
      exactMatches.set(conversationKey(match, list), match);
    }

    const maxScrollTop = Math.max(0, list.scrollHeight - list.clientHeight);
    if (list.scrollTop >= maxScrollTop || list.scrollTop === lastScrollTop) {
      break;
    }

    lastScrollTop = list.scrollTop;
    list.scrollTop = Math.min(maxScrollTop, list.scrollTop + Math.max(list.clientHeight - 40, 220));
    list.dispatchEvent(new Event("scroll", { bubbles: true }));
    await sleep(500);
  }

  const matches = [...exactMatches.entries()].map(([locatorKey, match]) => ({
    ...match,
    locatorKey
  }));
  return { ok: true, matches, selectorTrace };
}

async function discoverTargetConversations(target, selectorTrace) {
  const scan = await scanMatchingConversations(target, selectorTrace);
  if (!scan.ok) {
    return scan;
  }
  if (!scan.matches.length) {
    return createFailure("TARGET_NOT_FOUND", `左侧列表未找到目标用户：${target}`, {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }

  const conversations = scan.matches.map((match) => ({
    query: target,
    name: match.name,
    identity: match.identity || match.locatorKey
  }));

  return {
    ok: true,
    errorCode: "",
    reason: `已匹配到 ${conversations.length} 个会话`,
    conversations
  };
}

async function findTargetConversation(conversation, selectorTrace) {
  const target = conversation.name || conversation.query;
  const expectedIdentity = conversation.identity || "";
  const scan = await scanMatchingConversations(target, selectorTrace);
  if (!scan.ok) return scan;
  if (!scan.matches.length) {
    return createFailure("TARGET_NOT_FOUND", `左侧列表未找到目标会话：${target}`, {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }
  if (!expectedIdentity && scan.matches.length > 1) {
    return createFailure("TARGET_AMBIGUOUS", `找到 ${scan.matches.length} 个同名会话，但没有可用于区分的会话标识：${target}`, {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }
  let uniqueMatch = expectedIdentity
    ? scan.matches.find((match) => match.identity === expectedIdentity || match.locatorKey === expectedIdentity)
    : scan.matches.length === 1 ? scan.matches[0] : null;
  if (!uniqueMatch && scan.matches.length === 1) {
    // 旧版页面没有稳定会话标识，标识里带着"名称+滚动位置"；新消息把列表重排后位置会变。
    // 名称在整份列表中唯一时仍然可以安全定位，不因为位置漂移放弃该目标。
    uniqueMatch = scan.matches[0];
    selectorTrace.push("target-match:unique-name-fallback");
  }
  if (!uniqueMatch) {
    return createFailure("TARGET_CHANGED", `目标用户“${target}”的会话标识已变化；未发送`, {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }

  const list = await waitFor(() => findConversationList(selectorTrace), WAIT_TIMEOUT, 300);
  if (!list) {
    return createFailure("CONVERSATION_LIST_MISSING", "没有找到会话列表，页面可能尚未准备好", {
      phase: PHASES.LOCATING_TARGET,
      selectorTrace
    });
  }

  list.scrollTop = 0;
  await sleep(300);
  let lastScrollTop = -1;
  while (true) {
    const items = getClickableConversationItems(selectorTrace)
      .map((node) => ({ node, name: getConversationName(node), identity: getConversationIdentity(node) }))
      .filter((item) => item.name && normalizeForMatch(item.name) === normalizeForMatch(target));
    const identityMatch = expectedIdentity && items.find((item) => (
      item.identity === expectedIdentity || conversationKey(item, list) === expectedIdentity
    ));
    // 与首次扫描保持一致：名称在列表中唯一时，位置标识漂移不影响定位。
    const uniqueNameMatch = !identityMatch && items.length === 1 ? items[0] : null;
    const match = identityMatch || uniqueNameMatch;
    if (match) {
      if (uniqueNameMatch) {
        selectorTrace.push("target-locate:unique-name-fallback");
      }
      return {
        ok: true,
        target,
        node: match.node,
        matchedConversationName: match.name,
        selectorTrace
      };
    }

    const maxScrollTop = Math.max(0, list.scrollHeight - list.clientHeight);
    if (list.scrollTop >= maxScrollTop || list.scrollTop === lastScrollTop) {
      return createFailure("TARGET_NOT_FOUND", `左侧列表未找到目标会话：${target}`, {
        phase: PHASES.LOCATING_TARGET,
        selectorTrace
      });
    }
    lastScrollTop = list.scrollTop;
    list.scrollTop = Math.min(maxScrollTop, list.scrollTop + Math.max(list.clientHeight - 40, 220));
    list.dispatchEvent(new Event("scroll", { bubbles: true }));
    await sleep(500);
  }
}

function findRenderedRow(conversation, list, selectorTrace) {
  const target = conversation?.name || conversation?.query || "";
  const expectedIdentity = conversation?.identity || "";
  const rows = getClickableConversationItems(selectorTrace)
    .map((node) => ({ node, name: getConversationName(node), identity: getConversationIdentity(node) }))
    .filter((row) => row.name && normalizeForMatch(row.name) === normalizeForMatch(target));
  if (!rows.length) {
    return null;
  }
  if (!expectedIdentity) {
    return rows.length === 1 ? rows[0] : null;
  }
  const byIdentity = rows.find((row) => row.identity === expectedIdentity
    || conversationKey(row, list) === expectedIdentity);
  if (byIdentity) {
    return byIdentity;
  }
  // 与 findTargetConversation 一致：名称唯一时允许位置标识漂移。
  return rows.length === 1 ? rows[0] : null;
}

function pointerInsideViewport(bounds) {
  if (!bounds) {
    return false;
  }
  const x = bounds.x + bounds.width / 2;
  const y = bounds.y + bounds.height / 2;
  return x >= 1 && y >= 1 && x <= window.innerWidth - 1 && y <= window.innerHeight - 1;
}

function pointerHitsRow(node, bounds) {
  if (!node || !bounds || !pointerInsideViewport(bounds)) {
    return false;
  }
  const x = bounds.x + bounds.width / 2;
  const y = bounds.y + bounds.height / 2;
  const hit = document.elementFromPoint(x, y);
  return Boolean(hit) && (hit === node || node.contains(hit));
}

function describeHitTest(node, bounds) {
  if (!bounds) {
    return "无可用坐标";
  }
  const x = Math.round(bounds.x + bounds.width / 2);
  const y = Math.round(bounds.y + bounds.height / 2);
  const hit = document.elementFromPoint(x, y);
  const hitText = hit ? `${hit.tagName}.${classNameOf(hit).slice(0, 40)}` : "无元素";
  return `点击点=(${x},${y})，视口=${window.innerWidth}x${window.innerHeight}，命中=${hitText}`;
}

async function revealConversationRow(conversation, list, selectorTrace, fallbackNode) {
  let row = findRenderedRow(conversation, list, selectorTrace);
  if (!row && fallbackNode && document.contains(fallbackNode)) {
    // 列表已定位到该行，但按身份重新匹配失败时，仍然使用已定位到的节点。
    row = {
      node: fallbackNode,
      name: getConversationName(fallbackNode),
      identity: getConversationIdentity(fallbackNode)
    };
    selectorTrace.push("target-row:fallback-node");
  }
  if (!row) {
    return { ok: false, reason: "无法在列表中重新定位该行", diagnostic: "行未渲染" };
  }

  let bounds = elementBounds(row.node);
  if (!bounds) {
    return { ok: false, reason: "目标行当前不可见", diagnostic: "行无尺寸" };
  }
  if (pointerInsideViewport(bounds) && pointerHitsRow(row.node, bounds)) {
    return { ok: true, node: row.node, bounds };
  }
  const diagnostic = describeHitTest(row.node, bounds);

  // 会话项可能被滚动容器裁剪（在窗口内但不在列表的可视区里），也可能被其它元素挡住：
  // 这时点击坐标会落在页面其他位置。先把它滚进可视区并重新做命中确认。
  try {
    row.node.scrollIntoView({ block: "center", inline: "nearest" });
  } catch (error) {
    // 元素已被重绘时继续使用容器滚动兜底。
  }
  await sleep(350);
  row = findRenderedRow(conversation, list, selectorTrace)
    || (document.contains(row.node) ? row : null);
  bounds = row ? elementBounds(row.node) : null;
  if (bounds && pointerInsideViewport(bounds) && pointerHitsRow(row.node, bounds)) {
    selectorTrace.push("target-row:scrolled-into-view");
    return { ok: true, node: row.node, bounds };
  }

  if (row && list && canScrollVertically(list) && bounds) {
    const listRect = list.getBoundingClientRect();
    const rowRect = row.node.getBoundingClientRect();
    const currentScrollTop = list.scrollTop || 0;
    const centeredScrollTop = Math.max(0, Math.min(
      list.scrollHeight - list.clientHeight,
      currentScrollTop + (rowRect.top - listRect.top) - (list.clientHeight - rowRect.height) / 2));
    if (Math.abs(centeredScrollTop - currentScrollTop) > 1) {
      list.scrollTop = centeredScrollTop;
      list.dispatchEvent(new Event("scroll", { bubbles: true }));
      await sleep(350);
      row = findRenderedRow(conversation, list, selectorTrace)
        || (document.contains(row.node) ? row : null);
      bounds = row ? elementBounds(row.node) : null;
      if (bounds && pointerInsideViewport(bounds) && pointerHitsRow(row.node, bounds)) {
        selectorTrace.push("target-row:scrolled-by-container");
        return { ok: true, node: row.node, bounds };
      }
    }
  }

  // 只要点击坐标落在视口内就允许点击：行内布局、浮层和命中解析差异不应让整份名单无法发送，
  // 是否真的切换到目标会话仍由 verify-target-switch 判定。
  if (row && bounds && pointerInsideViewport(bounds)) {
    selectorTrace.push("target-row:hit-test-inconclusive");
    return { ok: true, node: row.node, bounds };
  }
  return { ok: false, reason: "不在点击位置且无法滚动到可视范围", diagnostic };
}

function editorText(editor) {
  return normalize(editor.innerText || editor.textContent);
}

function sendSessions() {
  window.__douyinAutoSparkSendSessions = window.__douyinAutoSparkSendSessions || {};
  return window.__douyinAutoSparkSendSessions;
}

function elementBounds(element) {
  if (!element || !visible(element)) {
    return null;
  }
  const rect = element.getBoundingClientRect();
  return { x: rect.x, y: rect.y, width: rect.width, height: rect.height };
}

function exactOutgoingMessageElements(messageText) {
  const expected = normalize(messageText);
  if (!expected) {
    return [];
  }
  const saasOutgoingItems = Array.from(document.querySelectorAll("[class*='messageMessageBoxmessageBox']"))
    .filter((item) => item.querySelector("[class*='messageMessageBoxisFromMe']"));
  const outgoingItems = dedupeElements([
    ...Array.from(document.querySelectorAll("[class*='box-item-'][class*='is-me-']")),
    ...saasOutgoingItems
  ]);
  return dedupeElements(outgoingItems).filter((item) => {
    if (!visible(item)) {
      return false;
    }
    const textNodes = Array.from(item.querySelectorAll(
      "[class*='text-item-message-'], [class*='text-prz9K6'], " +
      ".MessageItemTextbubbleTextContent, pre"
    ));
    return textNodes.some((node) => visible(node) && normalize(node.textContent) === expected);
  });
}

function messageFingerprint(element, index) {
  const attributes = ["data-message-id", "data-msg-id", "data-id", "data-key", "data-node-key"];
  let current = element;
  for (let depth = 0; current && depth < 3; depth += 1, current = current.parentElement) {
    for (const attribute of attributes) {
      const value = current.getAttribute?.(attribute);
      if (value) {
        return `${attribute}:${value}`;
      }
    }
  }
  return "";
}

function messageTimestampEpochMillis(element) {
  const nodes = [element, ...Array.from(element.querySelectorAll("[data-timestamp], [data-time], time[datetime]"))];
  let current = element.parentElement;
  for (let depth = 0; current && depth < 2; depth += 1, current = current.parentElement) {
    nodes.push(current);
  }
  for (const node of dedupeElements(nodes)) {
    for (const attribute of ["data-timestamp", "data-time", "datetime"]) {
      const raw = node.getAttribute?.(attribute);
      if (!raw) continue;
      const numeric = Number(raw);
      if (Number.isFinite(numeric) && numeric > 0) {
        return numeric < 100000000000 ? numeric * 1000 : numeric;
      }
      const parsed = Date.parse(raw);
      if (Number.isFinite(parsed)) {
        return parsed;
      }
    }
  }
  return 0;
}

function messageIsPending(element) {
  const saasStatus = element.querySelector(
    ".ContentSideSendStatussending, [class*='SendStatussending'], .im-saas-message-spin"
  );
  if (saasStatus && visible(saasStatus)) {
    return true;
  }

  const status = element.querySelector("[class*='box-item-message-status-']");
  if (!status) {
    return false;
  }
  const signal = `${status.className || ""} ${status.textContent || ""} ${status.getAttribute("title") || ""} ${status.getAttribute("aria-label") || ""}`.toLowerCase();
  return Boolean(status.querySelector("[class*='sending-']")) || /发送中|正在发送|sending|loading/.test(signal);
}

function messageHasExplicitFailure(element) {
  const saasStatus = element.querySelector(
    ".ContentSideSendStatusretry, [class*='SendStatusfailed'], [class*='SendStatusrejected']"
  );
  if (saasStatus && visible(saasStatus)) {
    return true;
  }

  const status = element.querySelector("[class*='box-item-message-status-']");
  if (!status || !visible(status)) {
    return false;
  }
  const signal = `${status.className || ""} ${status.textContent || ""} ${status.getAttribute("title") || ""} ${status.getAttribute("aria-label") || ""}`.toLowerCase();
  return /发送失败|发送未成功|重新发送|点击重试|send-fail|failed|error/.test(signal);
}

function captureMessageEvidence(messageText) {
  const elements = exactOutgoingMessageElements(messageText);
  const pendingElements = elements.filter(messageIsPending);
  const failedElements = elements.filter(messageHasExplicitFailure);
  const deliverableElements = elements.filter((element) => !pendingElements.includes(element) && !failedElements.includes(element));
  const fingerprintOf = (element) => messageFingerprint(element, elements.indexOf(element));
  return {
    elements,
    count: elements.length,
    fingerprints: elements.map(messageFingerprint).filter(Boolean),
    pendingElements,
    failedElements,
    deliverableElements,
    pendingFingerprints: pendingElements.map(fingerprintOf).filter(Boolean),
    failedFingerprints: failedElements.map(fingerprintOf).filter(Boolean),
    deliverableFingerprints: deliverableElements.map(fingerprintOf).filter(Boolean),
    deliverableTimestamps: deliverableElements.map(messageTimestampEpochMillis).filter((value) => value > 0),
    pendingCount: pendingElements.length,
    failedCount: failedElements.length,
    deliverableCount: deliverableElements.length
  };
}

async function prepareTarget(input) {
  const selectorTrace = [];
  const attemptId = input.attemptId || `尝试-${Date.now()}`;
  const probe = await waitForPageReady(selectorTrace);
  if (!probe.ok) {
    probe.attemptId = attemptId;
    return probe;
  }
  const targetInfo = await findTargetConversation(input.target || {}, selectorTrace);
  if (!targetInfo.ok) {
    targetInfo.attemptId = attemptId;
    return targetInfo;
  }
  const list = await waitFor(() => findConversationList(selectorTrace), WAIT_TIMEOUT, 300);
  const revealed = await revealConversationRow(input.target || {}, list, selectorTrace, targetInfo.node);
  if (!revealed.ok) {
    return createFailure("TARGET_NOT_IN_VIEW",
      `目标会话“${targetInfo.matchedConversationName}”${revealed.reason}，未执行点击`
        + (revealed.diagnostic ? `（${revealed.diagnostic}）` : ""), {
        phase: PHASES.LOCATING_TARGET,
        attemptId,
        selectorTrace
      });
  }
  const actionBounds = revealed.bounds;
  sendSessions()[attemptId] = {
    targetInfo: { ...targetInfo, node: revealed.node },
    conversation: input.target || {},
    messageText: input.settings?.messageText || "",
    actionBounds,
    selectorTrace
  };
  return {
    ok: true,
    success: false,
    skipped: false,
    outcome: "PREPARED",
    attemptId,
    phase: PHASES.LOCATING_TARGET,
    actionBounds,
    matchedConversationName: targetInfo.matchedConversationName,
    selectorTrace
  };
}

async function verifyTargetSwitch(input) {
  const attemptId = input.attemptId || "";
  const session = sendSessions()[attemptId];
  if (!session) {
    return createFailure("SEND_SESSION_MISSING", "当前发送操作已失效", { attemptId });
  }
  const selectorTrace = session.selectorTrace;
  const targetInfo = session.targetInfo;
  const target = targetInfo.target;
  const switched = await waitFor(() => {
    const headerName = getCurrentChatTarget(selectorTrace);
    const selectedName = getSelectedConversationName(selectorTrace);
    const selectedItem = getClickableConversationItems(selectorTrace).find(isSelectedConversation);
    const selectedIdentity = getConversationIdentity(selectedItem);
    const selectedBounds = elementBounds(selectedItem);
    const identityConfirmed = Boolean(session.conversation.identity)
      && selectedIdentity === session.conversation.identity;
    const sameRowTolerance = selectedBounds && session.actionBounds
      ? Math.max(3, Math.min(selectedBounds.height, session.actionBounds.height) * 0.3)
      : 0;
    const sameVisualRow = Boolean(selectedBounds)
      && normalizeForMatch(getConversationName(selectedItem)) === normalizeForMatch(target)
      && Math.abs(selectedBounds.y - session.actionBounds.y) <= sameRowTolerance;
    const ordinaryConfirmed = matchesTarget(headerName, target) || matchesTarget(selectedName, target);
    const confirmed = session.conversation.identity
      ? identityConfirmed || sameVisualRow
      : ordinaryConfirmed;
    return confirmed ? { headerName, selectedName } : null;
  }, WAIT_TIMEOUT, 250);
  if (!switched) {
    const currentChatTarget = getCurrentChatTarget(selectorTrace);
    const selectedConversation = getSelectedConversationName(selectorTrace);
    const actualState = `当前聊天标题：${currentChatTarget || "未识别"}；当前选中会话：${selectedConversation || "未识别"}`;
    return createFailure("CONVERSATION_SWITCH_UNCONFIRMED", `无法确认已切换到目标会话：${targetInfo.matchedConversationName}。${actualState}`, {
      phase: PHASES.SWITCHING_TARGET,
      attemptId,
      currentChatTarget,
      selectedConversation,
      matchedConversationName: targetInfo.matchedConversationName,
      selectorTrace
    });
  }
  const securityPrompt = detectSecurityPrompt();
  if (securityPrompt) {
    return createFailure("SECURITY_CHECK_REQUIRED", "页面要求人工完成安全验证", {
      phase: PHASES.SWITCHING_TARGET,
      attemptId,
      outcome: "BLOCKED",
      securityPrompt,
      selectorTrace
    });
  }
  const editor = await waitFor(() => findEditor(selectorTrace), WAIT_TIMEOUT, 250);
  const sendButton = await waitFor(() => findSendButton(selectorTrace), WAIT_TIMEOUT, 250);
  if (!editor || !sendButton) {
    return createFailure(!editor ? "EDITOR_NOT_FOUND" : "SEND_BUTTON_NOT_FOUND", !editor ? "没有找到输入框" : "没有找到发送按钮", {
      phase: PHASES.TYPING_MESSAGE,
      attemptId,
      selectorTrace
    });
  }
  const baseline = captureMessageEvidence(session.messageText);
  session.baselineCount = baseline.count;
  session.baselinePendingCount = baseline.pendingCount;
  session.baselineFailedCount = baseline.failedCount;
  session.baselineDeliverableCount = baseline.deliverableCount;
  session.baselineFingerprints = baseline.fingerprints;
  session.baselineDeliverableTimestamps = baseline.deliverableTimestamps;
  session.currentChatTarget = switched.headerName || targetInfo.matchedConversationName;
  return {
    ok: true,
    success: false,
    skipped: false,
    outcome: "READY",
    attemptId,
    phase: PHASES.TYPING_MESSAGE,
    currentChatTarget: session.currentChatTarget,
    selectedConversation: switched.selectedName,
    matchedConversationName: targetInfo.matchedConversationName,
    baselineMessageCount: baseline.count,
    baselineFingerprints: baseline.fingerprints,
    baselineMessageTimestamps: baseline.deliverableTimestamps,
    editorBounds: elementBounds(editor),
    sendButtonBounds: elementBounds(sendButton),
    sendButtonDisabled: isSendButtonDisabled(sendButton),
    selectorTrace
  };
}

async function validateMessageInput(input) {
  const attemptId = input.attemptId || "";
  const session = sendSessions()[attemptId];
  const observed = await waitFor(() => {
    const editor = session ? findEditor(session.selectorTrace) : null;
    if (!session || !editor || editorText(editor) !== normalize(session.messageText)) {
      return null;
    }
    const sendButton = findSendButton(session.selectorTrace);
    if (!sendButton || !visible(sendButton) || isSendButtonDisabled(sendButton)) {
      return null;
    }
    return { editor, sendButton };
  }, 3000, 100);
  if (!observed) {
    const editor = session ? findEditor(session.selectorTrace) : null;
    if (!session || !editor || editorText(editor) !== normalize(session.messageText)) {
      return createFailure("EDITOR_WRITE_FAILED", "逐字输入后输入框内容与预期不一致", {
        phase: PHASES.TYPING_MESSAGE,
        attemptId,
        selectorTrace: session?.selectorTrace || []
      });
    }
    const sendButton = findSendButton(session.selectorTrace);
    if (!sendButton || !visible(sendButton)) {
      return createFailure("SEND_BUTTON_NOT_FOUND", "逐字输入后没有找到实际发送按钮", {
        phase: PHASES.SENDING_MESSAGE,
        attemptId,
        selectorTrace: session.selectorTrace
      });
    }
    return createFailure("SEND_BUTTON_DISABLED", "逐字输入后发送按钮仍不可用，未执行发送", {
      phase: PHASES.SENDING_MESSAGE,
      attemptId,
      selectorTrace: session.selectorTrace
    });
  }

  return {
    ok: true,
    success: false,
    skipped: false,
    outcome: "READY",
    attemptId,
    editorBounds: elementBounds(observed.editor),
    sendButtonBounds: elementBounds(observed.sendButton),
    sendButtonDisabled: false,
    selectorTrace: session.selectorTrace
  };
}

async function verifyMessageSend(input) {
  const attemptId = input.attemptId || "";
  const session = sendSessions()[attemptId];
  if (!session) {
    return createFailure("SEND_SESSION_MISSING", "发送后的核验上下文已失效", { attemptId });
  }
  const clickedAtEpochMillis = Number(input.clickedAtEpochMillis) || Date.now();
  const observed = await waitFor(() => {
    const securityPrompt = detectSecurityPrompt();
    if (securityPrompt) {
      return { securityPrompt };
    }
    const currentTarget = getCurrentChatTarget(session.selectorTrace);
    if (currentTarget && !matchesTarget(currentTarget, session.targetInfo.target)) {
      return null;
    }
    const evidence = captureMessageEvidence(session.messageText);
    const newDeliverableFingerprints = evidence.deliverableFingerprints
      .filter((fingerprint) => !session.baselineFingerprints.includes(fingerprint));
    const countIncreased = evidence.count > session.baselineCount;
    const newPending = evidence.pendingCount > session.baselinePendingCount
      || evidence.pendingFingerprints.some((fingerprint) => !session.baselineFingerprints.includes(fingerprint));
    const newFailed = evidence.failedCount > session.baselineFailedCount
      || evidence.failedFingerprints.some((fingerprint) => !session.baselineFingerprints.includes(fingerprint));
    if (newFailed) {
      return { evidence, failed: true };
    }
    const deliverableCountIncreased = evidence.deliverableCount > session.baselineDeliverableCount;
    const hasRecentDeliverable = evidence.deliverableTimestamps.some((timestamp) =>
      timestamp >= clickedAtEpochMillis - 10000 && !session.baselineDeliverableTimestamps.includes(timestamp));
    if ((newDeliverableFingerprints.length > 0 || (countIncreased && deliverableCountIncreased) || hasRecentDeliverable) && !newPending) {
      return { evidence, confirmed: true };
    }
    return null;
  }, 15000, 250);
  const editor = findEditor(session.selectorTrace);
  const inputCleared = !editor || !editorText(editor);
  if (observed?.securityPrompt) {
    return createFailure("SECURITY_CHECK_REQUIRED", "发送后页面要求人工完成安全验证", {
      phase: PHASES.SENDING_MESSAGE,
      attemptId,
      outcome: "BLOCKED",
      securityPrompt: observed.securityPrompt,
      selectorTrace: session.selectorTrace
    });
  }
  if (observed?.failed) {
    return createFailure("MESSAGE_SEND_REJECTED", "页面显示本次消息发送失败", {
      phase: PHASES.SENDING_MESSAGE,
      attemptId,
      selectorTrace: session.selectorTrace
    });
  }
  if (!observed?.confirmed) {
    const evidence = captureMessageEvidence(session.messageText);
    return {
      ok: true,
      success: true,
      skipped: false,
      outcome: "UNCERTAIN",
      phase: PHASES.COMPLETED,
      deliveryStatus: "uncertain",
      reason: "发送动作已触发，但没有检测到新增己方消息气泡",
      attemptId,
      clickedAtEpochMillis,
      inputCleared,
      baselineMessageCount: session.baselineCount,
      observedMessageCount: evidence.count,
      baselineFingerprints: session.baselineFingerprints,
      baselineMessageTimestamps: session.baselineDeliverableTimestamps,
      observedFingerprints: evidence.fingerprints,
      currentChatTarget: session.currentChatTarget,
      matchedConversationName: session.targetInfo.matchedConversationName,
      selectorTrace: session.selectorTrace
    };
  }
  return {
    ok: true,
    success: true,
    skipped: false,
    outcome: "CONFIRMED",
    phase: PHASES.COMPLETED,
    deliveryStatus: "confirmed",
    reason: "已检测到本次新增的己方消息气泡",
    attemptId,
    clickedAtEpochMillis,
    inputCleared,
    baselineMessageCount: session.baselineCount,
    observedMessageCount: observed.evidence.count,
    baselineFingerprints: session.baselineFingerprints,
    baselineMessageTimestamps: session.baselineDeliverableTimestamps,
    observedFingerprints: observed.evidence.fingerprints,
    currentChatTarget: session.currentChatTarget,
    matchedConversationName: session.targetInfo.matchedConversationName,
    selectorTrace: session.selectorTrace
  };
}

async function runDouyinAutoSpark(input) {
  if (input.action === "discover") {
    const selectorTrace = [];
    const probe = await waitForPageReady(selectorTrace);
    if (!probe.ok) {
      return probe;
    }
    return await discoverTargetConversations(input.target || "", selectorTrace);
  }
  if (input.action === "prepare-target") {
    return await prepareTarget(input);
  }
  if (input.action === "verify-target-switch") {
    return await verifyTargetSwitch(input);
  }
  if (input.action === "validate-message-input") {
    return await validateMessageInput(input);
  }
  if (input.action === "verify-message-send") {
    return await verifyMessageSend(input);
  }
  return createFailure("ACTION_UNSUPPORTED", "未识别的页面自动化动作，未执行发送");
}
