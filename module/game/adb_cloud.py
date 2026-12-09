"""国服云·星穹铁道 Android App 的大厅入口；游戏内沿用触屏启动流程。"""
from collections import defaultdict
from dataclasses import dataclass
import math
import random
import re
import time

from module.automation.input_base import input_deadline, observe_input_dispatch
from module.config.platform import get_control_backend, get_ui_profile
from module.game.adb_cloud_progress import CloudQueueProgress
from module.game.adb_transport import AdbError
from module.localization import tr
from module.logger import log
from module.ocr import ocr
from utils.pause import RunStopRequested, pause_ctl


CLOUD_FLOATING_BALL_ERROR_CODE = "cloud_floating_ball"
_CLOUD_FLOATING_BALL_EXCLUSIONS = (
    "开始游戏", "云星穹铁道", "云·星穹铁道", "计费提示", "是否使用星云币时长",
    "正在排队", "排队中", "退出排队", "请选择排队队列", "确认退出游戏",
)
_CLOUD_FLOATING_BALL_STRONG_WORDS = ("返回登录页面", "时长消耗中", "畅玩卡生效中", "畅玩卡无限畅玩中")
_CLOUD_FLOATING_BALL_BILLING_WORDS = ("畅玩卡", "星云币时长", "免费时长")
_CLOUD_SESSION_DURATION = re.compile(r"本次游戏[:：]?\d+(?:小时|分钟)")
_CLOUD_NODE_LABEL = re.compile(r"节点\d+")
_TRANSIENT_FRAME_ERRORS = frozenset({"frame_timeout", "frame_clock_unavailable"})


def is_adb_cloud_mode(config):
    """仅在 ADB / 安卓云·星穹铁道模式下返回 True。"""
    try:
        return get_control_backend(config) == "adb" and getattr(config, "adb_game_client", None) == "cloud"
    except ValueError:
        return False


def cloud_floating_ball_error():
    return AdbError(
        CLOUD_FLOATING_BALL_ERROR_CODE,
        tr("检测到云·星穹铁道悬浮球被触发并遮挡游戏界面，本次任务已中断。"
           "请先在云·星穹铁道中手动将悬浮球移动到不遮挡任何按钮的位置后再重试"),
    )


def has_cloud_floating_ball_panel(rows):
    """根据整屏 OCR 文本判断是否展开了云·星穹铁道悬浮球侧边栏。"""
    if not rows:
        return False
    text = "\n".join(row.text if hasattr(row, "text") else re.sub(r"\s+", "", str(row)) for row in rows)
    if not text or any(word in text for word in _CLOUD_FLOATING_BALL_EXCLUSIONS):
        return False
    if _CLOUD_SESSION_DURATION.search(text) or any(word in text for word in _CLOUD_FLOATING_BALL_STRONG_WORDS):
        return True
    billing_hits = sum(word in text for word in _CLOUD_FLOATING_BALL_BILLING_WORDS)
    if billing_hits >= 2:
        return True
    return bool(_CLOUD_NODE_LABEL.search(text) and (billing_hits >= 1 or "通行证ID" in text))


def is_cloud_floating_ball_open(image):
    return has_cloud_floating_ball_panel(_read_text(image))


def raise_if_cloud_floating_ball(config, auto_instance, *, logger=None, take_screenshot=False):
    """在 ADB / 安卓云·星穹铁道模式下，若检测到悬浮球面板展开则记日志并立即中断。"""
    # 悬浮球是米哈游云·星穹铁道 App 自己的控件，TapTap 云玩没有，不要误判。
    if (not is_adb_cloud_mode(config) or auto_instance is None
            or getattr(config, "adb_game_client", None) == "taptap"):
        return
    pause_ctl.check_stop()
    resolution = get_ui_profile(config).resolution
    frame = getattr(auto_instance, "screenshot", None)
    need_capture = take_screenshot or frame is None or getattr(frame, "size", None) != resolution
    if need_capture:
        deadline = input_deadline.get()
        if deadline is None or time.monotonic() < deadline:
            try:
                captured = auto_instance.take_screenshot()
            except RunStopRequested:
                raise
            except AdbError as error:
                if not error.frame_only and error.code not in _TRANSIENT_FRAME_ERRORS:
                    raise
                log.debug(f"ADB 云悬浮球检测取帧失败：{error}")
                captured = False
            except Exception as error:
                log.debug(f"ADB 云悬浮球检测取帧失败：{error}")
                captured = False
            if captured:
                frame = getattr(auto_instance, "screenshot", None)
    if frame is None or getattr(frame, "size", None) != resolution:
        return
    try:
        detected = is_cloud_floating_ball_open(frame)
    except RunStopRequested:
        raise
    except Exception as error:
        log.debug(f"ADB 云悬浮球检测识别失败：{error}")
        return
    if not detected:
        return
    error = cloud_floating_ball_error()
    (logger or log).error(str(error))
    raise error


@dataclass(frozen=True)
class _Text:
    text: str
    left: float
    top: float
    right: float
    bottom: float

    @property
    def point(self):
        return (self.left + self.right) / 2, (self.top + self.bottom) / 2


def _read_text(image):
    rows = ocr.recognize_multi_lines(image) or ()
    return [_Text(re.sub(r"\s+", "", text), min(x for x, _ in box), min(y for _, y in box),
                  max(x for x, _ in box), max(y for _, y in box))
            for box, (text, score) in rows if score >= 0.65]


def _tap_point(row, rng=random):
    """在 OCR 文字框内随机取一点，而不是每次死点正中心。

    按钮通常比识别到的文字框大，但文字框一定落在按钮内部；留 15% 边距
    避免贴边误触到相邻控件。框过小（窄于 8px / 矮于 8px）时退回中心点，
    仍能由下层的 send_input 抖动打散坐标。
    """
    width = row.right - row.left
    height = row.bottom - row.top
    if width < 8 or height < 8:
        return row.point
    pad_x = max(2.0, width * 0.15)
    pad_y = max(2.0, height * 0.15)
    left, right = row.left + pad_x, row.right - pad_x
    top, bottom = row.top + pad_y, row.bottom - pad_y
    if right <= left or bottom <= top:
        return row.point
    return rng.uniform(left, right), rng.uniform(top, bottom)


def _find(rows, names, region=(0, 0, 1280, 720)):
    left, top, right, bottom = region
    return next((row for row in rows if row.text in names
                 and left <= row.point[0] <= right and top <= row.point[1] <= bottom), None)


def _minutes(rows, label):
    for row in rows:
        if match := re.fullmatch(re.escape(label) + r"(\d+)分钟.*", row.text):
            return int(match[1])
    title = _find(rows, (label,), (40, 350, 650, 700))
    if title is not None:
        for row in rows:
            if (abs(row.left - title.left) < 30 and title.bottom <= row.top < title.bottom + 45
                    and (match := re.search(r"(\d+)分钟", row.text))):
                return int(match[1])
    return None


_PAID_QUEUE_THRESHOLD_MINUTES = 30


def _queue_wait_minutes(rows):
    """读取排队页的预计等待分钟数；识别不到时返回 None。"""
    pattern = re.compile(r"(\d+)\s*(?:[~～\-—至]\s*(\d+))?\s*分钟")

    def parse(text):
        match = pattern.search(text)
        if not match:
            return None
        # “10~20分钟”取上限，“30分钟以上”就是 30。
        return int(match[2] or match[1])

    for title in rows:
        if "预计等待" not in title.text and "预估排队" not in title.text:
            continue
        if (value := parse(title.text)) is not None:
            return value
        # 大厅的时长面板可能透出在排队框下方，取紧挨标题的最近一行。
        candidates = [row for row in rows
                      if title.bottom <= row.top < title.bottom + 45 and abs(row.left - title.left) < 200]
        for row in sorted(candidates, key=lambda item: item.top):
            if (value := parse(row.text)) is not None:
                return value
    return None


def _has_active_pass(rows):
    # tvRemindTime 只显示“42 天”“5 小时”等剩余时间，不能依赖“已激活”之类的标签。
    return any(50 <= row.left < 400 and 400 <= row.top < 700
               and (match := re.fullmatch(r"(?:剩余)?(\d+)(?:天|小时|分钟)", row.text))
               and int(match[1]) > 0 for row in rows)


_CLOUD_LOBBY_ANCHOR_WORDS = (
    "开通畅玩卡", "星云币时长", "购买即赠畅玩卡", "畅玩卡", "通行证ID", "行证ID", "立享快速进入游戏",
)
_CLOUD_START_NORMAL_ROI = (900, 590, 1250, 705)
_CLOUD_START_WIDE_ROI = (420, 320, 1270, 715)


def _ocr_summary(rows, limit=120):
    """生成脱敏后的精简 OCR 文本摘要，供云队列选择与异常回退排查记录。"""
    from utils.privacy import scrub_text

    if not rows:
        return ""
    joined = " | ".join(row.text for row in rows if getattr(row, "text", None))
    cleaned = scrub_text(joined)
    return cleaned[:limit]


def _is_abnormal_lobby_layout(rows, text):
    """识别跨密度迁屏导致控件放大/遮挡「免费时长」的异常云游戏大厅布局。"""
    wide_start = _find(rows, ("开始游戏",), _CLOUD_START_WIDE_ROI)
    if wide_start is None:
        return False
    if not any(word in text for word in _CLOUD_LOBBY_ANCHOR_WORDS):
        return False
    normal_start = _find(rows, ("开始游戏",), _CLOUD_START_NORMAL_ROI)
    return normal_start is None or "免费时长" not in text


class CloudAppStartup:
    def __init__(self, config, timeout, deadline, notify=None, confirm_paid=None, rebuild_lobby=None):
        self.config = config
        # notify(state, progress)：大厅、排队、进入游戏时通知控制器，安卓 App 首页据此显示进度。
        self.notify = notify
        self.confirm_paid = confirm_paid
        self.force_paid = False
        self.paid_prompted = False
        self.rebuild_lobby = rebuild_lobby
        self.timeout = timeout
        self.deadline = deadline
        self.queue_deadline = None
        self.queue_finished = False
        self.next_read = 0.0
        self.next_queue_check = 0.0
        self.attempts = defaultdict(int)
        self.retry_at = defaultdict(float)
        self.wallet_misses = 0
        self.wallet_unknown_logged = False
        self.layout_anomalies = 0
        self.layout_rebuilt = False
        self.paid_time = None
        self.pass_active = False
        self.state = None
        self.progress = CloudQueueProgress(on_progress=lambda progress: self._notify("queue", progress))
        # TapTap 云玩：不认模板、不认坐标，只按 OCR 文字走「启动中 → 重新加载 → 异常退出」状态机。
        self.taptap = getattr(config, "adb_game_client", None) == "taptap"
        self.taptap_cycles = 0
        self.taptap_loading = False

    @property
    def use_paid(self):
        return getattr(self.config, "cloud_game_use_paid_time", False) is True

    @property
    def use_mobile_data(self):
        return getattr(self.config, "cloud_game_use_mobile_data", False) is True

    def _state(self, state, message):
        if self.state != state:
            log.info(message)
            self.state = state
            self._notify(state)

    def _notify(self, state, progress=None):
        if self.notify is None:
            return
        try:
            self.notify(state, progress)
        except RunStopRequested:
            raise
        except Exception as error:
            log.debug(f"ADB 云 App 状态未能交给界面：{error}")

    def _click(self, action, row, inputs):
        pause_ctl.check_stop()
        now = time.monotonic()
        if now >= self.deadline or now < self.retry_at[action]:
            return
        if self.attempts[action] >= 3:
            raise AdbError("cloud_app_input_unconfirmed", tr("云 App 页面持续未响应，已停止本次启动，请检查设备上的云游戏提示"))

        def sent(sent_at):
            self.attempts[action] += 1
            self.retry_at[action] = sent_at + 5

        with observe_input_dispatch(sent, deadline=self.deadline):
            # 大厅 / 排队 / 弹窗上的大按钮不再每次戳同一个像素。
            if inputs.mouse_click(*_tap_point(row)):
                log.info(f"ADB 云 App 已点按{row.text}")

    def game_frame_seen(self):
        if self.queue_deadline is not None and not self.queue_finished:
            self.queue_finished = True
            self.deadline = time.monotonic() + self.timeout
            self._state("game", "ADB 云 App 排队结束，等待游戏进入主界面")

    def check_queue_exit(self, controller):
        if self.queue_deadline is not None and not self.queue_finished and time.monotonic() >= self.next_queue_check:
            self.progress.heartbeat()
            self.next_queue_check = time.monotonic() + 1
            try:
                streaming = controller.is_cloud_streaming(self.deadline)
            except AdbError as error:
                if error.code != "timeout":
                    raise
                log.debug(f"ADB 云 App 队列状态暂时不可用，等待复核：{error}")
                return
            if streaming:
                self.game_frame_seen()

    def _maybe_ask_paid(self, rows, inputs):
        """免费队列预计等待过久时询问一次是否改用星云币快速通道。"""
        if self.paid_prompted or self.force_paid or self.confirm_paid is None or self.use_paid:
            return
        if not (self.paid_time or 0) > 0:
            return
        minutes = _queue_wait_minutes(rows)
        threshold = getattr(self.config, "cloud_game_paid_queue_prompt_minutes", _PAID_QUEUE_THRESHOLD_MINUTES)
        # 达到或超过阈值（默认 30 分钟，即 >= 30）才询问；29 分钟不弹，30 分钟就弹。
        # 区间写法「20~30分钟」由 _queue_wait_minutes 取上限，同样按 30 处理。
        if minutes is None or minutes < threshold:
            return
        self.paid_prompted = True
        try:
            use_paid = bool(self.confirm_paid(minutes))
        except Exception as error:
            log.warning(f"未能询问是否使用星云币时长：{error}")
            return
        if not use_paid:
            log.info(f"免费队列预计等待 {minutes} 分钟，继续免费排队")
            return
        leave = _find(rows, ("退出排队", "取消排队"))
        if leave is None:
            log.warning("用户选择使用星云币时长，但未找到退出排队按钮，继续免费排队")
            return
        log.info(f"免费队列预计等待 {minutes} 分钟，改用星云币时长快速通道")
        self.force_paid = True
        self._click("leave_queue", leave, inputs)

    def handle(self, image, inputs):
        if time.monotonic() < self.next_read:
            return True
        self.next_read = time.monotonic() + 2
        try:
            rows = _read_text(image)
        except RunStopRequested:
            raise
        except Exception as error:
            log.debug(f"ADB 云 App 文字暂时不可用，等待新画面：{error}")
            return True
        pause_ctl.check_stop()
        if time.monotonic() >= self.deadline:
            return True
        text = "\n".join(row.text for row in rows)

        # TapTap 云玩走独立状态机；返回 False 表示已不像是 TapTap 界面，交回外层按游戏模板识别。
        if self.taptap:
            return self._handle_taptap(rows, text, inputs)

        # 加载遮罩会叠加在排队/大厅等对话框上（云 App 起流、切队列时显示“加载中”），
        # 此时 OCR 仍可能读到背景的“请选择排队队列”等文字。必须先于所有可点击分支拦截，
        # 否则会重复点按同一按钮耗尽重试；旧手机 OCR 慢（单次数秒）会放大这个窗口。
        if any(row.text.startswith("游戏加载中") or row.text in ("加载中", "加载中...", "加载中…") for row in rows):
            return True

        if any(word in text for word in ("账号密码", "短信验证码", "安全验证")):
            raise AdbError("manual_action_required", tr("云 App 需要登录或安全验证，本次任务已中断，请先在设备上完成登录"))
        if "是否使用星云币时长进入游戏" in text:
            if not self.use_paid:
                cancel = _find(rows, ("暂不使用",), (160, 180, 1120, 680))
                if cancel:
                    self._click("paid_decline", cancel, inputs)
                    return True
                raise AdbError("cloud_paid_time_disabled", tr("云 App 要求使用星云币时长，当前未允许付费时长，本次任务已中断"))
            confirm = _find(rows, ("确认使用", "确认", "确定"), (160, 180, 1120, 680))
            if confirm:
                self._click("paid_confirm", confirm, inputs)
            return True
        if "退出排队后再次进入将重新排队" in text or ("确认退出" in text and "继续排队" in text):
            confirm = _find(rows, ("确认退出",))
            if confirm:
                self._click("leave_queue_confirm", confirm, inputs)
            return True
        if any(word in text for word in ("时长不足", "星云币不足", "时长已用尽", "免费时长已耗尽", "游戏时间已耗尽")):
            raise AdbError("cloud_time_exhausted", tr("云 App 可用时长不足，本次任务已中断，请在云·星穹铁道 App 中检查剩余时长"))

        if "计费提示" in text and "本次游戏将使用畅玩卡无限畅玩" in text:
            enter = next((row for row in rows if re.fullmatch(r"进入游戏(?:[（(]\d+[sS秒][）)])?", row.text)
                          and 160 < row.point[0] < 1120 and 180 < row.point[1] < 680), None)
            if enter:
                self._click("pass_confirm", enter, inputs)
            return True
        if "网络提示" in text or "移动网络" in text:
            # 启动前的提示按钮是「使用流量开始游戏」「返回主界面」，游戏中是「使用流量进行游戏」「退出游戏」。
            proceed = _find(rows, ("使用流量进行游戏", "使用流量开始游戏"), (160, 180, 1120, 680))
            leave = _find(rows, ("退出游戏", "返回主界面"), (160, 180, 1120, 680))
            if self.use_mobile_data:
                if proceed:
                    self._click("mobile_network", proceed, inputs)
                return True
            if proceed or leave:
                if leave:
                    self._click("mobile_network_leave", leave, inputs)
                raise AdbError("cloud_mobile_data_disabled", tr(
                    "云 App 提示正在使用移动数据，当前设置不允许用流量玩云游戏，本次任务已中断。"
                    "连上 Wi-Fi 后重试，或在设置里打开「允许使用移动数据」"))
            return True
        if "连接中断" in text:
            leave = _find(rows, ("退出游戏",), (160, 180, 1120, 680))
            if leave:
                self._click("disconnect_exit", leave, inputs)
            return True

        normal = _find(rows, ("普通队列",), (160, 120, 1120, 690))
        priority = _find(rows, ("星云币时长快速通道队列", "畅玩卡快速通道队列"), (160, 120, 1120, 690))
        if "请选择排队队列" in text or (normal and priority):
            # 快速通道只消耗星云币，不能使用免费时长；余额不足时仍走普通队列。
            prior = self.force_paid or self.pass_active or (self.use_paid and (self.paid_time or 0) > 0)
            queue = priority if prior else normal
            if queue:
                log.debug(
                    f"ADB 云 App 队列选择：target={queue.text} pass={self.pass_active} "
                    f"use_paid={self.use_paid} paid_time={self.paid_time} summary={_ocr_summary(rows)}"
                )
                self._click("select_queue", queue, inputs)
            return True
        if any(word in text for word in ("正在排队", "排队中", "前方还有", "预计等待", "退出排队")):
            if self.queue_deadline is None:
                try:
                    minutes = float(getattr(self.config, "cloud_game_max_queue_time", 60))
                    seconds = minutes * 60
                    if not math.isfinite(seconds) or minutes < 0:
                        raise ValueError
                except (TypeError, ValueError, OverflowError) as error:
                    raise AdbError("cloud_queue_time_config", tr("cloud_game_max_queue_time 必须是有限的非负分钟数")) from error
                self.queue_deadline = time.monotonic() + seconds
                self.deadline = self.queue_deadline
            if not self.queue_finished:
                # 已进入排队，之前的点击已生效；重回大厅后使用新的重试额度，排队总时限沿用。
                self.attempts.clear()
                self.retry_at.clear()
                self._state("queue", "ADB 云 App 正在排队，等待进入游戏")
                self.progress.observe(rows)
                self._maybe_ask_paid(rows, inputs)
            return True

        if any(word in text for word in ("网络连接失败", "网络错误", "连接已断开", "连接超时")):
            retry = _find(rows, ("重试", "重新连接", "确认"), (240, 180, 1040, 680))
            if retry:
                self._click("reconnect", retry, inputs)
            return True
        claim = _find(rows, ("领取", "立即领取"), (240, 180, 1040, 680))
        if claim and "免费时长" in text and any(word in text for word in ("每日", "赠送")):
            self._click("claim", claim, inputs)
            return True
        reward_close = _find(rows, ("点击空白区域关闭",), (0, 400, 1280, 720))
        if reward_close and "免费时长" in text:
            self._click("reward_close", reward_close, inputs)
            return True
        if "计费提示" in text:
            return True
        entry = _find(rows, ("点击任意处开始游戏", "点击任意地方登录", "进入游戏"), (160, 150, 1120, 710))
        if entry:
            self._click("login_entry", entry, inputs)
            return True
        start = _find(rows, ("开始游戏",), _CLOUD_START_NORMAL_ROI)
        if start and "免费时长" in text:
            self.layout_anomalies = 0
            if self.state == "queue":
                log.warning(
                    f"ADB 云 App 从排队界面回退到大厅（attempts={dict(self.attempts)}，summary={_ocr_summary(rows)}）"
                )
            self._state("lobby", "ADB 云 App 已登录，准备进入游戏")
            free, paid = _minutes(rows, "免费时长"), _minutes(rows, "星云币时长")
            self.paid_time = paid
            self.pass_active = _has_active_pass(rows)
            # 云·星穹铁道 4.7.x 的大厅把「免费时长」做成灰色占位，OCR 只能读到标签、
            # 读不到分钟数；这是正常 UI，不是故障。旧逻辑读不到三次就抛
            # cloud_time_unreadable 中断本轮，把能正常开始的游戏挡在门外。
            # 画面有「开始游戏」且没有「时长不足/已用尽」字样时，照常点击开始，
            # 由云 App 自己判定可用时长；真不足时上面的分支仍会正确报时长不足。
            if not self.pass_active and not self.use_paid and free is None:
                if not self.wallet_unknown_logged:
                    self.wallet_unknown_logged = True
                    log.info("云 App 大厅未显示免费时长数值（新版占位样式），照常点击「开始游戏」，由云 App 判定可用时长")
            if not self.pass_active and free == 0:
                if not self.use_paid:
                    raise AdbError("cloud_time_exhausted", tr("云 App 的免费时长已用完。要用星云币时长继续，请在设置里打开「使用付费时长」"))
                if paid == 0:
                    raise AdbError("cloud_time_exhausted", tr("云 App 的免费时长和星云币时长均已用完，本次任务已中断"))
            self._click("start", start, inputs)
            return True
        if _is_abnormal_lobby_layout(rows, text):
            # 严禁在缺少免费时长信息或控件错位时盲点开始游戏，优先尝试一次受控冷重建。
            self.layout_anomalies += 1
            if self.layout_anomalies >= 2:
                if not self.layout_rebuilt and callable(self.rebuild_lobby):
                    self.layout_rebuilt = True
                    self.layout_anomalies = 0
                    self.attempts.clear()
                    self.retry_at.clear()
                    self.wallet_misses = 0
                    rebuilt = self.rebuild_lobby(self.deadline)
                    if rebuilt:
                        self.next_read = time.monotonic() + 4
                        return True
                if self.layout_rebuilt or self.layout_anomalies >= 3:
                    raise AdbError(
                        "cloud_time_unreadable",
                        tr("检测到云游戏大厅排版异常，无法确认免费时长，本次启动已中断，请彻底关闭云·星穹铁道后重试"),
                    )
            return True
        self.layout_anomalies = 0
        return False

    _TAPTAP_QUEUE_WORDS = ("排队", "前方还有", "预计等待", "当前排队")
    _TAPTAP_REENTRY_WORDS = ("系统检测到游戏异常退出", "是否重新进入")
    _TAPTAP_UPDATE_WORDS = ("版本更新", "发现新版本", "需要更新", "立即更新")

    @staticmethod
    def _taptap_queue_seconds(config):
        try:
            seconds = float(getattr(config, "cloud_game_max_queue_time", 60)) * 60
            if not math.isfinite(seconds) or seconds < 0:
                raise ValueError
        except (TypeError, ValueError, OverflowError) as error:
            raise AdbError("cloud_queue_time_config", tr("cloud_game_max_queue_time 必须是有限的非负分钟数")) from error
        return seconds

    def _taptap_cycle_error(self):
        return AdbError(
            "taptap_cloud_launch_failed",
            tr("TapTap 云玩没能进入游戏：已经重复 {cycles} 轮「游戏启动中 → 重新加载 → 是否重新进入」仍未成功，"
               "这是 TapTap 侧云玩排队 / 串流的问题，不是小助手的配置或识别问题，本轮已停止。\n"
               "建议：稍后再试、错开排队高峰、检查网络，或把游戏客户端切回「云·星穹铁道」官方 App。"
               "需要反馈时，请先点「反馈」复制这一轮的记录。").format(cycles=self.taptap_cycles),
        )

    def _handle_taptap(self, rows, text, inputs):
        """TapTap 云玩启动流程。全部靠文字子串判定，不用任何模板图，也不新增截图资源。"""
        # ① OCR 读到「启动失败」：按维护者要求直接退出，不点重试、不重排队。
        if "启动失败" in text:
            raise AdbError("taptap_cloud_launch_failed", tr(
                "TapTap 云玩提示「启动失败」，这是 TapTap 侧云玩串流的问题，本轮已直接停止，不重试也不重新排队。\n"
                "建议稍后再试、错开排队高峰，或把游戏客户端切回「云·星穹铁道」官方 App。"))

        # ② 「系统检测到游戏异常退出，是否重新进入？」：点一次确定，第二遍直接报错认输。
        if any(word in text for word in self._TAPTAP_REENTRY_WORDS):
            self.taptap_cycles += 1
            if self.taptap_cycles >= 2:
                raise self._taptap_cycle_error()
            confirm = _find(rows, ("确定", "确认"), (0, 0, 1280, 720))
            if confirm is not None:
                self.attempts.clear()
                self.retry_at.clear()
                self._click("taptap_reenter", confirm, inputs)
            self.taptap_loading = False
            self._state("game", "TapTap 云玩第 {n} 轮重新进入，等待游戏画面".format(n=self.taptap_cycles))
            return True

        # ③ 等太久右下角多出「重新加载」：点一下，让它自己往下走（不点「重试」）。
        if "重新加载" in text or "重新载入" in text:
            reload_row = _find(rows, ("重新加载", "重新载入"), (0, 0, 1280, 720))
            if reload_row is not None:
                self.attempts.clear()
                self.retry_at.clear()
                self._click("taptap_reload", reload_row, inputs)
            return True

        # ④ 排队页：沿用最大排队时限，只读播报进度（TapTap 没有星云币通道，不套付费询问）。
        if any(word in text for word in self._TAPTAP_QUEUE_WORDS):
            if self.queue_deadline is None:
                self.queue_deadline = time.monotonic() + self._taptap_queue_seconds(self.config)
                self.deadline = self.queue_deadline
            self._state("queue", "TapTap 云玩正在排队，等待进入云游戏")
            self.progress.observe(rows)
            return True

        # ⑤ 排完队自动切横屏：出现「游戏启动中…xx%」就等，不点任何东西。
        if "游戏启动中" in text:
            if self.queue_deadline is not None and not self.queue_finished:
                self.queue_finished = True
                self.deadline = time.monotonic() + self.timeout
            if not self.taptap_loading:
                self.taptap_loading = True
                self._state("game", "TapTap 云玩已排上队，游戏启动中，等待进入")
            return True

        # ⑥ 提示 TapTap 需要更新：点叉号 / 关闭，不升级、不打断本轮。
        if ("TapTap" in text or "taptap" in text) and any(w in text for w in self._TAPTAP_UPDATE_WORDS):
            close = _find(rows, ("关闭", "取消", "稍后", "以后再说", "×", "✕"), (0, 0, 1280, 720))
            if close is not None:
                self._click("taptap_update_close", close, inputs)
            return True

        # ⑦ TapTap 内部导航：只认明确的文字按钮，不按坐标盲点。
        play = _find(rows, ("云玩",), (0, 0, 1280, 720))
        if play is not None:
            self._click("taptap_play", play, inputs)
            return True
        mine = _find(rows, ("我的游戏",), (0, 0, 1280, 720))
        if mine is not None:
            self._click("taptap_mine", mine, inputs)
            return True

        # 没认到 TapTap 特有界面：交回外层按游戏模板识别，正常进入后照常代肝。
        return False

    def timeout_error(self):
        if self.taptap:
            return AdbError("taptap_cloud_launch_failed", tr(
                "TapTap 云玩在时限内没能进入游戏，本轮已停止。这通常是 TapTap 侧排队或串流较慢/异常，"
                "不是小助手的配置问题；可稍后重试、错开高峰，或把游戏客户端切回「云·星穹铁道」官方 App。"))
        if self.queue_deadline is not None and not self.queue_finished:
            return AdbError("cloud_queue_timeout", tr("云 App 排队超时，本次任务已中断"))
        return AdbError("cloud_app_start_timeout", tr("云 App 启动超时，本次任务已中断，请在设备上检查登录、网络或云游戏提示"))


_LEAVE_STATUS_SECONDS = 4
_LEAVE_PROMPT_SECONDS = 5
_LEAVE_LOBBY_SECONDS = 10


def leave_cloud_game(controller):
    """任务结束时在串流页按返回键并确认「退出游戏」，让云端会话正常结束。

    只在确认正在串流时操作。任何一步没有成功都只记日志，由调用方接着强行停止 App。
    返回是否已确认回到大厅。
    """
    try:
        if not controller.is_cloud_streaming(time.monotonic() + _LEAVE_STATUS_SECONDS):
            return False
        if not controller.send_input("key", keycode="BACK"):
            log.info("ADB 云 App 暂时无法发送返回键，改为直接关闭云 App")
            return False
        inputs = controller.get_input_handler()
        deadline = time.monotonic() + _LEAVE_PROMPT_SECONDS
        confirmed = False
        while not confirmed and time.monotonic() < deadline:
            frame = controller.capture_frame(fresh=True)
            if frame:
                rows = _read_text(frame[0])
                if any("确认退出游戏" in row.text for row in rows):
                    # 弹窗左边是「继续游戏」，只点右边的「退出游戏」。
                    button = _find(rows, ("退出游戏",), (620, 360, 1000, 480))
                    confirmed = button is not None and inputs.mouse_click(*button.point)
            if not confirmed:
                time.sleep(0.3)
        if not confirmed:
            log.info("ADB 云 App 没有出现退出确认，改为直接关闭云 App")
            return False
        deadline = time.monotonic() + _LEAVE_LOBBY_SECONDS
        while time.monotonic() < deadline:
            if not controller.is_cloud_streaming(deadline):
                log.info("ADB 云 App 已退出云游戏")
                return True
            time.sleep(0.5)
        log.info("ADB 云 App 退出后没有回到大厅，改为直接关闭云 App")
    except RunStopRequested:
        log.info("收到停止指令，直接关闭云 App")
    except Exception as error:
        log.info(f"ADB 云 App 没能正常退出云游戏，改为直接关闭云 App：{error}")
    return False
